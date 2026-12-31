//! MDK engine, bound to the MDK SDK's C API (`mdk/c/Player.h`, SDK 0.40).
//!
//! The SDK is loaded at runtime (`mdk.dll`, `libmdk.so.0`, `libmdk.dylib`) and
//! renders into our OpenGL texture through its "foreign context" mode.

use crate::health::Frames;
use super::{cstring, gl_proc, EngineKind, EngineOptions, PlayState, Shared, StreamHeaders, VideoEngine, VideoTarget};
use std::ffi::{c_char, c_void, CStr};
use std::ptr::{null, null_mut};
use std::sync::Arc;

type P = *const c_void; // a slot of the API table this app does not call
type Obj = *mut c_void; // struct mdkPlayer*

#[repr(C)]
#[derive(Clone, Copy)]
struct RenderCallback {
    cb: Option<unsafe extern "C" fn(vo_opaque: *mut c_void, opaque: *mut c_void)>,
    opaque: *mut c_void,
}

#[repr(C)]
#[derive(Clone, Copy)]
struct StateChangedCallback {
    cb: Option<unsafe extern "C" fn(state: i32, opaque: *mut c_void)>,
    opaque: *mut c_void,
}

#[repr(C)]
#[derive(Clone, Copy)]
struct MediaStatusCallback {
    cb: Option<unsafe extern "C" fn(old: i32, new: i32, opaque: *mut c_void) -> bool>,
    opaque: *mut c_void,
}

#[repr(C)]
#[derive(Clone, Copy)]
struct MediaEventCallback {
    cb: Option<unsafe extern "C" fn(ev: *const MediaEvent, opaque: *mut c_void) -> bool>,
    opaque: *mut c_void,
}

#[repr(C)]
struct MediaEvent {
    error: i64,
    category: *const c_char,
    detail: *const c_char,
    union_a: i32,
    union_b: i32,
}

/// `mdkPlayerAPI`: a table of function pointers. Order and count must match
/// the header exactly, up to the last entry used here.
#[repr(C)]
struct PlayerApi {
    object: Obj,
    set_mute: unsafe extern "C" fn(Obj, bool),
    set_volume: unsafe extern "C" fn(Obj, f32),
    set_media: unsafe extern "C" fn(Obj, *const c_char),
    set_media_for_type: P,
    url: P,
    set_preload_immediately: P,
    set_next_media: P,
    current_media_changed: P,
    set_audio_backends: P,
    set_audio_decoders: P,
    set_video_decoders: unsafe extern "C" fn(Obj, *const *const c_char),
    set_timeout: P,
    prepare: unsafe extern "C" fn(Obj, i64, PrepareCallback, i32),
    media_info: unsafe extern "C" fn(Obj) -> *const MediaInfo,
    set_state: unsafe extern "C" fn(Obj, i32),
    state: unsafe extern "C" fn(Obj) -> i32,
    on_state_changed: unsafe extern "C" fn(Obj, StateChangedCallback),
    wait_for: unsafe extern "C" fn(Obj, i32, std::ffi::c_long) -> bool,
    media_status: unsafe extern "C" fn(Obj) -> i32,
    on_media_status_changed: P,
    update_native_surface: P,
    create_surface: P,
    resize_surface: P,
    show_surface: P,
    get_video_frame: P,
    set_video_surface_size: unsafe extern "C" fn(Obj, i32, i32, *mut c_void),
    set_video_viewport: P,
    set_aspect_ratio: unsafe extern "C" fn(Obj, f32, *mut c_void),
    rotate: P,
    scale: P,
    render_video: unsafe extern "C" fn(Obj, *mut c_void) -> f64,
    set_background_color: unsafe extern "C" fn(Obj, f32, f32, f32, f32, *mut c_void),
    set_render_callback: unsafe extern "C" fn(Obj, RenderCallback),
    on_video: P,
    on_audio: P,
    before_video_render: P,
    after_video_render: P,
    position: unsafe extern "C" fn(Obj) -> i64,
    seek_with_flags: unsafe extern "C" fn(Obj, i64, i32, SeekCallback) -> bool,
    seek: P,
    set_playback_rate: P,
    playback_rate: P,
    buffered: P,
    switch_bitrate: P,
    switch_bitrate_single_connection: P,
    on_event: unsafe extern "C" fn(Obj, MediaEventCallback, *mut u64),
    set_buffer_range: unsafe extern "C" fn(Obj, i64, i64, bool),
    snapshot: P,
    set_property: unsafe extern "C" fn(Obj, *const c_char, *const c_char),
    get_property: P,
    record: P,
    set_loop_range: P,
    set_loop: P,
    on_loop: P,
    set_range: P,
    set_render_api: unsafe extern "C" fn(Obj, *const GlRenderApi, *mut c_void),
    render_api: P,
    map_point: P,
    on_sync: P,
    set_video_effect: P,
    set_active_tracks: P,
    set_decoders: unsafe extern "C" fn(Obj, i32, *const *const c_char),
    set_channel_volume: P,
    set_frame_rate: P,
    set_point_map: P,
    set_color_space: P,
    on_media_status: unsafe extern "C" fn(Obj, MediaStatusCallback, *mut u64),
}

