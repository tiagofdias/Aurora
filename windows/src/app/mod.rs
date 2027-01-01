//! Wires the interface to the library, the playlists and the video engines.
//!
//! `App` lives on the interface thread. Its methods are split by concern:
//! the player (engines, playback), live TV (lists, sidebar, guide) and
//! playlists (sources and their servers). Background work posts results
//! back with [`post`].

mod format;
mod games;
mod home;
mod live;
mod player;
mod shelves;
mod sources;
mod vod;

use format::*;

use crate::config::{self, Config};
use crate::failover;
use crate::health::{self, StreamHealth, VersionHopper};
use crate::library::{self, ChannelModel, Library};
use crate::logos::LogoCache;
use crate::playlist::{self, xtream, Channel, Source, SourceKind};
use crate::video::{self, gl, gl::StateGuard, EngineKind, EngineOptions, PlayState, Shared, VideoEngine, VideoTarget, Wake};
use crate::{AppWindow, Detail, EpisodeRow, GroupRow, Health, Now, Page, PlayerState, Poster, ResumeCard, ServerRow, Shortcut, SourceRow};
use glow::HasContext;
use slint::{ComponentHandle, Model, ModelRc, SharedString, VecModel};
use std::cell::{Cell, RefCell};
use std::collections::{HashMap, HashSet};
use std::rc::Rc;
use std::sync::Arc;
use std::time::Duration;

const RECENT_MAX: usize = 40;
const REFRESH_AFTER_SECS: i64 = 12 * 3600;

thread_local! {
    static APP: RefCell<Option<Rc<App>>> = const { RefCell::new(None) };
}

/// Runs `f` on the interface thread with the app, from any thread.
fn post(f: impl FnOnce(&Rc<App>) + Send + 'static) {
    let _ = slint::invoke_from_event_loop(move || {
        if let Some(app) = APP.with(|a| a.borrow().clone()) {
            f(&app);
        }
    });
}

struct Video {
    gl: Option<Rc<glow::Context>>,
    engine: Option<Box<dyn VideoEngine>>,
    shared: Option<Arc<Shared>>,
    needs_init: bool,
    retired: Vec<Box<dyn VideoEngine>>,
    target: Option<VideoTarget>,
    /// Targets replaced by a resize. Slint may still draw the old texture in
    /// the frame being rendered, so it is deleted one frame later.
    old_targets: Vec<VideoTarget>,
    /// The current engine's texture bindings between draws.
    engine_tex: gl::EngineTextures,
}

struct Epg {
    stream_id: u64,
    items: Vec<xtream::Programme>,
}

pub struct App {
    ui: slint::Weak<AppWindow>,
    config: RefCell<Config>,
    favorites: Rc<RefCell<HashSet<String>>>,
    library: RefCell<Rc<Library>>,
    model: Rc<ChannelModel>,
    /// Home's "Watch again" and favorites tiles.
    home_recent: Rc<ChannelModel>,
    home_favorites: Rc<ChannelModel>,
    groups: Rc<VecModel<GroupRow>>,
    /// The sidebar outside Edit: countries, or non-empty categories.
    nav_groups: Rc<VecModel<GroupRow>>,
    hidden_groups: Rc<VecModel<GroupRow>>,
    /// Categories ticked in the sidebar's edit mode.
    checked_groups: RefCell<HashSet<i32>>,
    /// The edit mode's category search, lower-cased.
    group_filter: RefCell<String>,
    /// The last category clicked in edit mode, for Shift+click ranges.
    last_checked: Cell<Option<i32>>,
    /// Picks the next version when the channel's current one fails or plays badly.
    hopper: RefCell<VersionHopper>,
    /// How the channel on screen has been playing.
    health: RefCell<StreamHealth>,
    /// Looks at the live stream twice a second while one is on.
    health_timer: slint::Timer,
    sources: Rc<VecModel<SourceRow>>,
    servers: Rc<VecModel<ServerRow>>,
    /// Why each address failed its last check, for the Servers screen.
    server_errors: RefCell<HashMap<String, String>>,
    video: RefCell<Video>,
    playing: Cell<Option<u32>>,
    /// A stream to open once the engine has its GL resources.
    pending_load: RefCell<Option<(String, crate::playlist::StreamHeaders, f64)>>,
    clear_picture: Cell<bool>,
    play_gen: Cell<u64>,
    /// The play_gen whose failure already triggered the other engine.
    fallback_gen: Cell<u64>,
    /// The play_gen that is a quick retry on the same engine.
    retried_gen: Cell<u64>,
    /// When the current channel was asked to open.
    load_started: Cell<std::time::Instant>,
    /// The versions in the picker, in its order (after "Automatic").
    version_list: RefCell<Vec<u32>>,
    load_gen: Cell<u64>,
    epg: RefCell<Option<Epg>>,
    toast_timer: slint::Timer,
    /// Delays the "Buffering" overlay: live streams dip below their buffer
    /// mark for a moment all the time, and flashing it would be noise.
    stall_timer: slint::Timer,
    /// When each playlist's addresses were last checked.
    server_checked: RefCell<HashMap<u64, std::time::Instant>>,
    engine_buffering: Cell<bool>,
    engine_timer: slint::Timer,
    epg_timer: slint::Timer,
    // Movies and series
    vod: RefCell<vod::VodState>,
    vod_grid: Rc<vod::PosterGrid>,
    vod_categories: Rc<VecModel<GroupRow>>,
    detail_episodes: Rc<VecModel<EpisodeRow>>,
    home_resume: Rc<VecModel<ResumeCard>>,
    // Home's shelves of new movies and series, and their poster addresses.
    home_movies: Rc<VecModel<Poster>>,
    home_series: Rc<VecModel<Poster>>,
    shelf_urls: RefCell<[Vec<String>; 2]>,
    shelves: RefCell<shelves::Shelves>,
    games: RefCell<games::Games>,
    home_games: Rc<VecModel<crate::GameCard>>,
    posters: Rc<LogoCache>,
    vod_playing: RefCell<Option<vod::VodPlaying>>,
    /// Polls the position while a movie or episode plays.
    vod_timer: slint::Timer,
    // Counts down to the next episode after one ends.
    autoplay_timer: slint::Timer,
    /// Posters Home's Continue watching is waiting for.
    resume_waiting: RefCell<HashSet<String>>,
    /// A playlist being read again so its catalogue can be shown.
    vod_refresh_pending: Cell<Option<u64>>,
}

