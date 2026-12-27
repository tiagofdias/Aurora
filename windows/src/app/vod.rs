//! Movies and series: the catalogue pages, a title's page, and playing a
//! movie or episode with its progress remembered.

use super::*;
use crate::config::WatchEntry;
use crate::vod::{Catalogue, Episode, Kind, SeriesInfo, Title};
use crate::{Detail, EpisodeRow, Poster, PosterRow, ResumeCard};
use slint::{Image, ModelNotify, ModelTracker};

/// "All" and "Recently added" in the category list.
const ALL_TITLES: i32 = -1;
const NEWEST: i32 = -2;
/// Xtream catalogues older than this are fetched again when opened.
const CATALOGUE_STALE_SECS: i64 = 24 * 3600;
/// Continue watching cards on Home.
const RESUME_CARDS: usize = 8;

/// The catalogue on screen and what it shows.
#[derive(Default)]
pub(super) struct VodState {
    kind: Option<Kind>,
    /// The catalogue in memory, for one playlist and one kind at a time.
    catalogue: Option<(u64, Kind, Rc<Catalogue>)>,
    loading: Option<(u64, Kind)>,
    category: i32,
    /// The title on its own page, and its episodes once known.
    detail: Option<DetailState>,
    gen: u64,
}

struct DetailState {
    kind: Kind,
    title: Title,
    episodes: Rc<Vec<Episode>>,
    seasons: Vec<u32>,
    season: usize,
}

/// The movie or episode playing.
pub(super) struct VodPlaying {
    entry: WatchEntry,
    /// The series' episodes in order, to go on to the next.
    episodes: Rc<Vec<Episode>>,
    index: usize,
    gen: u64,
    started: f64,
    /// The other engine was tried for this title already.
    fell_back: bool,
    ticks: u32,
}

// ---------------------------------------------------------------------------
// The poster grid: rows of posters, built only for the rows on screen.
// ---------------------------------------------------------------------------

pub(super) struct PosterGrid {
    catalogue: RefCell<Rc<Catalogue>>,
    rows: RefCell<Vec<u32>>,
    cols: Cell<usize>,
    /// Watched fraction by title id.
    progress: RefCell<HashMap<u64, f32>>,
    posters: Rc<LogoCache>,
    /// Grid rows waiting for a poster, by its address.
    waiting: RefCell<HashMap<String, Vec<usize>>>,
    notify: ModelNotify,
}

impl PosterGrid {
    pub(super) fn new(posters: Rc<LogoCache>) -> Rc<Self> {
        Rc::new(Self {
            catalogue: RefCell::new(Rc::new(Catalogue::default())),
            rows: RefCell::new(Vec::new()),
            cols: Cell::new(5),
            progress: RefCell::new(HashMap::new()),
            posters,
            waiting: RefCell::new(HashMap::new()),
            notify: ModelNotify::default(),
        })
    }

    fn set(&self, catalogue: Rc<Catalogue>, rows: Vec<u32>, progress: HashMap<u64, f32>) {
        *self.catalogue.borrow_mut() = catalogue;
        *self.rows.borrow_mut() = rows;
        *self.progress.borrow_mut() = progress;
        self.waiting.borrow_mut().clear();
        self.notify.reset();
    }

    fn clear(&self) {
        self.set(Rc::new(Catalogue::default()), Vec::new(), HashMap::new());
    }

    fn set_cols(&self, cols: usize) {
        if cols > 0 && cols != self.cols.get() {
            self.cols.set(cols);
            self.waiting.borrow_mut().clear();
            self.notify.reset();
        }
    }

    pub(super) fn image_ready(&self, url: &str) {
        let waiting = self.waiting.borrow_mut().remove(url);
        if let Some(rows) = waiting {
            let count = self.row_count();
            for r in rows.into_iter().filter(|&r| r < count) {
                self.notify.row_changed(r);
            }
        }
    }
}

impl Model for PosterGrid {
    type Data = PosterRow;

    fn row_count(&self) -> usize {
        self.rows.borrow().len().div_ceil(self.cols.get())
    }

    fn row_data(&self, row: usize) -> Option<PosterRow> {
        let cols = self.cols.get();
        let rows = self.rows.borrow();
        let from = row * cols;
        if from >= rows.len() {
            return None;
        }
        let cat = self.catalogue.borrow();
        let progress = self.progress.borrow();
        let items: Vec<Poster> = rows[from..(from + cols).min(rows.len())]
            .iter()
            .filter_map(|&i| {
                let t = cat.titles.get(i as usize)?;
                let image = self.image(&t.poster, row);
                Some(Poster {
                    id: i as i32,
                    title: t.name.as_str().into(),
                    year: if t.year > 0 { t.year.to_string().into() } else { SharedString::new() },
                    rating: rating_label(t.rating).into(),
                    has_image: image.is_some(),
                    image: image.unwrap_or_default(),
                    progress: progress.get(&t.id).copied().unwrap_or(-1.0),
                })
            })
            .collect();
        Some(PosterRow { items: ModelRc::new(VecModel::from(items)) })
    }

    fn model_tracker(&self) -> &dyn ModelTracker {
        &self.notify
    }
}

impl PosterGrid {
    fn image(&self, url: &str, row: usize) -> Option<Image> {
        if url.is_empty() {
            return None;
        }
        let img = self.posters.get(url);
        if img.is_none() && self.posters.is_pending(url) {
            self.waiting.borrow_mut().entry(url.to_string()).or_default().push(row);
        }
        img
    }
}

