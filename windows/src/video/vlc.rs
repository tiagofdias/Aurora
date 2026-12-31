//! The VLC engine: libVLC 3, loaded at runtime like the other two.
//!
//! libVLC can't draw into another program's OpenGL context, so it decodes
//! into a memory buffer ("vmem") that is uploaded to a texture and scaled
//! into the video target. That costs one copy per frame, so VLC is the third
//! choice; it opens some streams the others don't.

use crate::health;
use super::{cstring, EngineKind, EngineOptions, EngineStatus, PlayState, Shared, StreamHeaders, VideoEngine, VideoTarget};
use glow::HasContext;
use std::ffi::{c_char, c_float, c_int, c_uint, c_void};
use std::ptr::null_mut;
use std::sync::{Arc, Mutex};

type Inst = *mut c_void;
type Player = *mut c_void;
type Media = *mut c_void;

type LockCb = unsafe extern "C" fn(*mut c_void, *mut *mut c_void) -> *mut c_void;
type UnlockCb = unsafe extern "C" fn(*mut c_void, *mut c_void, *const *mut c_void);
type DisplayCb = unsafe extern "C" fn(*mut c_void, *mut c_void);
type FormatCb = unsafe extern "C" fn(*mut *mut c_void, *mut c_char, *mut c_uint, *mut c_uint, *mut c_uint, *mut c_uint) -> c_uint;
type CleanupCb = unsafe extern "C" fn(*mut c_void);
type EventCb = unsafe extern "C" fn(*const Event, *mut c_void);

/// `libvlc_event_t`: the type, the sender, then a union whose first member
/// is what the events used here carry.
#[repr(C)]
struct Event {
    kind: c_int,
    obj: *mut c_void,
    value: c_float,
}

const EV_OPENING: c_int = 0x102;
const EV_BUFFERING: c_int = 0x103;
const EV_PLAYING: c_int = 0x104;
const EV_PAUSED: c_int = 0x105;
const EV_STOPPED: c_int = 0x106;
const EV_END_REACHED: c_int = 0x109;
const EV_ERROR: c_int = 0x10A;
const EV_LENGTH_CHANGED: c_int = 0x111;
const EVENTS: [c_int; 8] = [EV_OPENING, EV_BUFFERING, EV_PLAYING, EV_PAUSED, EV_STOPPED, EV_END_REACHED, EV_ERROR, EV_LENGTH_CHANGED];

/// `libvlc_media_stats_t`.
#[repr(C)]
#[derive(Default)]
struct Stats {
    input: [c_int; 6], // bytes, rates and errors of the input, which this app does not read
    decoded_video: c_int,
    decoded_audio: c_int,
    displayed_pictures: c_int,
    lost_pictures: c_int,
    output: [c_int; 5], // sound and streaming out, not read either
}

struct Api {
    new: unsafe extern "C" fn(c_int, *const *const c_char) -> Inst,
    release: unsafe extern "C" fn(Inst),
    media_new_location: unsafe extern "C" fn(Inst, *const c_char) -> Media,
    media_add_option: unsafe extern "C" fn(Media, *const c_char),
    media_release: unsafe extern "C" fn(Media),
    player_new: unsafe extern "C" fn(Inst) -> Player,
    player_release: unsafe extern "C" fn(Player),
    player_set_media: unsafe extern "C" fn(Player, Media),
    player_play: unsafe extern "C" fn(Player) -> c_int,
    player_set_pause: unsafe extern "C" fn(Player, c_int),
    player_stop: unsafe extern "C" fn(Player),
    player_get_time: unsafe extern "C" fn(Player) -> i64,
    player_set_time: unsafe extern "C" fn(Player, i64),
    player_get_length: unsafe extern "C" fn(Player) -> i64,
    player_event_manager: unsafe extern "C" fn(Player) -> *mut c_void,
    event_attach: unsafe extern "C" fn(*mut c_void, c_int, EventCb, *mut c_void) -> c_int,
    event_detach: unsafe extern "C" fn(*mut c_void, c_int, EventCb, *mut c_void),
    video_set_callbacks: unsafe extern "C" fn(Player, Option<LockCb>, Option<UnlockCb>, Option<DisplayCb>, *mut c_void),
    video_set_format_callbacks: unsafe extern "C" fn(Player, Option<FormatCb>, Option<CleanupCb>),
    player_get_media: unsafe extern "C" fn(Player) -> Media,
    media_get_stats: unsafe extern "C" fn(Media, *mut Stats) -> c_int,
    video_get_size: unsafe extern "C" fn(Player, c_uint, *mut c_uint, *mut c_uint) -> c_int,
    audio_set_volume: unsafe extern "C" fn(Player, c_int) -> c_int,
    audio_set_mute: unsafe extern "C" fn(Player, c_int),
}

