//! libmpv engine, bound to mpv's client API (`client.h`, `render.h`,
//! `render_gl.h`), API version 2.x.
//!
//! libmpv is loaded at runtime (`libmpv-2.dll`, `libmpv.so.2`, `libmpv.2.dylib`)
//! and renders into our OpenGL texture through the render API.

use crate::health::Frames;
use super::{cstring, gl_proc, EngineKind, EngineOptions, EngineStatus, PlayState, Shared, StreamHeaders, VideoEngine, VideoTarget};
use std::ffi::{c_char, c_int, c_void, CStr};
use std::ptr::{null, null_mut};
use std::sync::Arc;

type Handle = *mut c_void; // mpv_handle*
type RenderCtx = *mut c_void; // mpv_render_context*

#[repr(C)]
struct RenderParam {
    kind: c_int,
    data: *mut c_void,
}

#[repr(C)]
struct OpenGlInitParams {
    get_proc_address: Option<unsafe extern "C" fn(ctx: *mut c_void, name: *const c_char) -> *mut c_void>,
    get_proc_address_ctx: *mut c_void,
}

#[repr(C)]
struct OpenGlFbo {
    fbo: c_int,
    w: c_int,
    h: c_int,
    internal_format: c_int,
}

#[repr(C)]
struct Event {
    event_id: c_int,
    error: c_int,
    reply_userdata: u64,
    data: *mut c_void,
}

#[repr(C)]
struct EventProperty {
    name: *const c_char,
    format: c_int,
    data: *mut c_void,
}

#[repr(C)]
struct EventEndFile {
    reason: c_int,
    error: c_int,
}

const RENDER_PARAM_INVALID: c_int = 0;
const RENDER_PARAM_API_TYPE: c_int = 1;
const RENDER_PARAM_OPENGL_INIT_PARAMS: c_int = 2;
const RENDER_PARAM_OPENGL_FBO: c_int = 3;
const RENDER_PARAM_FLIP_Y: c_int = 4;
const RENDER_UPDATE_FRAME: u64 = 1;

const EVENT_NONE: c_int = 0;
const EVENT_SHUTDOWN: c_int = 1;
const EVENT_GET_PROPERTY_REPLY: c_int = 3;
const EVENT_START_FILE: c_int = 6;
const EVENT_END_FILE: c_int = 7;
const EVENT_FILE_LOADED: c_int = 8;
const EVENT_PLAYBACK_RESTART: c_int = 21;
const EVENT_PROPERTY_CHANGE: c_int = 22;

const END_FILE_EOF: c_int = 0;
const END_FILE_ERROR: c_int = 4;

const FORMAT_STRING: c_int = 1;
const FORMAT_FLAG: c_int = 3;
const FORMAT_INT64: c_int = 4;
const FORMAT_DOUBLE: c_int = 5;

struct Api {
    create: unsafe extern "C" fn() -> Handle,
    initialize: unsafe extern "C" fn(Handle) -> c_int,
    terminate_destroy: unsafe extern "C" fn(Handle),
    set_option_string: unsafe extern "C" fn(Handle, *const c_char, *const c_char) -> c_int,
    command_async: unsafe extern "C" fn(Handle, u64, *const *const c_char) -> c_int,
    observe_property: unsafe extern "C" fn(Handle, u64, *const c_char, c_int) -> c_int,
    get_property_async: unsafe extern "C" fn(Handle, u64, *const c_char, c_int) -> c_int,
    wait_event: unsafe extern "C" fn(Handle, f64) -> *mut Event,
    set_wakeup_callback: unsafe extern "C" fn(Handle, Option<unsafe extern "C" fn(*mut c_void)>, *mut c_void),
    error_string: unsafe extern "C" fn(c_int) -> *const c_char,
    render_context_create: unsafe extern "C" fn(*mut RenderCtx, Handle, *mut RenderParam) -> c_int,
    render_context_set_update_callback:
        unsafe extern "C" fn(RenderCtx, Option<unsafe extern "C" fn(*mut c_void)>, *mut c_void),
    render_context_update: unsafe extern "C" fn(RenderCtx) -> u64,
    render_context_render: unsafe extern "C" fn(RenderCtx, *mut RenderParam) -> c_int,
    render_context_free: unsafe extern "C" fn(RenderCtx),
}