/// `mdkPrepareCallback`: none is passed.
#[repr(C)]
struct PrepareCallback {
    cb: Option<unsafe extern "C" fn(i64, *mut bool, *mut c_void) -> bool>,
    opaque: *mut c_void,
}

/// `mdkSeekCallback`: none is passed.
#[repr(C)]
struct SeekCallback {
    cb: Option<unsafe extern "C" fn(i64, *mut c_void)>,
    opaque: *mut c_void,
}

/// `MDK_SeekFlag_Default`: from the start, to a key frame, using the cache.
const SEEK_DEFAULT: i32 = (1 << 1) | (1 << 8) | (1 << 10);

/// `mdkGLRenderAPI`
#[repr(C)]
struct GlRenderApi {
    kind: i32,
    fbo: i32,
    unused: i32,
    get_proc_address: Option<unsafe extern "C" fn(*const c_char, *mut c_void) -> *mut c_void>,
    get_current_native_context: Option<unsafe extern "C" fn(*mut c_void) -> *mut c_void>,
    opaque: *mut c_void,
    debug: bool,
    egl: i8,
    opengl: i8,
    opengles: i8,
    profile: u8,
    version: f32,
    depth: i8,
    reserved: [i8; 31],
}

/// The leading fields of `mdkMediaInfo`.
#[repr(C)]
struct MediaInfo {
    start_time: i64,
    duration: i64,
    bit_rate: i64,
    size: i64,
    format: *const c_char,
    streams: i32,
    audio: *const StreamInfo,
    nb_audio: i32,
    video: *const StreamInfo,
    nb_video: i32,
}

/// `mdkAudioStreamInfo` and `mdkVideoStreamInfo` share their leading layout.
#[repr(C)]
struct StreamInfo {
    index: i32,
    start_time: i64,
    duration: i64,
    frames: i64,
    rotation: i32,
    private: *const c_void,
}

#[repr(C)]
struct VideoCodecParameters {
    codec: *const c_char,
    codec_tag: u32,
    extra_data: *const u8,
    extra_data_size: i32,
    bit_rate: i64,
    profile: i32,
    level: i32,
    frame_rate: f32,
    format: i32,
    format_name: *const c_char,
    width: i32,
    height: i32,
    b_frames: i32,
    par: f32,
    color_space: i32,
    dovi_profile: u8,
    reserved: [u8; 123],
}

#[repr(C)]
struct AudioCodecParameters {
    codec: *const c_char,
    rest: [u64; 32], // the remaining fields, which this app does not read
}

const MEDIA_VIDEO: i32 = 0;
const STATE_STOPPED: i32 = 0;
const STATE_PLAYING: i32 = 1;
const STATE_PAUSED: i32 = 2;
const STATUS_LOADING: i32 = 1 << 1;
const STATUS_LOADED: i32 = 1 << 2;
const STATUS_PREPARED: i32 = 1 << 8;
const STATUS_STALLED: i32 = 1 << 3;
const STATUS_BUFFERING: i32 = 1 << 4;
const STATUS_BUFFERED: i32 = 1 << 5;
const STATUS_END: i32 = 1 << 6;
const STATUS_INVALID: i32 = 1 << 31;