/// How long the "Next episode in N" countdown runs after an episode ends.
const AUTOPLAY_SECS: i32 = 10;

pub(super) fn rating_label(r: f32) -> String {
    if r > 0.0 {
        format!("{:.1}", r)
    } else {
        String::new()
    }
}

/// "1 h 52 min" or "48 min".
fn duration_label(secs: f64) -> String {
    let mins = (secs / 60.0).round() as i64;
    if mins >= 60 {
        format!("{} h {:02} min", mins / 60, mins % 60)
    } else {
        format!("{mins} min")
    }
}

fn episode_code(e: &Episode) -> String {
    format!("S{} E{}", e.season, e.number)
}

// ---------------------------------------------------------------------------

impl App {
    pub(super) fn xtream_account(&self, source: u64) -> Option<xtream::Account> {
        let c = self.config.borrow();
        let s = c.sources.iter().find(|s| s.id == source)?;
        match &s.kind {
            SourceKind::Xtream { server, username, password } => Some(xtream::Account::new(server, username, password)),
            SourceKind::M3u { .. } => None,
        }
    }

    pub(super) fn active_source_id(&self) -> Option<u64> {
        self.config.borrow().active_source
    }

    /// Movies or Series was opened.
    pub(super) fn show_catalogue(&self, kind: Kind) {
        let Some(ui) = self.ui() else { return };
        let changed = self.vod.borrow().kind != Some(kind);
        if changed {
            {
                let mut v = self.vod.borrow_mut();
                v.kind = Some(kind);
                v.category = ALL_TITLES;
                v.detail = None;
            }
            ui.global::<Detail>().set_open(false);
            ui.set_vod_search(SharedString::new());
            ui.set_vod_category(ALL_TITLES);
            self.vod_grid.clear();
            self.vod_categories.set_vec(Vec::new());
        }
        self.vod_grid.set_cols(ui.get_vod_cols().max(1) as usize);
        let Some(source) = self.active_source_id() else {
            ui.set_vod_loading(false);
            ui.set_vod_count(0);
            ui.set_vod_heading(SharedString::new());
            ui.set_vod_status(format!("Add a playlist to see its {}.", kind.file_tag()).into());
            return;
        };
        let loaded = matches!(&self.vod.borrow().catalogue, Some((s, k, _)) if *s == source && *k == kind);
        if loaded {
            if changed {
                self.refilter_catalogue();
            }
            return;
        }
        self.load_catalogue(source, kind, false);
    }

    /// Reads the catalogue from the cache, or fetches it from an Xtream
    /// server when there is none (or `fetch` asks for a fresh copy).
    fn load_catalogue(&self, source: u64, kind: Kind, fetch: bool) {
        let Some(ui) = self.ui() else { return };
        if self.vod.borrow().loading == Some((source, kind)) {
            return;
        }
        // One catalogue in memory at a time.
        self.vod.borrow_mut().catalogue = None;
        self.vod_grid.clear();
        let gen = {
            let mut v = self.vod.borrow_mut();
            v.loading = Some((source, kind));
            v.gen += 1;
            v.gen
        };
        let name = self.config.borrow().sources.iter().find(|s| s.id == source).map(|s| s.name.clone()).unwrap_or_default();
        ui.set_vod_loading(true);
        ui.set_vod_count(0);
        ui.set_vod_heading(if kind == Kind::Movies { "Movies".into() } else { "Series".into() });
        ui.set_vod_status(format!("Loading the {} from {name}", kind.file_tag()).into());
        let account = self.xtream_account(source);
        std::thread::spawn(move || {
            let cached = if fetch { None } else { config::load_catalogue(source, kind) };
            let fresh = cached.as_ref().is_some_and(|(_, saved)| config::now_unix() - saved < CATALOGUE_STALE_SECS);
            let result: Result<Option<Catalogue>, String> = match (cached, &account) {
                (Some((c, _)), Some(_)) if fresh => Ok(Some(c)),
                (_, Some(acc)) => acc.catalogue(kind).inspect(|c| config::save_catalogue(source, kind, c)).map(Some),
                (Some((c, _)), None) => Ok(Some(c)),
                // An M3U playlist cached before movies were read from it.
                (None, None) => Ok(None),
            };
            post(move |app| app.catalogue_loaded(source, kind, gen, result));
        });
    }

    fn catalogue_loaded(&self, source: u64, kind: Kind, gen: u64, result: Result<Option<Catalogue>, String>) {
        if self.vod.borrow().gen != gen {
            return;
        }
        self.vod.borrow_mut().loading = None;
        let Some(ui) = self.ui() else { return };
        ui.set_vod_loading(false);
        match result {
            Ok(Some(cat)) => {
                self.vod.borrow_mut().catalogue = Some((source, kind, Rc::new(cat)));
                if self.vod.borrow().kind == Some(kind) {
                    self.refilter_catalogue();
                    self.open_pending_title();
                }
            }
            Ok(None) => {
                // Read the playlist again; its movies and series come with it.
                ui.set_vod_status("Reading the playlist again to find its movies and series…".into());
                ui.set_vod_loading(true);
                self.vod_refresh_pending.set(Some(source));
                self.refresh_source(source, false);
            }
            Err(e) => {
                ui.set_vod_status(format!("Couldn't load the {}. {e}", kind.file_tag()).into());
                ui.set_vod_count(0);
            }
        }
        trim_memory();
    }