impl Api {
    fn load(lib: &libloading::Library) -> Result<Self, String> {
        macro_rules! sym {
            ($name:literal) => {
                unsafe { *lib.get(concat!($name, "\0").as_bytes()).map_err(|e| format!("{}: {e}", $name))? }
            };
        }
        Ok(Self {
            new: sym!("libvlc_new"),
            release: sym!("libvlc_release"),
            media_new_location: sym!("libvlc_media_new_location"),
            media_add_option: sym!("libvlc_media_add_option"),
            media_release: sym!("libvlc_media_release"),
            player_new: sym!("libvlc_media_player_new"),
            player_release: sym!("libvlc_media_player_release"),
            player_set_media: sym!("libvlc_media_player_set_media"),
            player_play: sym!("libvlc_media_player_play"),
            player_set_pause: sym!("libvlc_media_player_set_pause"),
            player_stop: sym!("libvlc_media_player_stop"),
            player_get_time: sym!("libvlc_media_player_get_time"),
            player_set_time: sym!("libvlc_media_player_set_time"),
            player_get_length: sym!("libvlc_media_player_get_length"),
            player_event_manager: sym!("libvlc_media_player_event_manager"),
            event_attach: sym!("libvlc_event_attach"),
            event_detach: sym!("libvlc_event_detach"),
            video_set_callbacks: sym!("libvlc_video_set_callbacks"),
            video_set_format_callbacks: sym!("libvlc_video_set_format_callbacks"),
            player_get_media: sym!("libvlc_media_player_get_media"),
            media_get_stats: sym!("libvlc_media_get_stats"),
            video_get_size: sym!("libvlc_video_get_size"),
            audio_set_volume: sym!("libvlc_audio_set_volume"),
            audio_set_mute: sym!("libvlc_audio_set_mute"),
        })
    }
}

pub(crate) const LIB_NAMES: &[&str] = if cfg!(windows) {
    &["vlc/libvlc.dll", "libvlc.dll"]
} else if cfg!(target_os = "macos") {
    &["libvlc.dylib", "libvlc.5.dylib"]
} else {
    &["libvlc.so.5", "libvlc.so"]
};

/// Frames bigger than this are scaled down by VLC: a 4K buffer would take
/// 33 MB twice over, for a picture shown smaller than that anyway.
const MAX_W: u32 = 1920;
const MAX_H: u32 = 1080;

/// Two RGBA buffers: VLC decodes into one while the other is shown.
#[derive(Default)]
struct Frames {
    width: u32,
    height: u32,
    buffers: [Vec<u8>; 2],
    /// The buffer VLC writes into next.
    back: usize,
    /// A finished frame is waiting in the other buffer.
    fresh: bool,
}

/// Shared with VLC's threads.
struct Ctx {
    shared: Arc<Shared>,
    frames: Mutex<Frames>,
}

unsafe extern "C" fn on_format(opaque: *mut *mut c_void, chroma: *mut c_char, width: *mut c_uint, height: *mut c_uint, pitches: *mut c_uint, lines: *mut c_uint) -> c_uint {
    unsafe {
        let ctx = &*(*opaque as *const Ctx);
        let (mut w, mut h) = (*width, *height);
        if w > MAX_W || h > MAX_H {
            let scale = (MAX_W as f64 / w as f64).min(MAX_H as f64 / h as f64);
            w = ((w as f64 * scale) as u32).max(2) & !1;
            h = ((h as f64 * scale) as u32).max(2) & !1;
        }
        std::ptr::copy_nonoverlapping(b"RGBA".as_ptr() as *const c_char, chroma, 4);
        *width = w;
        *height = h;
        *pitches = w * 4;
        *lines = h;
        if let Ok(mut f) = ctx.frames.lock() {
            let size = (w * h * 4) as usize;
            f.width = w;
            f.height = h;
            for b in f.buffers.iter_mut() {
                b.clear();
                b.resize(size, 0);
                b.shrink_to_fit();
            }
            f.back = 0;
            f.fresh = false;
        }
        1
    }
}