type ApiNew = unsafe extern "C" fn() -> *const PlayerApi;
type ApiDelete = unsafe extern "C" fn(*mut *const PlayerApi);
type SetLogLevel = unsafe extern "C" fn(i32);
type SetLogHandler = unsafe extern "C" fn(LogHandler);

#[repr(C)]
struct LogHandler {
    cb: Option<unsafe extern "C" fn(level: i32, msg: *const c_char, opaque: *mut c_void)>,
    opaque: *mut c_void,
}

unsafe extern "C" fn on_log(level: i32, msg: *const c_char, _opaque: *mut c_void) {
    let msg = unsafe { cstr_lossy(msg) };
    eprintln!("[mdk {level}] {}", msg.trim_end());
}
type VideoParams = unsafe extern "C" fn(*const StreamInfo, *mut VideoCodecParameters);
type AudioParams = unsafe extern "C" fn(*const StreamInfo, *mut AudioCodecParameters);

/// Data the MDK threads reach through callback `opaque` pointers.
struct CallbackCtx {
    shared: Arc<Shared>,
    /// Set when a stream is opened; the first frame after it means "playing".
    awaiting_frame: std::sync::atomic::AtomicBool,
    /// Loads asked for, and loads the control thread has handed to MDK. While
    /// they differ, MDK's errors belong to an older stream and are ignored.
    requested: std::sync::atomic::AtomicU64,
    applied: std::sync::atomic::AtomicU64,
    api: *const PlayerApi,
    video_params: VideoParams,
    audio_params: AudioParams,
}

pub(crate) const LIB_NAMES: &[&str] = if cfg!(windows) {
    &["mdk.dll"]
} else if cfg!(target_os = "macos") {
    &["libmdk.dylib", "mdk.framework/mdk"]
} else {
    &["libmdk.so.0", "libmdk.so"]
};

/// Work for the control thread. MDK's control calls (open, play, stop) can
/// wait on its reader thread, which in turn can wait for the next frame to be
/// drawn. Made on the window's thread, which is also the drawing thread, such
/// a call can freeze the app, so they run on a thread of their own.
enum Cmd {
    Run(Box<dyn FnOnce(&PlayerApi) + Send>),
    Destroy,
}

struct Raw<T>(*mut T);
// SAFETY: MDK's player API may be called from any thread; the callback
// context is only freed by the control thread after the player is deleted.
unsafe impl<T> Send for Raw<T> {}

fn spawn_control(api: *const PlayerApi, delete: ApiDelete, ctx: *mut CallbackCtx) -> Option<std::sync::mpsc::Sender<Cmd>> {
    let (tx, rx) = std::sync::mpsc::channel::<Cmd>();
    let (api, ctx) = (Raw(api as *mut PlayerApi), Raw(ctx));
    std::thread::Builder::new()
        .name("mdk-control".into())
        .spawn(move || {
            let (api, ctx) = (api, ctx);
            while let Ok(cmd) = rx.recv() {
                match cmd {
                    Cmd::Run(job) => job(unsafe { &*api.0 }),
                    Cmd::Destroy => break,
                }
            }
            unsafe {
                let a = &*api.0;
                (a.set_render_callback)(a.object, RenderCallback { cb: None, opaque: null_mut() });
                (a.set_state)(a.object, STATE_STOPPED);
                (a.wait_for)(a.object, STATE_STOPPED, 3000);
                let mut p = api.0 as *const PlayerApi;
                (delete)(&mut p);
                drop(Box::from_raw(ctx.0));
            }
        })
        .ok()
        .map(|_| tx)
}

pub struct MdkEngine {
    api: *const PlayerApi,
    ctl: Option<std::sync::mpsc::Sender<Cmd>>,
    ctx: *mut CallbackCtx,
    render_api: Box<GlRenderApi>,
    surface: (u32, u32),
    gl_ready: bool,
    stopped: bool,
    default_ua: String,
}