    /// A playlist was read again: its catalogues on disk are new.
    pub(super) fn vod_source_updated(&self, source: u64) {
        if self.active_source_id() == Some(source) {
            self.refresh_shelves(true);
        }
        let pending = self.vod_refresh_pending.take() == Some(source);
        let in_memory = matches!(&self.vod.borrow().catalogue, Some((s, _, _)) if *s == source);
        if in_memory || pending {
            self.vod.borrow_mut().catalogue = None;
            if let (Some(kind), Some(ui)) = (self.vod.borrow().kind, self.ui()) {
                let page = ui.get_page();
                if page == Page::Movies || page == Page::Series {
                    self.load_catalogue(source, kind, false);
                }
            }
        }
    }

    pub(super) fn vod_refresh_failed(&self, source: u64, error: &str) {
        if self.vod_refresh_pending.get() != Some(source) {
            return;
        }
        self.vod_refresh_pending.set(None);
        if let Some(ui) = self.ui() {
            ui.set_vod_loading(false);
            ui.set_vod_status(format!("Couldn't read the playlist. {error}").into());
        }
    }

    /// The playlist changed: forget the other playlist's catalogue.
    pub(super) fn vod_source_changed(&self) {
        {
            let mut v = self.vod.borrow_mut();
            v.catalogue = None;
            v.detail = None;
            v.kind = None;
            v.gen += 1;
            v.loading = None;
        }
        self.vod_grid.clear();
        self.vod_categories.set_vec(Vec::new());
        if let Some(ui) = self.ui() {
            ui.global::<Detail>().set_open(false);
            if ui.get_page() == Page::Player {
                ui.set_page(Page::Home);
            }
            match ui.get_page() {
                Page::Movies => self.show_catalogue(Kind::Movies),
                Page::Series => self.show_catalogue(Kind::Series),
                _ => {}
            }
        }
        self.refresh_resume();
    }

    pub(super) fn vod_refresh(&self) {
        let (Some(source), Some(kind)) = (self.active_source_id(), self.vod.borrow().kind) else { return };
        if self.xtream_account(source).is_some() {
            self.load_catalogue(source, kind, true);
        } else {
            self.vod.borrow_mut().catalogue = None;
            self.vod_refresh_pending.set(Some(source));
            if let Some(ui) = self.ui() {
                ui.set_vod_loading(true);
                ui.set_vod_status("Reading the playlist again…".into());
            }
            self.refresh_source(source, false);
        }
    }

    pub(super) fn current_catalogue(&self) -> Option<(u64, Kind, Rc<Catalogue>)> {
        self.vod.borrow().catalogue.clone()
    }

    /// Rebuilds the category list and the grid for the category and search.
    pub(super) fn refilter_catalogue(&self) {
        let Some(ui) = self.ui() else { return };
        let Some((source, kind, cat)) = self.current_catalogue() else { return };
        let category = self.vod.borrow().category;
        let query = ui.get_vod_search();
        let has_dates = cat.titles.iter().any(|t| t.added > 0);
        let rows = match category {
            NEWEST if has_dates => cat.filter(None, &query, true),
            c if c >= 0 => cat.filter(Some(c as u32), &query, false),
            _ => cat.filter(None, &query, false),
        };

        // Categories with their counts.
        let counts = cat.counts();
        let mut groups = vec![GroupRow { id: ALL_TITLES, name: "All".into(), count: cat.titles.len() as i32, ..Default::default() }];
        if has_dates {
            groups.push(GroupRow { id: NEWEST, name: "Recently added".into(), count: -1, ..Default::default() });
        }
        for (i, name) in cat.categories.iter().enumerate() {
            if counts[i] > 0 {
                groups.push(GroupRow { id: i as i32, name: name.as_str().into(), count: counts[i] as i32, ..Default::default() });
            }
        }
        self.vod_categories.set_vec(groups);

        let heading = match category {
            NEWEST => "Recently added".to_string(),
            c if c >= 0 => cat.categories.get(c as usize).cloned().unwrap_or_default(),
            _ => if kind == Kind::Movies { "All movies".into() } else { "All series".into() },
        };
        ui.set_vod_heading(heading.into());
        ui.set_vod_count(rows.len() as i32);
        let empty = rows.is_empty();
        ui.set_vod_status(if !empty {
            SharedString::new()
        } else if !query.trim().is_empty() {
            format!("Nothing called \u{201c}{}\u{201d} here.", query.trim()).into()
        } else if cat.is_empty() {
            let name = self.config.borrow().active().map(|s| s.name.clone()).unwrap_or_default();
            format!("{name} has no {}.", kind.file_tag()).into()
        } else {
            "Nothing in this category.".into()
        });
        let progress = self.watched_fractions(source, kind);
        self.vod_grid.set(cat, rows, progress);
    }

    /// How far each title was watched (the latest episode for a series).
    pub(super) fn watched_fractions(&self, source: u64, kind: Kind) -> HashMap<u64, f32> {
        let c = self.config.borrow();
        let mut out = HashMap::new();
        for e in c.watch.iter().filter(|e| e.source == source && e.kind == kind) {
            out.entry(e.title_id).or_insert(if e.finished() && kind == Kind::Movies { 1.0 } else { e.fraction() });
        }
        out
    }

    pub(super) fn vod_category_selected(&self, id: i32) {
        self.vod.borrow_mut().category = id;
        if let Some(ui) = self.ui() {
            ui.set_vod_category(id);
        }
        self.refilter_catalogue();
    }

    pub(super) fn vod_cols_changed(&self, cols: i32) {
        self.vod_grid.set_cols(cols.max(1) as usize);
    }