pub fn run() -> Result<(), slint::PlatformError> {
    let ui = AppWindow::new()?;
    let config = Config::load();
    let favorites = Rc::new(RefCell::new(config.favorites.iter().cloned().collect::<HashSet<_>>()));
    let model = ChannelModel::new(favorites.clone());
    let home_recent = ChannelModel::new(favorites.clone());
    let home_favorites = ChannelModel::new(favorites.clone());
    let posters = Rc::new(LogoCache::new(crate::logos::POSTERS, Box::new(|url, px| post(move |app| app.poster_loaded(url, px)))));
    let vod_grid = vod::PosterGrid::new(posters.clone());

    let engine_available = EngineKind::ALL.map(probe);

    let app = Rc::new(App {
        ui: ui.as_weak(),
        config: RefCell::new(config),
        favorites,
        library: RefCell::new(Rc::new(Library::default())),
        model: model.clone(),
        home_recent: home_recent.clone(),
        home_favorites: home_favorites.clone(),
        groups: Rc::new(VecModel::default()),
        nav_groups: Rc::new(VecModel::default()),
        hidden_groups: Rc::new(VecModel::default()),
        checked_groups: RefCell::new(HashSet::new()),
        group_filter: RefCell::new(String::new()),
        last_checked: Cell::new(None),
        hopper: RefCell::new(Default::default()),
        health: RefCell::new(Default::default()),
        health_timer: slint::Timer::default(),
        sources: Rc::new(VecModel::default()),
        servers: Rc::new(VecModel::default()),
        server_errors: RefCell::new(HashMap::new()),
        video: RefCell::new(Video { gl: None, engine: None, shared: None, needs_init: false, retired: Vec::new(), target: None, old_targets: Vec::new(), engine_tex: Default::default() }),
        playing: Cell::new(None),
        pending_load: RefCell::new(None),
        clear_picture: Cell::new(false),
        play_gen: Cell::new(0),
        fallback_gen: Cell::new(u64::MAX),
        retried_gen: Cell::new(u64::MAX),
        load_started: Cell::new(std::time::Instant::now()),
        version_list: RefCell::new(Vec::new()),
        load_gen: Cell::new(0),
        epg: RefCell::new(None),
        toast_timer: slint::Timer::default(),
        stall_timer: slint::Timer::default(),
        server_checked: RefCell::new(HashMap::new()),
        engine_buffering: Cell::new(false),
        engine_timer: slint::Timer::default(),
        epg_timer: slint::Timer::default(),
        vod: RefCell::new(Default::default()),
        vod_grid: vod_grid.clone(),
        vod_categories: Rc::new(VecModel::default()),
        detail_episodes: Rc::new(VecModel::default()),
        home_resume: Rc::new(VecModel::default()),
        home_movies: Rc::new(VecModel::default()),
        home_series: Rc::new(VecModel::default()),
        shelf_urls: RefCell::new(Default::default()),
        shelves: RefCell::new(Default::default()),
        games: RefCell::new(Default::default()),
        home_games: Rc::new(VecModel::default()),
        posters,
        vod_playing: RefCell::new(None),
        vod_timer: slint::Timer::default(),
        autoplay_timer: slint::Timer::default(),
        resume_waiting: RefCell::new(HashSet::new()),
        vod_refresh_pending: Cell::new(None),
    });
    APP.with(|a| *a.borrow_mut() = Some(app.clone()));

    ui.set_channels(ModelRc::from(model));
    ui.set_home_recent(ModelRc::from(home_recent));
    ui.set_home_favorites(ModelRc::from(home_favorites));
    ui.set_home_resume(ModelRc::from(app.home_resume.clone()));
    ui.set_home_games(ModelRc::from(app.home_games.clone()));
    ui.set_home_movies(ModelRc::from(app.home_movies.clone()));
    ui.set_home_series(ModelRc::from(app.home_series.clone()));
    ui.set_vod_rows(ModelRc::from(vod_grid));
    ui.set_vod_categories(ModelRc::from(app.vod_categories.clone()));
    ui.global::<Detail>().set_episodes(ModelRc::from(app.detail_episodes.clone()));
    ui.set_groups(ModelRc::from(app.groups.clone()));
    ui.set_nav_groups(ModelRc::from(app.nav_groups.clone()));
    ui.set_hidden_groups(ModelRc::from(app.hidden_groups.clone()));
    ui.set_sources(ModelRc::from(app.sources.clone()));
    ui.set_servers(ModelRc::from(app.servers.clone()));
    ui.set_shortcuts(ModelRc::new(VecModel::from(shortcuts())));
    ui.set_can_browse(cfg!(any(windows, target_os = "macos")));
    {
        let c = app.config.borrow();
        ui.set_volume(c.volume);
        ui.set_muted(c.muted);
        ui.set_hwdec(c.hardware_decoding);
        ui.set_buffer_secs(c.buffer_secs);
        ui.set_merge_duplicates(c.merge_duplicates);
        ui.set_engine_index(c.engine.index());
    }
    ui.set_engine_status(engine_status_text(engine_available).into());

    connect(&ui, &app);
    install_renderer(&ui, &app);

    // The engine is created on first play, so an idle app never loads the
    // video libraries.
    app.refresh_sources();
    app.open_active_source();
    app.start_games();
    // Start-up touches fonts, parsers and driver set-up once; give those
    // pages back when the window has settled.
    slint::Timer::single_shot(Duration::from_secs(4), trim_memory);
    // Server addresses are checked once, soon after start (and again
    // whenever a channel or a refresh fails).
    slint::Timer::single_shot(Duration::from_secs(10), || post(|app| app.check_servers(None, 300)));

    app.epg_timer.start(slint::TimerMode::Repeated, Duration::from_secs(20), || {
        if let Some(app) = APP.with(|a| a.borrow().clone()) {
            app.update_epg_display();
            app.tick_games();
        }
    });

    ui.window().on_close_requested(|| {
        if let Some(app) = APP.with(|a| a.borrow().clone()) {
            app.end_vod();
            app.save();
        }
        slint::CloseRequestResponse::HideWindow
    });

    let result = ui.run();
    // Engines must go before the GL context; the renderer's teardown hook
    // already released their GL objects.
    if let Some(app) = APP.with(|a| a.borrow_mut().take()) {
        let mut v = app.video.borrow_mut();
        v.retired.clear();
        v.engine = None;
    }
    result
}