impl MdkEngine {
    pub fn new(shared: Arc<Shared>, opts: &EngineOptions) -> Result<Self, String> {
        let lib = super::engine_library(LIB_NAMES).map_err(|e| format!("MDK library not found ({e})"))?;
        unsafe {
            let new: ApiNew = *lib.get(b"mdkPlayerAPI_new\0").map_err(|e| e.to_string())?;
            let delete: ApiDelete = *lib.get(b"mdkPlayerAPI_delete\0").map_err(|e| e.to_string())?;
            let video_params: VideoParams = *lib.get(b"MDK_VideoStreamCodecParameters\0").map_err(|e| e.to_string())?;
            let audio_params: AudioParams = *lib.get(b"MDK_AudioStreamCodecParameters\0").map_err(|e| e.to_string())?;
            if std::env::var_os("AURORA_DEBUG").is_some() {
                if let Ok(set_handler) = lib.get::<SetLogHandler>(b"MDK_setLogHandler\0") {
                    set_handler(LogHandler { cb: Some(on_log), opaque: null_mut() });
                }
            }
            if let Ok(set_log) = lib.get::<SetLogLevel>(b"MDK_setLogLevel\0") {
                set_log(if std::env::var_os("AURORA_DEBUG").is_some() { 4 } else { 1 });
            }
            let api = new();
            if api.is_null() {
                return Err("MDK could not create a player".into());
            }
            let a = &*api;
            let obj = a.object;

            let ctx = Box::into_raw(Box::new(CallbackCtx { shared: shared.clone(), awaiting_frame: Default::default(), requested: Default::default(), applied: Default::default(), api, video_params, audio_params }));

            (a.set_render_callback)(obj, RenderCallback { cb: Some(on_render), opaque: ctx.cast() });
            (a.on_state_changed)(obj, StateChangedCallback { cb: Some(on_state), opaque: ctx.cast() });
            (a.on_media_status)(obj, MediaStatusCallback { cb: Some(on_status), opaque: ctx.cast() }, null_mut());
            (a.on_event)(obj, MediaEventCallback { cb: Some(on_event), opaque: ctx.cast() }, null_mut());

            let mut engine = Self {
                api,
                ctl: None,
                ctx,
                render_api: Box::new(GlRenderApi {
                    kind: 1, // OpenGL
                    fbo: -1, // draw into whatever framebuffer is bound
                    unused: 0,
                    get_proc_address: Some(get_proc),
                    get_current_native_context: None,
                    opaque: null_mut(),
                    debug: false,
                    egl: -1,
                    opengl: -1,
                    opengles: -1,
                    profile: 3,
                    version: 0.0,
                    depth: -1,
                    reserved: [0; 31],
                }),
                surface: (0, 0),
                gl_ready: false,
                stopped: true,
                default_ua: opts.user_agent.clone(),
            };
            engine.configure(opts);
            engine.ctl = spawn_control(api, delete, ctx);
            if engine.ctl.is_none() {
                return Err("MDK: could not start its control thread".into());
            }
            Ok(engine)
        }
    }

    fn a(&self) -> &PlayerApi {
        unsafe { &*self.api }
    }

    /// Queues a control call; never waits.
    fn control(&self, job: impl FnOnce(&PlayerApi) + Send + 'static) {
        if let Some(tx) = &self.ctl {
            let _ = tx.send(Cmd::Run(Box::new(job)));
        }
    }

    fn set_property(&self, key: &str, value: &str) {
        let (k, v) = (cstring(key), cstring(value));
        unsafe { (self.a().set_property)(self.a().object, k.as_ptr(), v.as_ptr()) }
    }