    pub(super) fn poster_loaded(&self, url: String, px: Option<slint::SharedPixelBuffer<slint::Rgba8Pixel>>) {
        let ok = px.is_some();
        self.posters.finish(url.clone(), px);
        if !ok {
            return;
        }
        self.vod_grid.image_ready(&url);
        self.shelf_poster_loaded(&url);
        let Some(ui) = self.ui() else { return };
        let detail_poster = self.vod.borrow().detail.as_ref().map(|d| d.title.poster == url).unwrap_or(false);
        if detail_poster {
            if let Some(img) = self.posters.get(&url) {
                ui.global::<Detail>().set_poster(img);
                ui.global::<Detail>().set_has_poster(true);
            }
        }
        if self.resume_waiting.borrow_mut().remove(&url) {
            self.refresh_resume();
        }
    }

    // ------------------------------------------------------------------
    // A title's page
    // ------------------------------------------------------------------

    pub(super) fn open_title(&self, index: i32) {
        let Some(ui) = self.ui() else { return };
        let Some((source, kind, cat)) = self.current_catalogue() else { return };
        let Some(title) = cat.titles.get(index.max(0) as usize).cloned() else { return };
        let d = ui.global::<Detail>();
        d.set_series(kind == Kind::Series);
        d.set_title(title.name.as_str().into());
        let category = cat.categories.get(title.category as usize).cloned().unwrap_or_default();
        d.set_facts(facts(title.year, title.rating, 0, &category).into());
        d.set_plot(SharedString::new());
        d.set_genre(SharedString::new());
        d.set_cast(SharedString::new());
        d.set_error(SharedString::new());
        let poster = if title.poster.is_empty() { None } else { self.posters.get(&title.poster) };
        d.set_has_poster(poster.is_some());
        d.set_poster(poster.unwrap_or_default());
        d.set_seasons(ModelRc::default());
        d.set_season_index(0);
        self.detail_episodes.set_vec(Vec::new());
        d.set_open(true);

        let m3u_episodes = Rc::new(title.episodes.clone());
        let is_series = kind == Kind::Series;
        {
            let mut v = self.vod.borrow_mut();
            v.gen += 1;
            v.detail = Some(DetailState { kind, title: title.clone(), episodes: m3u_episodes.clone(), seasons: Vec::new(), season: 0 });
        }
        let gen = self.vod.borrow().gen;
        let account = self.xtream_account(source);
        match (is_series, account) {
            (true, Some(acc)) => {
                d.set_loading(true);
                let id = title.id;
                std::thread::spawn(move || {
                    let r = acc.series_info(id);
                    post(move |app| app.series_info_loaded(gen, r));
                });
            }
            (true, None) => {
                d.set_loading(false);
                self.set_detail_episodes(m3u_episodes, None);
            }
            (false, Some(acc)) => {
                d.set_loading(true);
                let id = title.id;
                std::thread::spawn(move || {
                    let r = acc.movie_details(id);
                    post(move |app| app.movie_details_loaded(gen, r));
                });
            }
            (false, None) => d.set_loading(false),
        }
        self.update_play_button();
    }

    fn show_details(&self, details: &crate::vod::Details) {
        let Some(ui) = self.ui() else { return };
        let d = ui.global::<Detail>();
        let (year, rating, category) = {
            let v = self.vod.borrow();
            let Some(st) = v.detail.as_ref() else { return };
            let cat = self.current_catalogue().and_then(|(_, _, c)| c.categories.get(st.title.category as usize).cloned()).unwrap_or_default();
            (if details.year > 0 { details.year } else { st.title.year }, if details.rating > 0.0 { details.rating } else { st.title.rating }, cat)
        };
        d.set_facts(facts(year, rating, details.duration_secs, &category).into());
        d.set_plot(details.plot.as_str().into());
        d.set_genre(details.genre.as_str().into());
        d.set_cast(details.cast.as_str().into());
    }

    fn movie_details_loaded(&self, gen: u64, r: Result<crate::vod::Details, String>) {
        if self.vod.borrow().gen != gen {
            return;
        }
        if let Some(ui) = self.ui() {
            ui.global::<Detail>().set_loading(false);
        }
        match r {
            Ok(details) => self.show_details(&details),
            Err(e) => log::warn!("movie details: {e}"),
        }
    }

    fn series_info_loaded(&self, gen: u64, r: Result<SeriesInfo, String>) {
        if self.vod.borrow().gen != gen {
            return;
        }
        let Some(ui) = self.ui() else { return };
        ui.global::<Detail>().set_loading(false);
        match r {
            Ok(info) => {
                self.show_details(&info.details);
                if info.episodes.is_empty() {
                    ui.global::<Detail>().set_error("The provider lists no episodes for this series.".into());
                }
                self.set_detail_episodes(Rc::new(info.episodes), None);
            }
            Err(e) => ui.global::<Detail>().set_error(format!("Couldn't load the episodes. {e}").into()),
        }
    }

    /// Shows a series' seasons and opens on the season to watch next.
    fn set_detail_episodes(&self, episodes: Rc<Vec<Episode>>, season: Option<usize>) {
        let Some(ui) = self.ui() else { return };
        let mut seasons: Vec<u32> = episodes.iter().map(|e| e.season).collect();
        seasons.sort_unstable();
        seasons.dedup();
        let next = self.next_episode_index(&episodes);
        let season = season.unwrap_or_else(|| {
            next.and_then(|i| seasons.iter().position(|&s| s == episodes[i].season)).unwrap_or(0)
        });
        {
            let mut v = self.vod.borrow_mut();
            let Some(st) = v.detail.as_mut() else { return };
            st.episodes = episodes;
            st.seasons = seasons.clone();
            st.season = season;
        }
        let d = ui.global::<Detail>();
        let labels: Vec<SharedString> = seasons.iter().map(|s| SharedString::from(format!("Season {s}"))).collect();
        d.set_seasons(ModelRc::new(VecModel::from(labels)));
        d.set_season_index(season as i32);
        self.fill_episode_rows();
        self.update_play_button();
    }