fn probe(kind: EngineKind) -> bool {
    video::engine_installed(kind)
}

fn engine_status_text(avail: [bool; 3]) -> String {
    let missing: Vec<&str> = EngineKind::ALL.iter().zip(avail).filter(|(_, ok)| !ok).map(|(k, _)| k.label()).collect();
    match missing.len() {
        0 => "All three engines are installed.".into(),
        3 => "No engine is installed yet; run the setup script.".into(),
        _ => format!("{} isn't installed; the setup script adds it.", missing.join(" and ")),
    }
}

fn shortcuts() -> Vec<Shortcut> {
    [
        ("Ctrl 1 / Ctrl 2", "Home or Live TV"),
        ("Ctrl 3 / Ctrl 4", "Movies or Series"),
        ("← →", "Back 10 s or forward 30 s in a movie or episode"),
        ("N", "Next episode"),
        ("↑ ↓", "Move through the list (zap channels in full screen)"),
        ("Enter", "Play the highlighted channel"),
        ("Page Up / Down", "Jump a page, or zap in full screen"),
        ("Space", "Pause or resume"),
        ("F or F11", "Full screen"),
        ("Esc", "Leave full screen or clear the search"),
        ("Ctrl F or /", "Search channels"),
        ("M", "Mute"),
        ("+ / −", "Volume"),
        ("S", "Add or remove the current channel from favorites"),
    ]
    .into_iter()
    .map(|(k, a)| Shortcut { keys: k.into(), action: a.into() })
    .collect()
}