    fn configure(&mut self, opts: &EngineOptions) {
        let decoders: Vec<&str> = if !opts.hardware_decoding {
            vec!["FFmpeg"]
        } else if cfg!(windows) {
            vec!["MFT:d3d=11", "D3D11", "DXVA", "CUDA", "FFmpeg"]
        } else if cfg!(target_os = "macos") {
            vec!["VT", "FFmpeg"]
        } else {
            vec!["VAAPI", "CUDA", "FFmpeg"]
        };
        let owned: Vec<_> = decoders.iter().map(|d| cstring(d)).collect();
        let mut ptrs: Vec<*const c_char> = owned.iter().map(|c| c.as_ptr()).collect();
        ptrs.push(null());
        unsafe { (self.a().set_decoders)(self.a().object, MEDIA_VIDEO, ptrs.as_ptr()) };

        // Network streams: reconnect on drops, identify politely, keep latency low.
        self.set_property("avio.reconnect", "1");
        self.set_property("avio.reconnect_streamed", "1");
        self.set_property("avio.reconnect_on_network_error", "1");
        self.set_property("avio.reconnect_delay_max", "5");
        self.set_property("avio.user_agent", &opts.user_agent);
        self.set_property("avformat.analyzeduration", "1500000");
        self.set_property("avformat.probesize", "1000000");
        self.set_property("continue_at_end", "0");
        let min = opts.buffer_ms.max(200) as i64;
        unsafe {
            (self.a().set_buffer_range)(self.a().object, min, (min * 4).max(4000), false);
            (self.a().set_volume)(self.a().object, opts.volume);
            (self.a().set_mute)(self.a().object, opts.muted);
        }
    }
}

unsafe extern "C" fn get_proc(name: *const c_char, _opaque: *mut c_void) -> *mut c_void {
    gl_proc(name)
}

unsafe extern "C" fn on_render(_vo: *mut c_void, opaque: *mut c_void) {
    let ctx = unsafe { &*(opaque as *const CallbackCtx) };
    ctx.shared.frame_ready();
    if ctx.awaiting_frame.swap(false, std::sync::atomic::Ordering::AcqRel) {
        // Re-read the stream details: when a new channel opens while another
        // is playing, MDK doesn't always report "prepared" again.
        unsafe { read_media_info(ctx) };
        ctx.shared.update_status(|s| {
            if matches!(s.state, PlayState::Loading) {
                s.state = PlayState::Playing;
            }
        });
    }
}

unsafe extern "C" fn on_state(state: i32, opaque: *mut c_void) {
    let ctx = unsafe { &*(opaque as *const CallbackCtx) };
    ctx.shared.update_status(|s| match state {
        STATE_PAUSED => s.state = PlayState::Paused,
        STATE_PLAYING => {
            if s.state == PlayState::Paused {
                s.state = PlayState::Playing
            }
        }
        _ => {
            if !matches!(s.state, PlayState::Error(_) | PlayState::Ended) {
                s.state = PlayState::Idle
            }
        }
    });
}

unsafe extern "C" fn on_status(_old: i32, new: i32, opaque: *mut c_void) -> bool {
    let ctx = unsafe { &*(opaque as *const CallbackCtx) };
    log::debug!("MDK status {_old:#x} -> {new:#x}");
    if new & STATUS_INVALID != 0 {
        use std::sync::atomic::Ordering::Acquire;
        if ctx.applied.load(Acquire) != ctx.requested.load(Acquire) {
            log::debug!("MDK: ignoring an error from a stream that was already replaced");
            return true;
        }
        ctx.shared.update_status(|s| s.state = PlayState::Error("This stream could not be opened.".into()));
        return true;
    }
    if new & STATUS_END != 0 {
        ctx.shared.update_status(|s| s.state = PlayState::Ended);
        return true;
    }
    if new & STATUS_PREPARED != 0 && _old & STATUS_PREPARED == 0 {
        unsafe { read_media_info(ctx) };
    }
    ctx.shared.update_status(|s| {
        if matches!(s.state, PlayState::Paused | PlayState::Error(_)) {
            return;
        }
        if new & (STATUS_BUFFERING | STATUS_STALLED) != 0 {
            if !matches!(s.state, PlayState::Buffering(_)) {
                s.state = PlayState::Buffering(0);
            }
        } else if new & (STATUS_BUFFERED | STATUS_PREPARED) != 0 {
            s.state = PlayState::Playing;
        } else if new & (STATUS_LOADING | STATUS_LOADED) != 0 {
            s.state = PlayState::Loading;
        }
    });
    true
}