impl Api {
    fn load(lib: &libloading::Library) -> Result<Self, String> {
        macro_rules! sym {
            ($name:literal) => {
                unsafe { *lib.get(concat!($name, "\0").as_bytes()).map_err(|e| format!("{}: {e}", $name))? }
            };
        }
        Ok(Self {
            create: sym!("mpv_create"),
            initialize: sym!("mpv_initialize"),
            terminate_destroy: sym!("mpv_terminate_destroy"),
            set_option_string: sym!("mpv_set_option_string"),
            command_async: sym!("mpv_command_async"),
            observe_property: sym!("mpv_observe_property"),
            get_property_async: sym!("mpv_get_property_async"),
            wait_event: sym!("mpv_wait_event"),
            set_wakeup_callback: sym!("mpv_set_wakeup_callback"),
            error_string: sym!("mpv_error_string"),
            render_context_create: sym!("mpv_render_context_create"),
            render_context_set_update_callback: sym!("mpv_render_context_set_update_callback"),
            render_context_update: sym!("mpv_render_context_update"),
            render_context_render: sym!("mpv_render_context_render"),
            render_context_free: sym!("mpv_render_context_free"),
        })
    }
}

pub(crate) const LIB_NAMES: &[&str] = if cfg!(windows) {
    &["libmpv-2.dll", "mpv-2.dll", "mpv-1.dll"]
} else if cfg!(target_os = "macos") {
    &["libmpv.2.dylib", "libmpv.dylib"]
} else {
    &["libmpv.so.2", "libmpv.so.1", "libmpv.so"]
};

pub struct MpvEngine {
    api: Api,
    handle: Handle,
    render: RenderCtx,
    shared: *const Shared, // Arc kept alive by `_shared`; raw for callbacks
    _shared: Arc<Shared>,
    paused: bool,
    default_ua: String,
    /// Playback position and length in seconds, as last reported.
    position: f64,
    duration: f64,
    lost_frames: u64,
}

unsafe extern "C" fn on_wakeup(opaque: *mut c_void) {
    let shared = unsafe { &*(opaque as *const Shared) };
    shared.events_pending();
}

unsafe extern "C" fn on_update(opaque: *mut c_void) {
    let shared = unsafe { &*(opaque as *const Shared) };
    shared.frame_ready();
}

unsafe extern "C" fn get_proc(_ctx: *mut c_void, name: *const c_char) -> *mut c_void {
    gl_proc(name)
}