    fn fill_episode_rows(&self) {
        let v = self.vod.borrow();
        let Some(st) = v.detail.as_ref() else { return };
        let Some(&season) = st.seasons.get(st.season) else {
            self.detail_episodes.set_vec(Vec::new());
            return;
        };
        let source = self.active_source_id().unwrap_or(0);
        let next = self.next_episode_index(&st.episodes);
        let c = self.config.borrow();
        let rows: Vec<EpisodeRow> = st
            .episodes
            .iter()
            .enumerate()
            .filter(|(_, e)| e.season == season)
            .map(|(i, e)| {
                let w = c.watch.iter().find(|w| w.source == source && w.kind == Kind::Series && w.title_id == st.title.id && w.episode == e.id);
                let watched = w.is_some_and(|w| w.finished());
                let progress = w.map(|w| if watched { 1.0 } else { w.fraction() }).unwrap_or(-1.0);
                EpisodeRow {
                    index: i as i32,
                    number: e.number as i32,
                    title: e.title.as_str().into(),
                    detail: if e.duration_secs > 0 { duration_label(e.duration_secs as f64).into() } else { SharedString::new() },
                    plot: e.plot.as_str().into(),
                    progress,
                    current: Some(i) == next,
                    watched,
                }
            })
            .collect();
        drop(c);
        self.detail_episodes.set_vec(rows);
    }

    pub(super) fn detail_season(&self, index: i32) {
        {
            let mut v = self.vod.borrow_mut();
            let Some(st) = v.detail.as_mut() else { return };
            st.season = index.max(0) as usize;
        }
        if let Some(ui) = self.ui() {
            ui.global::<Detail>().set_season_index(index);
        }
        self.fill_episode_rows();
    }

    /// The episode to play from the series page: the one being watched, or
    /// the one after the last finished, or the first.
    fn next_episode_index(&self, episodes: &[Episode]) -> Option<usize> {
        if episodes.is_empty() {
            return None;
        }
        let v = self.vod.borrow();
        let title_id = v.detail.as_ref()?.title.id;
        let source = self.active_source_id().unwrap_or(0);
        let c = self.config.borrow();
        let last = c.watch.iter().find(|w| w.source == source && w.kind == Kind::Series && w.title_id == title_id);
        let Some(last) = last else { return Some(0) };
        let at = episodes.iter().position(|e| e.id == last.episode)?;
        if last.finished() {
            Some((at + 1).min(episodes.len() - 1))
        } else {
            Some(at)
        }
    }

    fn detail_entry(&self, episode: Option<usize>) -> Option<(WatchEntry, Rc<Vec<Episode>>, usize)> {
        let v = self.vod.borrow();
        let st = v.detail.as_ref()?;
        let source = self.active_source_id()?;
        let mut entry = WatchEntry {
            source,
            kind: st.kind,
            title_id: st.title.id,
            name: st.title.name.clone(),
            poster: st.title.poster.clone(),
            url: st.title.url.clone(),
            ext: st.title.ext.clone(),
            ..Default::default()
        };
        if st.kind == Kind::Series {
            let i = episode?;
            let e = st.episodes.get(i)?;
            entry.episode = e.id.clone();
            entry.subtitle = format!("{} · {}", episode_code(e), e.title);
            entry.url = e.url.clone();
            entry.ext = e.ext.clone();
            entry.season = e.season;
            entry.number = e.number;
            entry.duration = e.duration_secs as f64;
            return Some((entry, st.episodes.clone(), i));
        }
        Some((entry, Rc::new(Vec::new()), 0))
    }

    /// The saved position for an item, if it is worth resuming.
    fn saved_position(&self, entry: &WatchEntry) -> Option<WatchEntry> {
        self.config.borrow().watch.iter().find(|w| w.same_item(entry)).cloned()
    }

    fn update_play_button(&self) {
        let Some(ui) = self.ui() else { return };
        let d = ui.global::<Detail>();
        let series = self.vod.borrow().detail.as_ref().map(|s| s.kind == Kind::Series).unwrap_or(false);
        let episode = if series {
            let eps = self.vod.borrow().detail.as_ref().map(|s| s.episodes.clone()).unwrap_or_default();
            self.next_episode_index(&eps)
        } else {
            None
        };
        let Some((entry, eps, i)) = self.detail_entry(episode) else {
            d.set_play_label(if series { "Play".into() } else { "Play".into() });
            d.set_play_note(SharedString::new());
            d.set_can_restart(false);
            return;
        };
        let saved = self.saved_position(&entry);
        let resumable = saved.as_ref().is_some_and(|s| s.resumable());
        let code = eps.get(i).map(episode_code);
        let label = match (resumable, &code) {
            (true, Some(c)) => format!("Resume {c}"),
            (true, None) => "Resume".into(),
            (false, Some(c)) => format!("Play {c}"),
            (false, None) => "Play".into(),
        };
        d.set_play_label(label.into());
        d.set_can_restart(resumable);
        d.set_play_note(match saved.filter(|s| s.resumable()) {
            Some(s) => format!("{} left", duration_label(s.duration - s.position)).into(),
            None => SharedString::new(),
        });
    }