unsafe extern "C" fn on_cleanup(opaque: *mut c_void) {
    let ctx = unsafe { &*(opaque as *const Ctx) };
    if let Ok(mut f) = ctx.frames.lock() {
        *f = Frames::default();
    }
}

unsafe extern "C" fn on_lock(opaque: *mut c_void, planes: *mut *mut c_void) -> *mut c_void {
    unsafe {
        let ctx = &*(opaque as *const Ctx);
        let mut f = ctx.frames.lock().unwrap_or_else(|e| e.into_inner());
        let back = f.back;
        *planes = f.buffers[back].as_mut_ptr() as *mut c_void;
        // The buffer is written after the lock is let go; it isn't touched
        // elsewhere until display() hands it over.
        null_mut()
    }
}

unsafe extern "C" fn on_unlock(_opaque: *mut c_void, _picture: *mut c_void, _planes: *const *mut c_void) {}

unsafe extern "C" fn on_display(opaque: *mut c_void, _picture: *mut c_void) {
    let ctx = unsafe { &*(opaque as *const Ctx) };
    if let Ok(mut f) = ctx.frames.lock() {
        f.back ^= 1;
        f.fresh = true;
    }
    ctx.shared.frame_ready();
}

unsafe extern "C" fn on_event(ev: *const Event, opaque: *mut c_void) {
    let (ctx, ev) = unsafe { (&*(opaque as *const Ctx), &*ev) };
    let state = match ev.kind {
        EV_OPENING => PlayState::Loading,
        EV_BUFFERING => {
            let pct = ev.value.clamp(0.0, 100.0) as u8;
            ctx.shared.update_status(|s| {
                // VLC reports buffering while it plays too; only a start or
                // a stall shows it.
                if pct < 100 && matches!(s.state, PlayState::Loading | PlayState::Buffering(_)) {
                    s.state = PlayState::Buffering(pct);
                }
            });
            return;
        }
        EV_PLAYING => PlayState::Playing,
        EV_PAUSED => PlayState::Paused,
        EV_STOPPED => {
            // VLC stops by itself after the end; the end stays on screen.
            ctx.shared.update_status(|s| {
                if s.state != PlayState::Ended {
                    s.state = PlayState::Idle;
                }
            });
            return;
        }
        EV_END_REACHED => PlayState::Ended,
        EV_ERROR => PlayState::Error("VLC couldn't open this stream.".into()),
        _ => return,
    };
    ctx.shared.update_status(|s| s.state = state);
}

pub struct VlcEngine {
    api: Api,
    inst: Inst,
    player: Player,
    ctx: *mut Ctx,
    gl: Option<glow::Context>,
    texture: Option<glow::Texture>,
    read_fbo: Option<glow::Framebuffer>,
    tex_size: (u32, u32),
    /// The picture's shape. VLC can hand over frames stretched to its idea
    /// of the screen's pixel shape, so this comes from the video itself.
    aspect: Option<f64>,
    stopped: bool,
    opts: EngineOptions,
}

impl VlcEngine {
    pub fn new(shared: Arc<Shared>, opts: &EngineOptions) -> Result<Self, String> {
        let lib = super::engine_library(LIB_NAMES)?;
        let api = Api::load(lib)?;
        let hw = if opts.hardware_decoding { "--avcodec-hw=any" } else { "--avcodec-hw=none" };
        let args: Vec<std::ffi::CString> = [
            "--quiet",
            "--no-video-title-show",
            "--no-osd",
            "--no-snapshot-preview",
            "--no-sub-autodetect-file",
            hw,
        ]
        .iter()
        .map(|a| cstring(a))
        .collect();
        let argv: Vec<*const c_char> = args.iter().map(|a| a.as_ptr()).collect();
        let inst = unsafe { (api.new)(argv.len() as c_int, argv.as_ptr()) };
        if inst.is_null() {
            return Err("libVLC didn't start (its plugins folder may be missing)".into());
        }
        let player = unsafe { (api.player_new)(inst) };
        if player.is_null() {
            unsafe { (api.release)(inst) };
            return Err("libVLC couldn't create a player".into());
        }
        let ctx = Box::into_raw(Box::new(Ctx { shared, frames: Mutex::new(Frames::default()) }));
        unsafe {
            (api.video_set_callbacks)(player, Some(on_lock), Some(on_unlock), Some(on_display), ctx as *mut c_void);
            (api.video_set_format_callbacks)(player, Some(on_format), Some(on_cleanup));
            let em = (api.player_event_manager)(player);
            for ev in EVENTS {
                (api.event_attach)(em, ev, on_event, ctx as *mut c_void);
            }
            (api.audio_set_volume)(player, (opts.volume.clamp(0.0, 1.0) * 100.0).round() as c_int);
            (api.audio_set_mute)(player, opts.muted as c_int);
        }
        Ok(Self { api, inst, player, ctx, gl: None, texture: None, read_fbo: None, tex_size: (0, 0), aspect: None, stopped: true, opts: opts.clone() })
    }