impl MpvEngine {
    pub fn new(shared: Arc<Shared>, opts: &EngineOptions) -> Result<Self, String> {
        let lib = super::engine_library(LIB_NAMES).map_err(|e| format!("libmpv not found ({e})"))?;
        let api = Api::load(&lib)?;
        let handle = unsafe { (api.create)() };
        if handle.is_null() {
            return Err("libmpv could not create a player".into());
        }
        let shared_ptr = Arc::as_ptr(&shared);
        let engine = Self { api, handle, render: null_mut(), shared: shared_ptr, _shared: shared, paused: false, default_ua: opts.user_agent.clone(), position: 0.0, duration: 0.0, lost_frames: 0 };

        let hwdec = if opts.hardware_decoding { "auto-safe" } else { "no" };
        let cache_secs = format!("{}", (opts.buffer_ms as f64 / 1000.0).max(1.0) * 4.0);
        let options: [(&str, &str); 30] = [
            ("vo", "libmpv"),
            ("hwdec", hwdec),
            ("terminal", "no"),
            ("msg-level", "all=warn"),
            ("idle", "yes"),
            ("keep-open", "no"),
            ("input-default-bindings", "no"),
            ("input-vo-keyboard", "no"),
            ("osc", "no"),
            // Skip mpv's built-in Lua scripts (stats, console, menus): they cost
            // threads and memory and the app draws its own interface.
            ("load-scripts", "no"),
            ("load-stats-overlay", "no"),
            ("load-console", "no"),
            ("load-select", "no"),
            ("load-commands", "no"),
            ("load-positioning", "no"),
            ("load-auto-profiles", "no"),
            ("input-builtin-bindings", "no"),
            ("osd-level", "0"),
            ("ytdl", "no"),
            ("audio-client-name", "Aurora IPTV"),
            ("user-agent", &opts.user_agent),
            ("network-timeout", "15"),
            ("cache", "yes"),
            ("cache-pause-initial", "no"),
            ("demuxer-readahead-secs", &cache_secs),
            ("demuxer-max-bytes", "32MiB"),
            ("demuxer-max-back-bytes", "8MiB"),
            ("stream-lavf-o", "reconnect=1,reconnect_streamed=1,reconnect_on_network_error=1,reconnect_delay_max=5"),
            ("video-sync", "audio"),
            ("vd-lavc-threads", "0"),
        ];
        for (k, v) in options {
            engine.set_option(k, v);
        }
        // Extra mpv options for power users: AURORA_MPV_OPTIONS="key=value;key=value"
        if let Ok(extra) = std::env::var("AURORA_MPV_OPTIONS") {
            for kv in extra.split(';') {
                if let Some((k, v)) = kv.split_once('=') {
                    engine.set_option(k.trim(), v.trim());
                }
            }
        }
        if std::env::var_os("AURORA_DEBUG").is_some() {
            engine.set_option("terminal", "yes");
            engine.set_option("msg-level", "all=v");
        }
        engine.set_option("volume", &format!("{}", (opts.volume * 100.0).round()));
        engine.set_option("mute", if opts.muted { "yes" } else { "no" });

        let rc = unsafe { (engine.api.initialize)(engine.handle) };
        if rc < 0 {
            return Err(format!("libmpv failed to start: {}", engine.error(rc)));
        }
        unsafe {
            for (id, name, fmt) in [
                (1u64, c"pause", FORMAT_FLAG),
                (2, c"paused-for-cache", FORMAT_FLAG),
                (3, c"cache-buffering-state", FORMAT_INT64),
                (4, c"video-params/w", FORMAT_INT64),
                (5, c"video-params/h", FORMAT_INT64),
                (6, c"video-codec", FORMAT_STRING),
                (7, c"audio-codec-name", FORMAT_STRING),
                (8, c"container-fps", FORMAT_DOUBLE),
                (9, c"hwdec-current", FORMAT_STRING),
                (10, c"duration", FORMAT_DOUBLE),
                (11, c"frame-drop-count", FORMAT_INT64),
            ] {
                (engine.api.observe_property)(engine.handle, id, name.as_ptr(), fmt);
            }
            (engine.api.set_wakeup_callback)(engine.handle, Some(on_wakeup), engine.shared as *mut c_void);
        }
        Ok(engine)
    }

    fn shared(&self) -> &Shared {
        unsafe { &*self.shared }
    }

    fn error(&self, code: c_int) -> String {
        unsafe { CStr::from_ptr((self.api.error_string)(code)).to_string_lossy().into_owned() }
    }

    fn set_option(&self, k: &str, v: &str) {
        let (k, v) = (cstring(k), cstring(v));
        unsafe { (self.api.set_option_string)(self.handle, k.as_ptr(), v.as_ptr()) };
    }

    /// Sets a property without waiting: mpv's core can be busy opening a
    /// stream, and a synchronous set would block the window until it is done.
    /// Commands run in order, so this still lands before a later loadfile.
    fn set_property(&self, k: &str, v: &str) {
        self.command(&["set", k, v]);
    }

    fn command(&self, args: &[&str]) {
        let owned: Vec<_> = args.iter().map(|a| cstring(a)).collect();
        let mut ptrs: Vec<*const c_char> = owned.iter().map(|c| c.as_ptr()).collect();
        ptrs.push(null());
        unsafe { (self.api.command_async)(self.handle, 0, ptrs.as_ptr()) };
    }