    pub(super) fn detail_play(&self, from_start: bool) {
        let series = self.vod.borrow().detail.as_ref().map(|s| s.kind == Kind::Series).unwrap_or(false);
        let episode = if series {
            let eps = self.vod.borrow().detail.as_ref().map(|s| s.episodes.clone()).unwrap_or_default();
            match self.next_episode_index(&eps) {
                Some(i) => Some(i),
                None => return,
            }
        } else {
            None
        };
        self.detail_play_episode(episode, from_start);
    }

    pub(super) fn detail_episode(&self, index: i32) {
        self.detail_play_episode(Some(index.max(0) as usize), false);
    }

    fn detail_play_episode(&self, episode: Option<usize>, from_start: bool) {
        let Some((entry, eps, i)) = self.detail_entry(episode) else { return };
        let start = if from_start { 0.0 } else { self.saved_position(&entry).filter(|s| s.resumable()).map(|s| s.position).unwrap_or(0.0) };
        self.play_vod(entry, eps, i, start);
    }

    pub(super) fn detail_close(&self) {
        self.vod.borrow_mut().detail = None;
        self.detail_episodes.set_vec(Vec::new());
        if let Some(ui) = self.ui() {
            ui.global::<Detail>().set_open(false);
        }
    }

    // ------------------------------------------------------------------
    // Playing
    // ------------------------------------------------------------------

    fn stream_url(&self, entry: &WatchEntry) -> Option<String> {
        if !entry.url.is_empty() {
            return Some(entry.url.clone());
        }
        let acc = self.xtream_account(entry.source)?;
        Some(match entry.kind {
            Kind::Movies => acc.movie_url(entry.title_id, &entry.ext),
            Kind::Series => acc.episode_url(&entry.episode, &entry.ext),
        })
    }

    pub(super) fn play_vod(&self, entry: WatchEntry, episodes: Rc<Vec<Episode>>, index: usize, start: f64) {
        let Some(ui) = self.ui() else { return };
        self.cancel_autoplay();
        let Some(url) = self.stream_url(&entry) else {
            self.toast("This playlist can't play that title any more.");
            return;
        };
        // Live TV stops; a movie already playing saves where it was.
        self.end_vod();
        if self.playing.get().is_some() {
            if let Some(e) = self.video.borrow_mut().engine.as_mut() {
                e.stop();
            }
            self.playing.set(None);
            self.mark_playing(-1);
            ui.global::<Now>().set_playing_id(-1);
        }
        *self.epg.borrow_mut() = None;
        self.play_gen.set(self.play_gen.get() + 1);
        self.load_started.set(std::time::Instant::now());
        self.clear_picture.set(true);

        let now = ui.global::<Now>();
        now.set_vod(true);
        now.set_name(entry.name.as_str().into());
        now.set_group(entry.subtitle.as_str().into());
        now.set_has_epg(false);
        now.set_favorite(false);
        now.set_protected(false);
        now.set_error_text(SharedString::new());
        now.set_position(start as f32);
        now.set_duration(entry.duration as f32);
        now.set_versions(ModelRc::default());
        for setter in [Now::set_resolution, Now::set_video_codec, Now::set_audio_codec, Now::set_fps, Now::set_decoder] {
            setter(&now, SharedString::new());
        }
        let next = episodes.get(index + 1);
        now.set_has_next(next.is_some());
        now.set_next_label(next.map(|e| format!("{} · {}", episode_code(e), e.title)).unwrap_or_default().into());
        now.set_state(PlayerState::Loading);
        self.stall_timer.stop();

        let page = ui.get_page();
        if page != Page::Player {
            ui.set_player_return(page);
            ui.set_page(Page::Player);
        }
        let gen = self.play_gen.get();
        *self.vod_playing.borrow_mut() = Some(VodPlaying { entry, episodes, index, gen, started: start, fell_back: false, ticks: 0 });
        if !self.open_stream(&url, &Default::default(), start) {
            now.set_error_text("No player engine is installed. Run the setup script, then restart the app.".into());
            now.set_state(PlayerState::Error);
        }
        self.vod_timer.start(slint::TimerMode::Repeated, Duration::from_millis(500), || post(|app| app.vod_tick()));
        ui.invoke_flash_controls();
        ui.window().request_redraw();
    }

    /// Twice a second while a movie or episode plays: the timeline, and the
    /// saved position every few seconds.
    fn vod_tick(&self) {
        let Some(ui) = self.ui() else { return };
        let progress = self.video.borrow_mut().engine.as_mut().and_then(|e| e.progress());
        let Some((pos, dur)) = progress else { return };
        let now = ui.global::<Now>();
        now.set_position(pos as f32);
        now.set_duration(dur as f32);
        let save = {
            let mut p = self.vod_playing.borrow_mut();
            let Some(p) = p.as_mut() else { return };
            p.ticks += 1;
            p.ticks % 20 == 0
        };
        if save {
            self.record_progress(pos, dur, false);
        }
    }

    /// Stores how far the item playing got, newest first.
    fn record_progress(&self, pos: f64, dur: f64, to_disk: bool) {
        let entry = {
            let p = self.vod_playing.borrow();
            let Some(p) = p.as_ref() else { return };
            // Nothing played yet: keep the old position.
            if dur <= 0.0 || (pos <= 0.0 && p.started > 0.0) {
                return;
            }
            let mut e = p.entry.clone();
            e.position = pos;
            e.duration = dur;
            e.updated = config::now_unix();
            e
        };
        {
            let mut c = self.config.borrow_mut();
            c.watch.retain(|w| !w.same_item(&entry));
            c.watch.insert(0, entry);
            c.watch.truncate(config::WATCH_MAX);
        }
        if to_disk {
            self.save();
        }
    }