    fn shared(&self) -> &Shared {
        unsafe { &(*self.ctx).shared }
    }
}

impl VideoEngine for VlcEngine {
    fn kind(&self) -> EngineKind {
        EngineKind::Vlc
    }

    unsafe fn init_gl(&mut self) -> Result<(), String> {
        let gl = unsafe { glow::Context::from_loader_function_cstr(|name| super::gl_proc(name.as_ptr()) as *const c_void) };
        unsafe {
            self.texture = Some(gl.create_texture()?);
            self.read_fbo = Some(gl.create_framebuffer()?);
        }
        self.gl = Some(gl);
        self.tex_size = (0, 0);
        Ok(())
    }

    unsafe fn render(&mut self, target: &VideoTarget) {
        let (Some(gl), Some(tex), Some(fbo)) = (self.gl.as_ref(), self.texture, self.read_fbo) else { return };
        let ctx = unsafe { &*self.ctx };
        unsafe {
            let (w, h) = {
                let mut f = ctx.frames.lock().unwrap_or_else(|e| e.into_inner());
                let (w, h) = (f.width, f.height);
                if w == 0 || h == 0 || self.stopped {
                    drop(f);
                    gl.clear_color(0.0, 0.0, 0.0, 1.0);
                    gl.clear(glow::COLOR_BUFFER_BIT);
                    return;
                }
                gl.bind_texture(glow::TEXTURE_2D, Some(tex));
                if self.tex_size != (w, h) {
                    self.aspect = None;
                    gl.tex_image_2d(glow::TEXTURE_2D, 0, glow::RGBA8 as i32, w as i32, h as i32, 0, glow::RGBA, glow::UNSIGNED_BYTE, glow::PixelUnpackData::Slice(None));
                    gl.tex_parameter_i32(glow::TEXTURE_2D, glow::TEXTURE_MIN_FILTER, glow::LINEAR as i32);
                    gl.tex_parameter_i32(glow::TEXTURE_2D, glow::TEXTURE_MAG_FILTER, glow::LINEAR as i32);
                    self.tex_size = (w, h);
                    f.fresh = true;
                }
                if f.fresh {
                    let front = f.back ^ 1;
                    gl.tex_sub_image_2d(glow::TEXTURE_2D, 0, 0, 0, w as i32, h as i32, glow::RGBA, glow::UNSIGNED_BYTE, glow::PixelUnpackData::Slice(Some(&f.buffers[front])));
                    f.fresh = false;
                }
                (w, h)
            };
            if self.aspect.is_none() {
                let (mut vw, mut vh) = (0, 0);
                if (self.api.video_get_size)(self.player, 0, &mut vw, &mut vh) == 0 && vw > 0 && vh > 0 {
                    self.aspect = Some(vw as f64 / vh as f64);
                }
            }
            let aspect = self.aspect.unwrap_or(w as f64 / h as f64);
            // Letterbox into the target, top row up.
            let (tw, th) = (target.width as f64, target.height as f64);
            let (dw, dh) = if tw / th > aspect { (th * aspect, th) } else { (tw, tw / aspect) };
            let (dw, dh) = (dw.round() as i32, dh.round() as i32);
            let (dx, dy) = ((target.width as i32 - dw) / 2, (target.height as i32 - dh) / 2);
            gl.bind_framebuffer(glow::DRAW_FRAMEBUFFER, Some(target.fbo));
            gl.clear_color(0.0, 0.0, 0.0, 1.0);
            gl.clear(glow::COLOR_BUFFER_BIT);
            gl.bind_framebuffer(glow::READ_FRAMEBUFFER, Some(fbo));
            gl.framebuffer_texture_2d(glow::READ_FRAMEBUFFER, glow::COLOR_ATTACHMENT0, glow::TEXTURE_2D, Some(tex), 0);
            gl.blit_framebuffer(0, 0, w as i32, h as i32, dx, dy + dh, dx + dw, dy, glow::COLOR_BUFFER_BIT, glow::LINEAR);
        }
    }