    fn on_property(&mut self, p: &EventProperty) {
        let name = unsafe { CStr::from_ptr(p.name) }.to_bytes();
        let flag = || p.format == FORMAT_FLAG && !p.data.is_null() && unsafe { *(p.data as *const c_int) } != 0;
        let int = || if p.format == FORMAT_INT64 && !p.data.is_null() { unsafe { *(p.data as *const i64) } } else { 0 };
        let dbl = || if p.format == FORMAT_DOUBLE && !p.data.is_null() { unsafe { *(p.data as *const f64) } } else { 0.0 };
        let string = || {
            if p.format == FORMAT_STRING && !p.data.is_null() {
                let s = unsafe { *(p.data as *const *const c_char) };
                if s.is_null() { String::new() } else { unsafe { CStr::from_ptr(s) }.to_string_lossy().into_owned() }
            } else {
                String::new()
            }
        };
        let paused = self.paused;
        match name {
            b"pause" => {
                self.paused = flag();
                let paused = self.paused;
                self.shared().update_status(|s| {
                    if paused {
                        s.state = PlayState::Paused
                    } else if s.state == PlayState::Paused {
                        s.state = PlayState::Playing
                    }
                });
            }
            b"paused-for-cache" => {
                let waiting = flag();
                self.shared().update_status(|s| {
                    if waiting {
                        s.state = PlayState::Buffering(0)
                    } else if matches!(s.state, PlayState::Buffering(_)) {
                        s.state = if paused { PlayState::Paused } else { PlayState::Playing }
                    }
                });
            }
            b"cache-buffering-state" => {
                let pct = int().clamp(0, 100) as u8;
                self.shared().update_status(|s| {
                    if let PlayState::Buffering(_) = s.state {
                        s.state = PlayState::Buffering(pct)
                    }
                });
            }
            b"video-params/w" => {
                let v = int() as i32;
                self.shared().update_status(|s| s.width = v)
            }
            b"video-params/h" => {
                let v = int() as i32;
                self.shared().update_status(|s| s.height = v)
            }
            b"video-codec" => {
                let v = string();
                self.shared().update_status(|s| s.video_codec = v)
            }
            b"audio-codec-name" => {
                let v = string();
                self.shared().update_status(|s| s.audio_codec = v)
            }
            b"container-fps" => {
                let v = dbl() as f32;
                self.shared().update_status(|s| s.fps = v)
            }
            b"frame-drop-count" => self.lost_frames = int().max(0) as u64,
            b"duration" => self.duration = dbl(),
            b"time-pos" if p.format == FORMAT_DOUBLE => self.position = dbl(),
            b"hwdec-current" => {
                let v = string();
                self.shared().update_status(|s| s.hwdec = if v == "no" { "software".into() } else { v })
            }
            _ => {}
        }
    }
}

impl VideoEngine for MpvEngine {
    fn kind(&self) -> EngineKind {
        EngineKind::Mpv
    }

    unsafe fn init_gl(&mut self) -> Result<(), String> {
        if !self.render.is_null() {
            return Ok(());
        }
        let mut init = OpenGlInitParams { get_proc_address: Some(get_proc), get_proc_address_ctx: null_mut() };
        let mut params = [
            RenderParam { kind: RENDER_PARAM_API_TYPE, data: c"opengl".as_ptr() as *mut c_void },
            RenderParam { kind: RENDER_PARAM_OPENGL_INIT_PARAMS, data: (&mut init as *mut OpenGlInitParams).cast() },
            RenderParam { kind: RENDER_PARAM_INVALID, data: null_mut() },
        ];
        let mut ctx: RenderCtx = null_mut();
        let rc = unsafe { (self.api.render_context_create)(&mut ctx, self.handle, params.as_mut_ptr()) };
        if rc < 0 {
            return Err(format!("mpv could not use OpenGL: {}", self.error(rc)));
        }
        self.render = ctx;
        unsafe { (self.api.render_context_set_update_callback)(ctx, Some(on_update), self.shared as *mut c_void) };
        Ok(())
    }

    unsafe fn render(&mut self, target: &VideoTarget) {
        if self.render.is_null() {
            return;
        }
        unsafe {
            let flags = (self.api.render_context_update)(self.render);
            let _ = flags & RENDER_UPDATE_FRAME; // always draw: the target may have been resized
            let mut fbo = OpenGlFbo { fbo: target.fbo_id() as c_int, w: target.width as c_int, h: target.height as c_int, internal_format: 0 };
            let mut flip: c_int = 1; // our texture is sampled bottom-left first
            let mut params = [
                RenderParam { kind: RENDER_PARAM_OPENGL_FBO, data: (&mut fbo as *mut OpenGlFbo).cast() },
                RenderParam { kind: RENDER_PARAM_FLIP_Y, data: (&mut flip as *mut c_int).cast() },
                RenderParam { kind: RENDER_PARAM_INVALID, data: null_mut() },
            ];
            (self.api.render_context_render)(self.render, params.as_mut_ptr());
        }
    }