    /// Saves the position and forgets the movie or episode (playback itself
    /// is stopped by the caller, or replaced by the next stream).
    pub(super) fn end_vod(&self) {
        self.cancel_autoplay();
        if self.vod_playing.borrow().is_none() {
            return;
        }
        let progress = self.video.borrow_mut().engine.as_mut().and_then(|e| e.progress());
        let ended = self.ui().map(|u| u.global::<Now>().get_state() == PlayerState::Ended).unwrap_or(false);
        match progress {
            Some((pos, dur)) => self.record_progress(if ended { dur } else { pos }, dur, true),
            None if ended => {
                let dur = self.vod_playing.borrow().as_ref().map(|p| p.entry.duration).unwrap_or(0.0);
                self.record_progress(dur, dur, true);
            }
            None => {}
        }
        *self.vod_playing.borrow_mut() = None;
        self.vod_timer.stop();
        if let Some(ui) = self.ui() {
            let now = ui.global::<Now>();
            now.set_vod(false);
            now.set_has_next(false);
            now.set_position(0.0);
            now.set_duration(0.0);
        }
    }

    pub(super) fn player_back(&self) {
        let Some(ui) = self.ui() else { return };
        if ui.get_fullscreen() {
            self.toggle_fullscreen();
        }
        self.stop_playback();
        let back = ui.get_player_return();
        ui.set_page(if back == Page::Player { Page::Home } else { back });
        self.after_vod_change();
    }

    /// Progress changed: the grid's bars, the title page and Home.
    fn after_vod_change(&self) {
        if let Some((source, kind, _)) = self.current_catalogue() {
            let p = self.watched_fractions(source, kind);
            *self.vod_grid.progress.borrow_mut() = p;
            self.vod_grid.notify.reset();
        }
        if self.vod.borrow().detail.is_some() {
            let eps = self.vod.borrow().detail.as_ref().map(|s| s.episodes.clone()).unwrap_or_default();
            if !eps.is_empty() {
                // Opens on the season of the episode to watch next.
                self.set_detail_episodes(eps, None);
            }
            self.update_play_button();
        }
        self.refresh_resume();
    }

    pub(super) fn seek(&self, secs: f32) {
        if self.vod_playing.borrow().is_none() {
            return;
        }
        if let Some(e) = self.video.borrow_mut().engine.as_mut() {
            e.seek(secs as f64);
        }
        if let Some(ui) = self.ui() {
            ui.global::<Now>().set_position(secs);
        }
    }

    pub(super) fn skip(&self, delta: f32) {
        let Some(ui) = self.ui() else { return };
        let now = ui.global::<Now>();
        let dur = now.get_duration();
        if dur <= 0.0 {
            return;
        }
        self.seek((now.get_position() + delta).clamp(0.0, (dur - 1.0).max(0.0)));
    }

    pub(super) fn next_episode(&self) {
        let next = {
            let p = self.vod_playing.borrow();
            let Some(p) = p.as_ref() else { return };
            let Some(e) = p.episodes.get(p.index + 1) else { return };
            let mut entry = p.entry.clone();
            entry.episode = e.id.clone();
            entry.subtitle = format!("{} · {}", episode_code(e), e.title);
            entry.url = e.url.clone();
            entry.ext = e.ext.clone();
            entry.season = e.season;
            entry.number = e.number;
            entry.position = 0.0;
            entry.duration = e.duration_secs as f64;
            (entry, p.episodes.clone(), p.index + 1)
        };
        let start = self.saved_position(&next.0).filter(|s| s.resumable()).map(|s| s.position).unwrap_or(0.0);
        self.play_vod(next.0, next.1, next.2, start);
    }

    /// From the start again after the end, else where it stopped.
    pub(super) fn replay_vod(&self) {
        let Some((entry, eps, i)) = self.vod_playing.borrow().as_ref().map(|p| (p.entry.clone(), p.episodes.clone(), p.index)) else { return };
        let ended = self.ui().map(|u| u.global::<Now>().get_state() == PlayerState::Ended).unwrap_or(false);
        let pos = if ended { 0.0 } else { self.ui().map(|u| u.global::<Now>().get_position() as f64).unwrap_or(0.0) };
        *self.vod_playing.borrow_mut() = None;
        self.vod_timer.stop();
        self.play_vod(entry, eps, i, pos);
    }

    pub(super) fn vod_ended(&self) {
        let dur = {
            let p = self.vod_playing.borrow();
            let Some(p) = p.as_ref() else { return };
            if p.gen != self.play_gen.get() {
                return;
            }
            self.ui().map(|u| u.global::<Now>().get_duration() as f64).filter(|d| *d > 0.0).unwrap_or(p.entry.duration)
        };
        self.record_progress(dur, dur, true);
        if let Some(ui) = self.ui() {
            ui.global::<Now>().set_position(dur as f32);
            if ui.get_fullscreen() {
                self.toggle_fullscreen();
            }
            if ui.global::<Now>().get_has_next() {
                ui.global::<Now>().set_autoplay_left(AUTOPLAY_SECS);
                self.autoplay_timer.start(slint::TimerMode::Repeated, Duration::from_secs(1), || post(|app| app.autoplay_tick()));
            }
        }
    }

    /// One second less until the next episode; at zero it plays.
    fn autoplay_tick(&self) {
        let Some(ui) = self.ui() else { return };
        let now = ui.global::<Now>();
        let left = now.get_autoplay_left() - 1;
        if left > 0 {
            now.set_autoplay_left(left);
        } else {
            self.cancel_autoplay();
            self.next_episode();
        }
    }