unsafe fn read_media_info(ctx: &CallbackCtx) {
    unsafe {
        let a = &*ctx.api;
        let info = (a.media_info)(a.object);
        if info.is_null() {
            return;
        }
        let info = &*info;
        let mut width = 0;
        let mut height = 0;
        let mut vcodec = String::new();
        let mut fps = 0.0;
        let mut acodec = String::new();
        if info.nb_video > 0 && !info.video.is_null() {
            let mut p: VideoCodecParameters = std::mem::zeroed();
            (ctx.video_params)(info.video, &mut p);
            width = p.width;
            height = p.height;
            fps = p.frame_rate;
            vcodec = cstr_lossy(p.codec);
        }
        if info.nb_audio > 0 && !info.audio.is_null() {
            let mut p: AudioCodecParameters = std::mem::zeroed();
            (ctx.audio_params)(info.audio, &mut p);
            acodec = cstr_lossy(p.codec);
        }
        ctx.shared.update_status(|s| {
            s.width = width;
            s.height = height;
            s.fps = fps;
            s.video_codec = vcodec;
            s.audio_codec = acodec;
        });
    }
}

unsafe extern "C" fn on_event(ev: *const MediaEvent, opaque: *mut c_void) -> bool {
    let ctx = unsafe { &*(opaque as *const CallbackCtx) };
    let Some(ev) = (unsafe { ev.as_ref() }) else { return false };
    let category = unsafe { cstr_lossy(ev.category) };
    let detail = unsafe { cstr_lossy(ev.detail) };
    match category.as_str() {
        "reader.buffering" => {
            let pct = ev.error.clamp(0, 100) as u8;
            ctx.shared.update_status(|s| {
                if pct < 100 && !matches!(s.state, PlayState::Paused | PlayState::Error(_)) {
                    s.state = PlayState::Buffering(pct);
                } else if pct >= 100 && matches!(s.state, PlayState::Buffering(_)) {
                    s.state = PlayState::Playing;
                }
            });
        }
        c if c.starts_with("decoder.video") => {
            if ev.error >= 0 && !detail.is_empty() {
                ctx.shared.update_status(|s| s.hwdec = detail.clone());
            }
        }
        c if c.starts_with("reader") || c.starts_with("decoder") => {
            if ev.error < 0 && !detail.is_empty() && category != "decoder.audio" {
                log::warn!("MDK {category}: {detail} ({})", ev.error);
            }
        }
        _ => {}
    }
    false
}

unsafe fn cstr_lossy(p: *const c_char) -> String {
    if p.is_null() {
        String::new()
    } else {
        unsafe { CStr::from_ptr(p).to_string_lossy().into_owned() }
    }
}

impl VideoEngine for MdkEngine {
    fn kind(&self) -> EngineKind {
        EngineKind::Mdk
    }

    unsafe fn init_gl(&mut self) -> Result<(), String> {
        unsafe {
            (self.a().set_render_api)(self.a().object, &*self.render_api, null_mut());
            (self.a().set_background_color)(self.a().object, 0.0, 0.0, 0.0, 1.0, null_mut());
            (self.a().set_aspect_ratio)(self.a().object, f32::EPSILON, null_mut());
        }
        self.gl_ready = true;
        Ok(())
    }

    unsafe fn render(&mut self, target: &VideoTarget) {
        if !self.gl_ready {
            return;
        }
        unsafe {
            if self.surface != (target.width, target.height) {
                self.surface = (target.width, target.height);
                (self.a().set_video_surface_size)(self.a().object, target.width as i32, target.height as i32, null_mut());
            }
            (self.a().render_video)(self.a().object, null_mut());
        }
    }

    unsafe fn release_gl(&mut self) {
        if self.gl_ready {
            // Frees MDK's GL objects while the context is still current.
            unsafe { (self.a().set_video_surface_size)(self.a().object, -1, -1, null_mut()) };
            self.gl_ready = false;
            self.surface = (0, 0);
        }
    }