fn connect(ui: &AppWindow, app: &Rc<App>) {
    macro_rules! on {
        ($setter:ident, |$app:ident $(, $arg:ident : $ty:ty)*| $body:expr) => {{
            let weak = Rc::downgrade(app);
            ui.$setter(move |$($arg: $ty),*| {
                if let Some($app) = weak.upgrade() {
                    $body
                }
            });
        }};
    }
    on!(on_page_changed, |app, page: Page| app.page_changed(page));
    on!(on_vod_category_selected, |app, id: i32| app.vod_category_selected(id));
    on!(on_vod_search_edited, |app, _t: SharedString| app.refilter_catalogue());
    on!(on_vod_open_title, |app, id: i32| app.open_title(id));
    on!(on_vod_cols_changed, |app, n: i32| app.vod_cols_changed(n));
    on!(on_vod_refresh, |app| app.vod_refresh());
    on!(on_detail_play, |app| app.detail_play(false));
    on!(on_detail_restart, |app| app.detail_play(true));
    on!(on_detail_close, |app| app.detail_close());
    on!(on_detail_season, |app, i: i32| app.detail_season(i));
    on!(on_detail_episode, |app, i: i32| app.detail_episode(i));
    on!(on_resume_item, |app, i: i32| app.resume_item(i));
    on!(on_shelf_open, |app, series: bool, i: i32| app.shelf_open(series, i));
    on!(on_seek, |app, t: f32| app.seek(t));
    on!(on_skip, |app, d: f32| app.skip(d));
    on!(on_next_episode, |app| app.next_episode());
    on!(on_cancel_autoplay, |app| app.cancel_autoplay());
    on!(on_player_back, |app| app.player_back());
    on!(on_group_selected, |app, id: i32| app.apply_filter(Some(id)));
    on!(on_group_checked, |app, id: i32| app.toggle_group_check(id));
    on!(on_hide_checked_groups, |app| app.hide_checked_groups());
    on!(on_show_group, |app, id: i32| app.show_group(id));
    on!(on_move_group, |app, from: i32, to: i32| app.move_group(from, to));
    on!(on_groups_edit_done, |app| {
        app.checked_groups.borrow_mut().clear();
        app.group_filter.borrow_mut().clear();
        app.last_checked.set(None);
        app.refresh_groups();
    });
    on!(on_merge_changed, |app, v: bool| {
        app.config.borrow_mut().merge_duplicates = v;
        app.save();
        app.apply_channel_options();
    });
    on!(on_pick_version, |app, i: i32| app.pick_version(i));
    on!(on_move_channel, |app, from: i32, to: i32| app.move_channel(from, to));
    on!(on_group_range_checked, |app, id: i32| app.check_group_range(id));
    on!(on_group_filter_edited, |app, text: SharedString| {
        *app.group_filter.borrow_mut() = text.trim().to_lowercase();
        app.refresh_groups();
    });
    on!(on_select_shown_groups, |app| app.select_shown_groups(|_| true));
    on!(on_invert_group_selection, |app| app.select_shown_groups(|was| !was));
    on!(on_clear_group_selection, |app| {
        app.checked_groups.borrow_mut().clear();
        app.last_checked.set(None);
        app.refresh_groups();
    });
    on!(on_search_edited, |app, _t: SharedString| app.apply_filter(None));
    on!(on_play, |app, id: i32| app.play(id as u32));
    on!(on_play_cursor, |app, row: i32| {
        let ch = app.model.rows().get(row.max(0) as usize).copied();
        if let Some(ch) = ch {
            app.play(ch)
        }
    });
    on!(on_zap, |app, delta: i32| app.zap(delta));
    on!(on_toggle_favorite, |app, id: i32| app.toggle_favorite(id));
    on!(on_toggle_pause, |app| app.toggle_pause());
    on!(on_toggle_mute, |app| app.toggle_mute());
    on!(on_volume_changed, |app, v: f32| app.set_volume(v));
    on!(on_toggle_fullscreen, |app| app.toggle_fullscreen());
    on!(on_engine_changed, |app, i: i32| app.switch_engine(EngineKind::from_index(i)));
    on!(on_retry, |app| app.retry());
    on!(on_add_m3u, |app, name: SharedString, loc: SharedString, backups: SharedString| app.add_source(
        name.to_string(),
        SourceKind::M3u { location: loc.trim().to_string() },
        &backups
    ));
    on!(on_add_xtream, |app, name: SharedString, server: SharedString, user: SharedString, pass: SharedString, backups: SharedString| app
        .add_source(
            name.to_string(),
            SourceKind::Xtream { server: xtream::normalize_server(&server), username: user.trim().into(), password: pass.to_string() },
            &backups
        ));
    on!(on_open_servers, |app, id: i32| app.open_servers(id as u64));
    on!(on_use_server, |app, a: SharedString| app.use_server(&a));
    on!(on_remove_server, |app, a: SharedString| app.remove_server(&a));
    on!(on_add_server, |app, a: SharedString| app.add_server(&a));
    on!(on_check_servers, |app| {
        if let Some(id) = app.servers_source() {
            app.check_servers(Some(id), 0);
        }
    });
    on!(on_browse_file, |app| app.browse());
    on!(on_refresh_source, |app, id: i32| app.refresh_source(id as u64, true));
    on!(on_remove_source, |app, id: i32| app.remove_source(id as u64));
    on!(on_source_selected, |app, id: i32| app.select_source(id as u64));
    on!(on_hwdec_changed, |app, v: bool| {
        app.config.borrow_mut().hardware_decoding = v;
        app.save();
        let kind = app.config.borrow().engine;
        app.switch_engine(kind);
    });
    on!(on_buffer_changed, |app, v: f32| {
        app.config.borrow_mut().buffer_secs = v;
        app.save();
        app.reload_engine_debounced();
    });
}