    pub(super) fn cancel_autoplay(&self) {
        self.autoplay_timer.stop();
        if let Some(ui) = self.ui() {
            ui.global::<Now>().set_autoplay_left(0);
        }
    }

    /// A title that won't open on one engine gets one try on the other.
    pub(super) fn vod_try_other_engine(&self) -> bool {
        let (gen, fell_back) = match self.vod_playing.borrow().as_ref() {
            Some(p) => (p.gen, p.fell_back),
            None => return false,
        };
        if fell_back || gen != self.play_gen.get() {
            return false;
        }
        let Some(current) = self.video.borrow().engine.as_ref().map(|e| e.kind()) else { return false };
        let other = current.other();
        if !probe(other) {
            return false;
        }
        let Some((entry, eps, i, start)) = self.vod_playing.borrow().as_ref().map(|p| (p.entry.clone(), p.episodes.clone(), p.index, p.started)) else {
            return false;
        };
        log::info!("{} couldn't open this title; trying {}", current.label(), other.label());
        self.create_engine(other);
        *self.vod_playing.borrow_mut() = None;
        self.play_vod(entry, eps, i, start);
        if let Some(p) = self.vod_playing.borrow_mut().as_mut() {
            p.fell_back = true;
        }
        self.toast(format!("Trying {} for this title", other.label()));
        true
    }

    // ------------------------------------------------------------------
    // Continue watching, on Home
    // ------------------------------------------------------------------

    pub(super) fn refresh_resume(&self) {
        let source = self.active_source_id();
        let mut seen: HashSet<(Kind, u64)> = HashSet::new();
        let mut waiting = self.resume_waiting.borrow_mut();
        waiting.clear();
        let c = self.config.borrow();
        let cards: Vec<ResumeCard> = c
            .watch
            .iter()
            .enumerate()
            .filter(|(_, w)| Some(w.source) == source && seen.insert((w.kind, w.title_id)) && w.resumable())
            .take(RESUME_CARDS)
            .map(|(i, w)| {
                let image = if w.poster.is_empty() { None } else { self.posters.get(&w.poster) };
                if image.is_none() && !w.poster.is_empty() && self.posters.is_pending(&w.poster) {
                    waiting.insert(w.poster.clone());
                }
                ResumeCard {
                    index: i as i32,
                    title: w.name.as_str().into(),
                    subtitle: if w.subtitle.is_empty() { "Movie".into() } else { w.subtitle.as_str().into() },
                    has_image: image.is_some(),
                    image: image.unwrap_or_default(),
                    progress: w.fraction(),
                    left: format!("{} left", duration_label(w.duration - w.position)).into(),
                }
            })
            .collect();
        drop(c);
        drop(waiting);
        self.home_resume.set_vec(cards);
    }

    pub(super) fn resume_item(&self, index: i32) {
        let Some(entry) = self.config.borrow().watch.get(index.max(0) as usize).cloned() else { return };
        let start = if entry.resumable() { entry.position } else { 0.0 };
        self.play_vod(entry.clone(), Rc::new(Vec::new()), 0, start);
        // Find the episodes after this one, so "Next episode" works.
        if entry.kind == Kind::Series {
            if let Some(acc) = self.xtream_account(entry.source) {
                let gen = self.play_gen.get();
                let id = entry.title_id;
                std::thread::spawn(move || {
                    if let Ok(info) = acc.series_info(id) {
                        post(move |app| app.attach_episodes(gen, info.episodes));
                    }
                });
            } else if let Some((_, _, cat)) = self.current_catalogue().filter(|(s, k, _)| *s == entry.source && *k == Kind::Series) {
                if let Some(t) = cat.titles.iter().find(|t| t.id == entry.title_id) {
                    self.attach_episodes(self.play_gen.get(), t.episodes.clone());
                }
            }
        }
    }

    fn attach_episodes(&self, gen: u64, episodes: Vec<Episode>) {
        let Some(ui) = self.ui() else { return };
        let mut p = self.vod_playing.borrow_mut();
        let Some(p) = p.as_mut().filter(|p| p.gen == gen) else { return };
        let Some(i) = episodes.iter().position(|e| e.id == p.entry.episode) else { return };
        p.index = i;
        let next = episodes.get(i + 1);
        let now = ui.global::<Now>();
        now.set_has_next(next.is_some());
        now.set_next_label(next.map(|e| format!("{} · {}", episode_code(e), e.title)).unwrap_or_default().into());
        p.episodes = Rc::new(episodes);
    }
}

/// "2019 · ★ 7.8 · 1 h 52 min · Action".
fn facts(year: u16, rating: f32, duration_secs: u32, category: &str) -> String {
    let mut parts: Vec<String> = Vec::new();
    if year > 0 {
        parts.push(year.to_string());
    }
    if rating > 0.0 {
        parts.push(format!("★ {:.1}", rating));
    }
    if duration_secs > 0 {
        parts.push(duration_label(duration_secs as f64));
    }
    if !category.is_empty() {
        parts.push(category.to_string());
    }
    parts.join("  ·  ")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn labels() {
        assert_eq!(duration_label(6720.0), "1 h 52 min");
        assert_eq!(duration_label(2880.0), "48 min");
        assert_eq!(facts(2019, 7.84, 0, "Action"), "2019  ·  ★ 7.8  ·  Action");
        assert_eq!(rating_label(0.0), "");
    }
}