    fn load(&mut self, url: &str, headers: &StreamHeaders, start_secs: f64) {
        let c = cstring(url);
        // FFmpeg's HTTP options; its HLS and DASH readers pass them on to
        // every playlist and segment request.
        let ua = if headers.user_agent.is_empty() { self.default_ua.clone() } else { headers.user_agent.clone() };
        let ua = cstring(&ua);
        let referer = cstring(&headers.referrer);
        let extra: String = headers.extra.iter().map(|(n, v)| format!("{n}: {v}\r\n")).collect();
        let extra = cstring(&extra);
        let shared = unsafe { &(*self.ctx).shared };
        // Keep the decoder name: MDK only announces it when it opens a new one.
        shared.update_status(|s| *s = super::EngineStatus { state: PlayState::Loading, hwdec: std::mem::take(&mut s.hwdec), ..Default::default() });
        use std::sync::atomic::Ordering::Release;
        let id = unsafe { (*self.ctx).requested.fetch_add(1, Release) } + 1;
        let ctx = Raw(self.ctx);
        let was_stopped = self.stopped;
        self.control(move |a| unsafe {
            let ctx = ctx;
            let obj = a.object;
            for (k, v) in [(c"avio.user_agent", &ua), (c"avio.referer", &referer), (c"avio.headers", &extra)] {
                (a.set_property)(obj, k.as_ptr(), v.as_ptr());
            }
            if was_stopped && (a.state)(obj) != STATE_STOPPED {
                (a.wait_for)(obj, STATE_STOPPED, 1000);
            }
            (a.set_media)(obj, c.as_ptr());
            // Frames from here on belong to the new stream.
            (*ctx.0).awaiting_frame.store(true, Release);
            (*ctx.0).applied.store(id, Release);
            if start_secs > 0.0 {
                let none = PrepareCallback { cb: None, opaque: std::ptr::null_mut() };
                (a.prepare)(obj, (start_secs * 1000.0) as i64, none, SEEK_DEFAULT);
            }
            (a.set_state)(obj, STATE_PLAYING);
        });
        self.stopped = false;
    }

    fn stop(&mut self) {
        self.control(|a| unsafe { (a.set_state)(a.object, STATE_STOPPED) });
        self.stopped = true;
        let shared = unsafe { &(*self.ctx).shared };
        shared.update_status(|s| *s = super::EngineStatus::default());
        shared.frame_ready();
    }

    fn set_paused(&mut self, paused: bool) {
        if self.stopped {
            return;
        }
        self.control(move |a| unsafe { (a.set_state)(a.object, if paused { STATE_PAUSED } else { STATE_PLAYING }) });
        if !paused {
            let shared = unsafe { &(*self.ctx).shared };
            shared.update_status(|s| {
                if s.state == PlayState::Paused {
                    s.state = PlayState::Playing
                }
            });
        }
    }

    fn seek(&mut self, secs: f64) {
        if self.stopped {
            return;
        }
        let ms = (secs.max(0.0) * 1000.0) as i64;
        self.control(move |a| unsafe {
            let none = SeekCallback { cb: None, opaque: std::ptr::null_mut() };
            (a.seek_with_flags)(a.object, ms, SEEK_DEFAULT, none);
        });
    }

    fn frames(&self) -> Option<Frames> {
        // MDK doesn't say how many it had to skip.
        unsafe { &(*self.ctx).shared }.frames().map(|shown| Frames { shown, lost: 0 })
    }

    fn progress(&mut self) -> Option<(f64, f64)> {
        if self.stopped {
            return None;
        }
        let a = self.a();
        unsafe {
            let info = (a.media_info)(a.object);
            let duration = info.as_ref().map(|i| i.duration).unwrap_or(0);
            if duration <= 0 {
                return None;
            }
            let pos = (a.position)(a.object).max(0);
            Some((pos as f64 / 1000.0, duration as f64 / 1000.0))
        }
    }

    fn set_volume(&mut self, volume: f32) {
        let v = volume.clamp(0.0, 1.0);
        self.control(move |a| unsafe { (a.set_volume)(a.object, v) });
    }

    fn set_muted(&mut self, muted: bool) {
        self.control(move |a| unsafe { (a.set_mute)(a.object, muted) });
    }
}

impl Drop for MdkEngine {
    fn drop(&mut self) {
        // The control thread finishes queued calls, then stops and deletes
        // the player and frees the callback context. Nothing here waits.
        if let Some(tx) = self.ctl.take() {
            let _ = tx.send(Cmd::Destroy);
        }
    }
}

// The raw pointers are only used from the interface thread.
#[allow(dead_code)]
fn _assert_layout() {
    const _: () = assert!(std::mem::size_of::<RenderCallback>() == 2 * std::mem::size_of::<usize>());
}