    unsafe fn release_gl(&mut self) {
        if !self.render.is_null() {
            unsafe {
                (self.api.render_context_set_update_callback)(self.render, None, null_mut());
                (self.api.render_context_free)(self.render);
            }
            self.render = null_mut();
        }
    }

    fn load(&mut self, url: &str, headers: &StreamHeaders, start_secs: f64) {
        self.shared().update_status(|s| *s = EngineStatus { state: PlayState::Loading, ..Default::default() });
        (self.position, self.duration) = (0.0, 0.0);
        // "start" stays set for later files, so every load sets it.
        self.set_property("start", &if start_secs > 0.0 { format!("{start_secs:.1}") } else { "none".into() });
        self.set_property("pause", "no");
        let ua = if headers.user_agent.is_empty() { self.default_ua.clone() } else { headers.user_agent.clone() };
        self.set_property("user-agent", &ua);
        self.set_property("referrer", &headers.referrer);
        // One list entry per header, so commas inside values stay intact.
        self.command(&["change-list", "http-header-fields", "clr", ""]);
        for (n, v) in &headers.extra {
            self.command(&["change-list", "http-header-fields", "append", &format!("{n}: {v}")]);
        }
        self.command(&["loadfile", url, "replace"]);
    }

    fn stop(&mut self) {
        self.command(&["stop"]);
        self.shared().update_status(|s| *s = EngineStatus::default());
    }

    fn set_paused(&mut self, paused: bool) {
        self.set_property("pause", if paused { "yes" } else { "no" });
    }

    fn seek(&mut self, secs: f64) {
        self.position = secs.max(0.0);
        self.command(&["seek", &format!("{:.1}", secs.max(0.0)), "absolute"]);
    }

    fn frames(&self) -> Option<Frames> {
        self.shared().frames().map(|shown| Frames { shown, lost: self.lost_frames })
    }

    fn progress(&mut self) -> Option<(f64, f64)> {
        // Ask for the next reading without waiting; it lands in pump().
        unsafe { (self.api.get_property_async)(self.handle, 0, c"time-pos".as_ptr(), FORMAT_DOUBLE) };
        (self.duration > 0.0).then_some((self.position, self.duration))
    }

    fn set_volume(&mut self, volume: f32) {
        self.set_property("volume", &format!("{}", (volume.clamp(0.0, 1.0) * 100.0).round()));
    }

    fn set_muted(&mut self, muted: bool) {
        self.set_property("mute", if muted { "yes" } else { "no" });
    }

    fn pump(&mut self) {
        self.shared().take_events();
        loop {
            let ev = unsafe { &*(self.api.wait_event)(self.handle, 0.0) };
            match ev.event_id {
                EVENT_NONE | EVENT_SHUTDOWN => break,
                EVENT_START_FILE => self.shared().update_status(|s| s.state = PlayState::Loading),
                EVENT_FILE_LOADED | EVENT_PLAYBACK_RESTART => {
                    let paused = self.paused;
                    self.shared().update_status(|s| {
                        if !matches!(s.state, PlayState::Buffering(_)) {
                            s.state = if paused { PlayState::Paused } else { PlayState::Playing }
                        }
                    })
                }
                EVENT_END_FILE => {
                    if let Some(end) = unsafe { (ev.data as *const EventEndFile).as_ref() } {
                        match end.reason {
                            END_FILE_ERROR => {
                                let msg = format!("This stream could not be opened ({}).", self.error(end.error));
                                self.shared().update_status(|s| s.state = PlayState::Error(msg));
                            }
                            END_FILE_EOF => self.shared().update_status(|s| s.state = PlayState::Ended),
                            _ => {}
                        }
                    }
                }
                EVENT_PROPERTY_CHANGE | EVENT_GET_PROPERTY_REPLY => {
                    if let Some(p) = unsafe { (ev.data as *const EventProperty).as_ref() } {
                        self.on_property(p);
                    }
                }
                _ => {}
            }
        }
    }
}

impl Drop for MpvEngine {
    fn drop(&mut self) {
        unsafe {
            (self.api.set_wakeup_callback)(self.handle, None, null_mut());
            if !self.render.is_null() {
                // Should have been released with the GL context current; freeing
                // here is still better than leaking the decoder threads.
                (self.api.render_context_free)(self.render);
            }
            (self.api.terminate_destroy)(self.handle);
        }
    }
}