    unsafe fn release_gl(&mut self) {
        if let Some(gl) = self.gl.take() {
            unsafe {
                if let Some(t) = self.texture.take() {
                    gl.delete_texture(t);
                }
                if let Some(f) = self.read_fbo.take() {
                    gl.delete_framebuffer(f);
                }
            }
        }
        self.tex_size = (0, 0);
    }

    fn load(&mut self, url: &str, headers: &StreamHeaders, start_secs: f64) {
        self.shared().update_status(|s| *s = EngineStatus { state: PlayState::Loading, ..Default::default() });
        let c = cstring(url);
        unsafe {
            let media = (self.api.media_new_location)(self.inst, c.as_ptr());
            if media.is_null() {
                self.shared().update_status(|s| s.state = PlayState::Error("VLC couldn't read this address.".into()));
                return;
            }
            let ua = if headers.user_agent.is_empty() { self.opts.user_agent.clone() } else { headers.user_agent.clone() };
            let mut options = vec![format!(":http-user-agent={ua}"), format!(":network-caching={}", self.opts.buffer_ms.max(300))];
            if !headers.referrer.is_empty() {
                options.push(format!(":http-referrer={}", headers.referrer));
            }
            if start_secs > 0.0 {
                options.push(format!(":start-time={start_secs:.1}"));
            }
            for o in options {
                let o = cstring(&o);
                (self.api.media_add_option)(media, o.as_ptr());
            }
            (self.api.player_set_media)(self.player, media);
            (self.api.media_release)(media);
            if (self.api.player_play)(self.player) != 0 {
                log::warn!("VLC refused to play");
            }
        }
        self.stopped = false;
    }

    fn stop(&mut self) {
        // libvlc_media_player_stop waits for VLC's threads; the media is
        // dropped by the next load, so pausing is enough to go quiet now.
        unsafe { (self.api.player_set_pause)(self.player, 1) };
        self.stopped = true;
        self.shared().update_status(|s| *s = EngineStatus::default());
        self.shared().frame_ready();
    }

    fn set_paused(&mut self, paused: bool) {
        if !self.stopped {
            unsafe { (self.api.player_set_pause)(self.player, paused as c_int) };
        }
    }

    fn set_volume(&mut self, volume: f32) {
        unsafe { (self.api.audio_set_volume)(self.player, (volume.clamp(0.0, 1.0) * 100.0).round() as c_int) };
    }

    fn set_muted(&mut self, muted: bool) {
        unsafe { (self.api.audio_set_mute)(self.player, muted as c_int) };
    }

    fn seek(&mut self, secs: f64) {
        if !self.stopped {
            unsafe { (self.api.player_set_time)(self.player, (secs.max(0.0) * 1000.0) as i64) };
        }
    }

    /// VLC draws the last picture again and again while a stream is dry, so
    /// this counts what it decodes.
    fn frames(&self) -> Option<health::Frames> {
        let mut stats = Stats::default();
        unsafe {
            let media = (self.api.player_get_media)(self.player);
            if media.is_null() {
                return None;
            }
            (self.api.media_get_stats)(media, &mut stats);
            (self.api.media_release)(media);
        }
        let (decoded, lost) = (stats.decoded_video.max(0) as u64, stats.lost_pictures.max(0) as u64);
        (decoded > 0).then(|| health::Frames { shown: decoded.saturating_sub(lost), lost })
    }

    fn progress(&mut self) -> Option<(f64, f64)> {
        if self.stopped {
            return None;
        }
        let (pos, len) = unsafe { ((self.api.player_get_time)(self.player), (self.api.player_get_length)(self.player)) };
        (len > 0).then(|| (pos.max(0) as f64 / 1000.0, len as f64 / 1000.0))
    }
}

impl Drop for VlcEngine {
    fn drop(&mut self) {
        // Runs on the engine-shutdown thread (see `dispose`), so the waits
        // inside stop and release never hold up the window.
        unsafe {
            let em = (self.api.player_event_manager)(self.player);
            for ev in EVENTS {
                (self.api.event_detach)(em, ev, on_event, self.ctx as *mut c_void);
            }
            (self.api.player_stop)(self.player);
            (self.api.player_release)(self.player);
            (self.api.release)(self.inst);
            drop(Box::from_raw(self.ctx));
        }
    }
}