fn install_renderer(ui: &AppWindow, app: &Rc<App>) {
    let weak = Rc::downgrade(app);
    let result = ui.window().set_rendering_notifier(move |state, api| {
        let Some(app) = weak.upgrade() else { return };
        let slint::GraphicsAPI::NativeOpenGL { get_proc_address } = api else { return };
        match state {
            slint::RenderingState::RenderingSetup => {
                let gl = unsafe { glow::Context::from_loader_function_cstr(|s| get_proc_address(s)) };
                app.video.borrow_mut().gl = Some(Rc::new(gl));
                app.video.borrow_mut().needs_init = true;
            }
            slint::RenderingState::BeforeRendering => {
                video::with_loader(get_proc_address, || app.render_video());
            }
            slint::RenderingState::RenderingTeardown => {
                video::with_loader(get_proc_address, || app.release_gl());
            }
            _ => {}
        }
    });
    if let Err(e) = result {
        log::error!("video rendering is unavailable: {e:?}");
    }
}

impl App {
    fn ui(&self) -> Option<AppWindow> {
        self.ui.upgrade()
    }

    fn save(&self) {
        let mut c = self.config.borrow_mut();
        c.favorites = self.favorites.borrow().iter().cloned().collect();
        c.favorites.sort();
        if let Some(ui) = self.ui() {
            c.volume = ui.get_volume();
            c.muted = ui.get_muted();
        }
        c.save();
    }

    fn toast(&self, text: impl Into<SharedString>) {
        let Some(ui) = self.ui() else { return };
        ui.set_toast(text.into());
        let weak = self.ui.clone();
        self.toast_timer.start(slint::TimerMode::SingleShot, Duration::from_millis(3200), move || {
            if let Some(ui) = weak.upgrade() {
                ui.set_toast(SharedString::new());
            }
        });
    }

}


/// Hands pages the app touched once (start-up, a stopped stream) back to
/// Windows. They come back on their own if they are needed again.
#[cfg(windows)]
fn trim_memory() {
    #[link(name = "kernel32")]
    unsafe extern "system" {
        fn GetCurrentProcess() -> *mut std::ffi::c_void;
        fn SetProcessWorkingSetSize(process: *mut std::ffi::c_void, min: usize, max: usize) -> i32;
    }
    unsafe {
        SetProcessWorkingSetSize(GetCurrentProcess(), usize::MAX, usize::MAX);
    }
}

#[cfg(not(windows))]
fn trim_memory() {}
