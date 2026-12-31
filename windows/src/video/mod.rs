//! Video engines.
//!
//! All three engines (MDK, libmpv and libVLC) are loaded at runtime from
//! shared libraries that ship with the executable, and draw into the same
//! OpenGL context Slint uses for the interface. Nothing runs in a separate
//! window or process, and only one engine is alive at a time.

pub mod gl;
mod mdk;
mod mpv;
mod vlc;

use crate::health::Frames;
use std::cell::Cell;
use std::ffi::{c_char, c_void, CStr};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};

pub use gl::VideoTarget;

#[derive(Clone, Copy, Debug, PartialEq, Eq, serde::Serialize, serde::Deserialize, Default)]
pub enum EngineKind {
    #[default]
    Mdk,
    Mpv,
    Vlc,
}

impl EngineKind {
    /// In the order the interface lists them.
    pub const ALL: [EngineKind; 3] = [EngineKind::Mdk, EngineKind::Mpv, EngineKind::Vlc];

    pub fn label(self) -> &'static str {
        match self {
            EngineKind::Mdk => "MDK",
            EngineKind::Mpv => "mpv",
            EngineKind::Vlc => "VLC",
        }
    }

    /// The engine to try when this one can't open a stream.
    pub fn other(self) -> Self {
        match self {
            EngineKind::Mdk => EngineKind::Mpv,
            EngineKind::Mpv => EngineKind::Vlc,
            EngineKind::Vlc => EngineKind::Mdk,
        }
    }

    pub fn index(self) -> i32 {
        Self::ALL.iter().position(|&k| k == self).unwrap_or(0) as i32
    }

    pub fn from_index(i: i32) -> Self {
        Self::ALL.get(i.max(0) as usize).copied().unwrap_or_default()
    }
}

#[derive(Clone, Debug, PartialEq, Default)]
pub enum PlayState {
    #[default]
    Idle,
    Loading,
    Buffering(u8),
    Playing,
    Paused,
    Ended,
    Error(String),
}

/// What the interface shows about the current stream.
#[derive(Clone, Debug, Default)]
pub struct EngineStatus {
    pub state: PlayState,
    pub width: i32,
    pub height: i32,
    pub video_codec: String,
    pub audio_codec: String,
    pub fps: f32,
    pub hwdec: String,
}

/// Engine settings that come from the user's preferences.
#[derive(Clone, Debug)]
pub struct EngineOptions {
    pub hardware_decoding: bool,
    pub buffer_ms: u32,
    pub user_agent: String,
    pub volume: f32,
    pub muted: bool,
}

/// Cross-thread link from an engine back to the interface thread.
///
/// Engines call [`Shared::frame_ready`] from their own threads when a new
/// frame is waiting, and [`Shared::status_changed`] when their state changes.
/// Each wakes the interface at most once until it has caught up, so a 60 fps
/// stream costs at most 60 redraws a second, and nothing when paused.
pub struct Shared {
    frame_dirty: AtomicBool,
    /// Frames the engine has announced.
    frames: AtomicU64,
    redraw_posted: AtomicBool,
    status_posted: AtomicBool,
    events_posted: AtomicBool,
    pub status: Mutex<EngineStatus>,
    wake: Box<dyn Fn(Wake) + Send + Sync>,
}

#[derive(Clone, Copy, Debug)]
pub enum Wake {
    Redraw,
    Status,
    /// The engine has queued events that must be drained on the interface thread.
    Events,
}

impl Shared {
    pub fn new(wake: impl Fn(Wake) + Send + Sync + 'static) -> Arc<Self> {
        Arc::new(Self {
            frame_dirty: AtomicBool::new(false),
            frames: AtomicU64::new(0),
            redraw_posted: AtomicBool::new(false),
            status_posted: AtomicBool::new(false),
            events_posted: AtomicBool::new(false),
            status: Mutex::new(EngineStatus::default()),
            wake: Box::new(wake),
        })
    }

    pub fn frame_ready(&self) {
        self.frames.fetch_add(1, Ordering::Relaxed);
        self.frame_dirty.store(true, Ordering::Release);
        if !self.redraw_posted.swap(true, Ordering::AcqRel) {
            (self.wake)(Wake::Redraw);
        }
    }

    /// Called by the interface right before it draws.
    pub fn take_frame(&self) -> bool {
        self.redraw_posted.store(false, Ordering::Release);
        self.frame_dirty.swap(false, Ordering::AcqRel)
    }

    /// How many frames were announced; None while the stream has no picture.
    pub fn frames(&self) -> Option<u64> {
        let picture = self.status.lock().is_ok_and(|s| s.width > 0);
        picture.then(|| self.frames.load(Ordering::Relaxed))
    }

    pub fn update_status(&self, f: impl FnOnce(&mut EngineStatus)) {
        if let Ok(mut s) = self.status.lock() {
            f(&mut s);
        }
        if !self.status_posted.swap(true, Ordering::AcqRel) {
            (self.wake)(Wake::Status);
        }
    }

    pub fn take_status(&self) -> EngineStatus {
        self.status_posted.store(false, Ordering::Release);
        self.status.lock().map(|s| s.clone()).unwrap_or_default()
    }

    pub fn events_pending(&self) {
        if !self.events_posted.swap(true, Ordering::AcqRel) {
            (self.wake)(Wake::Events);
        }
    }

    pub fn take_events(&self) {
        self.events_posted.store(false, Ordering::Release);
    }
}

pub trait VideoEngine {
    fn kind(&self) -> EngineKind;
    /// Creates the engine's GL resources. Runs with Slint's GL context current.
    ///
    /// # Safety
    /// A GL context must be current on this thread, and the GL loader set.
    unsafe fn init_gl(&mut self) -> Result<(), String>;
    /// Draws the latest frame into `target`. Runs with Slint's GL context current.
    ///
    /// # Safety
    /// See [`VideoEngine::init_gl`].
    unsafe fn render(&mut self, target: &VideoTarget);
    /// Frees GL resources. Runs with Slint's GL context current.
    ///
    /// # Safety
    /// See [`VideoEngine::init_gl`].
    unsafe fn release_gl(&mut self);
    /// Opens `url`, sending the playlist's HTTP headers for this stream, and
    /// starts `start_secs` in (0 for live TV or from the beginning).
    fn load(&mut self, url: &str, headers: &StreamHeaders, start_secs: f64);
    fn stop(&mut self);
    fn set_paused(&mut self, paused: bool);
    fn set_volume(&mut self, volume: f32);
    fn set_muted(&mut self, muted: bool);
    /// Jumps to `secs` from the start (movies and episodes).
    fn seek(&mut self, secs: f64);
    /// Position and length in seconds, once the length is known. Live
    /// streams have none.
    fn progress(&mut self) -> Option<(f64, f64)>;
    /// Frames shown and lost so far; None while the stream has no picture.
    fn frames(&self) -> Option<Frames>;
    /// Drains queued engine events on the interface thread.
    fn pump(&mut self) {}
}

pub fn create_engine(
    kind: EngineKind,
    shared: Arc<Shared>,
    opts: &EngineOptions,
) -> Result<Box<dyn VideoEngine>, String> {
    match kind {
        EngineKind::Mdk => mdk::MdkEngine::new(shared, opts).map(|e| Box::new(e) as Box<dyn VideoEngine>),
        EngineKind::Mpv => mpv::MpvEngine::new(shared, opts).map(|e| Box::new(e) as Box<dyn VideoEngine>),
        EngineKind::Vlc => vlc::VlcEngine::new(shared, opts).map(|e| Box::new(e) as Box<dyn VideoEngine>),
    }
}

// ---------------------------------------------------------------------------
/// HTTP request details a playlist can set per channel (`#EXTVLCOPT`,
/// `#EXTHTTP`, `url|User-Agent=...`). Many official streams check them.
#[derive(Clone, Debug, Default, PartialEq, Eq, serde::Serialize, serde::Deserialize)]
pub struct StreamHeaders {
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub user_agent: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub referrer: String,
    /// Any other headers, such as Origin or Cookie, as (name, value).
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub extra: Vec<(String, String)>,
}

impl StreamHeaders {
    pub fn is_empty(&self) -> bool {
        self.user_agent.is_empty() && self.referrer.is_empty() && self.extra.is_empty()
    }

    /// Sets a header by name, routing User-Agent and Referer to their fields.
    pub fn set(&mut self, name: &str, value: &str) {
        let (name, value) = (name.trim(), value.trim().trim_matches('"'));
        if name.is_empty() || value.is_empty() {
            return;
        }
        match name.to_ascii_lowercase().as_str() {
            "user-agent" | "useragent" | "http-user-agent" => self.user_agent = value.to_string(),
            "referer" | "referrer" | "http-referer" | "http-referrer" => self.referrer = value.to_string(),
            _ => {
                let name = canonical_header(name);
                self.extra.retain(|(n, _)| !n.eq_ignore_ascii_case(&name));
                self.extra.push((name, value.to_string()));
            }
        }
    }

    /// Fills in whatever this channel leaves unset from playlist-wide values.
    pub fn inherit(&mut self, base: &StreamHeaders) {
        if self.user_agent.is_empty() {
            self.user_agent = base.user_agent.clone();
        }
        if self.referrer.is_empty() {
            self.referrer = base.referrer.clone();
        }
        for (n, v) in &base.extra {
            if !self.extra.iter().any(|(m, _)| m.eq_ignore_ascii_case(n)) {
                self.extra.push((n.clone(), v.clone()));
            }
        }
    }
}

fn canonical_header(name: &str) -> String {
    let name = name.strip_prefix("http-").unwrap_or(name);
    name.split('-')
        .map(|w| {
            let mut c = w.chars();
            match c.next() {
                Some(f) => f.to_ascii_uppercase().to_string() + &c.as_str().to_ascii_lowercase(),
                None => String::new(),
            }
        })
        .collect::<Vec<_>>()
        .join("-")
}

// OpenGL function loader handed to the engines.
// ---------------------------------------------------------------------------

type SlintLoader = dyn Fn(&CStr) -> *const c_void;

thread_local! {
    static LOADER: Cell<Option<*const SlintLoader>> = const { Cell::new(None) };
}

/// Makes Slint's GL loader available to the engines for the duration of `f`.
pub fn with_loader<'a, R>(loader: &'a (dyn Fn(&CStr) -> *const c_void + 'a), f: impl FnOnce() -> R) -> R {
    // SAFETY: the pointer is only dereferenced while `loader` is borrowed,
    // because it is cleared again before this function returns.
    let ptr: *const SlintLoader = unsafe {
        std::mem::transmute::<&'a (dyn Fn(&CStr) -> *const c_void + 'a), &'static SlintLoader>(loader)
    };
    LOADER.with(|l| l.set(Some(ptr)));
    let r = f();
    LOADER.with(|l| l.set(None));
    r
}

pub(crate) fn gl_proc(name: *const c_char) -> *mut c_void {
    if name.is_null() {
        return std::ptr::null_mut();
    }
    let name = unsafe { CStr::from_ptr(name) };
    let from_slint = LOADER.with(|l| l.get()).map(|f| unsafe { (*f)(name) as *mut c_void });
    match from_slint {
        Some(p) if !p.is_null() => p,
        _ => platform_gl_proc(name),
    }
}

#[cfg(windows)]
fn platform_gl_proc(name: &CStr) -> *mut c_void {
    use std::sync::OnceLock;
    static GL: OnceLock<Option<libloading::Library>> = OnceLock::new();
    let lib = GL.get_or_init(|| unsafe { libloading::Library::new("opengl32.dll").ok() });
    let Some(lib) = lib else { return std::ptr::null_mut() };
    unsafe {
        type WglGet = unsafe extern "system" fn(*const c_char) -> *mut c_void;
        if let Ok(wgl) = lib.get::<WglGet>(b"wglGetProcAddress\0") {
            let p = wgl(name.as_ptr());
            // wglGetProcAddress signals failure with 0, 1, 2, 3 or -1.
            if !matches!(p as isize, -1..=3) {
                return p;
            }
        }
        lib.get::<*mut c_void>(name.to_bytes_with_nul()).map(|s| *s).unwrap_or(std::ptr::null_mut())
    }
}

#[cfg(not(windows))]
fn platform_gl_proc(name: &CStr) -> *mut c_void {
    use std::sync::OnceLock;
    static EGL: OnceLock<Option<libloading::Library>> = OnceLock::new();
    let lib = EGL.get_or_init(|| unsafe {
        libloading::Library::new("libEGL.so.1").or_else(|_| libloading::Library::new("libGL.so.1")).ok()
    });
    let Some(lib) = lib else { return std::ptr::null_mut() };
    unsafe {
        type GetProc = unsafe extern "C" fn(*const c_char) -> *mut c_void;
        for sym in [&b"eglGetProcAddress\0"[..], &b"glXGetProcAddressARB\0"[..]] {
            if let Ok(f) = lib.get::<GetProc>(sym) {
                let p = f(name.as_ptr());
                if !p.is_null() {
                    return p;
                }
            }
        }
    }
    std::ptr::null_mut()
}

// ---------------------------------------------------------------------------
// Shared library lookup.
// ---------------------------------------------------------------------------

/// Loads the first library that opens, looking next to the executable first,
/// then in its `engines` folder, then wherever the OS looks by default.
pub(crate) fn load_library(names: &[&str]) -> Result<libloading::Library, String> {
    let mut dirs: Vec<PathBuf> = Vec::new();
    if let Some(dir) = std::env::current_exe().ok().and_then(|p| p.parent().map(|d| d.to_path_buf())) {
        dirs.push(dir.join("engines"));
        dirs.push(dir);
    }
    let mut last_err = String::new();
    for name in names {
        for dir in &dirs {
            let path = dir.join(name);
            if path.exists() {
                match unsafe { open_lib(&path) } {
                    Ok(lib) => return Ok(lib),
                    Err(e) => last_err = format!("{}: {e}", path.display()),
                }
            }
        }
    }
    // A copy that ships with the app but fails to open (a missing dependency,
    // say) is the useful error to report, so keep it over the system lookups.
    let bundled_err = !last_err.is_empty();
    for name in names {
        match unsafe { libloading::Library::new(name) } {
            Ok(lib) => return Ok(lib),
            Err(e) if !bundled_err => last_err = format!("{name}: {e}"),
            Err(_) => {}
        }
    }
    Err(last_err)
}

#[cfg(windows)]
unsafe fn open_lib(path: &std::path::Path) -> Result<libloading::Library, libloading::Error> {
    use libloading::os::windows::{Library, LOAD_WITH_ALTERED_SEARCH_PATH};
    unsafe { Library::load_with_flags(path, LOAD_WITH_ALTERED_SEARCH_PATH).map(Into::into) }
}

#[cfg(not(windows))]
unsafe fn open_lib(path: &std::path::Path) -> Result<libloading::Library, libloading::Error> {
    unsafe { libloading::Library::new(path) }
}

/// Makes a C string, dropping any interior NUL bytes instead of failing.
pub(crate) fn cstring(s: &str) -> std::ffi::CString {
    std::ffi::CString::new(s.replace('\0', "")).unwrap_or_default()
}

/// Opens an engine library once and keeps it for the life of the process.
/// Engines are not safe to unload and load again (their static state does
/// not survive it), and keeping them makes switching engines instant.
pub(crate) fn engine_library(names: &'static [&'static str]) -> Result<&'static libloading::Library, String> {
    use std::collections::HashMap;
    use std::sync::OnceLock;
    static LIBS: OnceLock<Mutex<HashMap<&'static str, &'static libloading::Library>>> = OnceLock::new();
    let map = LIBS.get_or_init(|| Mutex::new(HashMap::new()));
    let mut map = map.lock().map_err(|e| e.to_string())?;
    if let Some(lib) = map.get(names[0]) {
        return Ok(lib);
    }
    let lib: &'static libloading::Library = Box::leak(Box::new(load_library(names)?));
    map.insert(names[0], lib);
    Ok(lib)
}

/// True if the engine's library is present and opens.
/// Shuts an engine down on a background thread. Stopping a player can wait
/// on a network read or a decoder thread for seconds, which must never hold
/// up the window. Call [`VideoEngine::release_gl`] first, on the GL thread.
pub fn dispose(engine: Box<dyn VideoEngine>) {
    struct Doomed(Box<dyn VideoEngine>);
    // SAFETY: after release_gl the engine owns no GL objects, and both
    // libraries allow their player handles to be destroyed from any thread.
    unsafe impl Send for Doomed {}
    let doomed = Doomed(engine);
    let spawned = std::thread::Builder::new().name("engine-shutdown".into()).spawn(move || {
        let doomed = doomed;
        let kind = doomed.0.kind();
        drop(doomed);
        log::info!("{} engine shut down", kind.label());
    });
    if let Err(e) = spawned {
        log::warn!("could not shut the engine down in the background: {e}");
    }
}

/// Whether an engine's library can be found, without loading it (loading
/// maps the library and all its dependencies into memory).
pub fn engine_installed(kind: EngineKind) -> bool {
    let names = match kind {
        EngineKind::Mdk => mdk::LIB_NAMES,
        EngineKind::Mpv => mpv::LIB_NAMES,
        EngineKind::Vlc => vlc::LIB_NAMES,
    };
    let mut dirs: Vec<PathBuf> = Vec::new();
    if let Some(dir) = std::env::current_exe().ok().and_then(|p| p.parent().map(|d| d.to_path_buf())) {
        dirs.push(dir.join("engines"));
        dirs.push(dir);
    }
    if cfg!(windows) {
        if let Some(path) = std::env::var_os("PATH") {
            dirs.extend(std::env::split_paths(&path));
        }
    }
    if names.iter().any(|n| dirs.iter().any(|d| d.join(n).is_file())) {
        return true;
    }
    // Elsewhere the system loader also searches its own directories, which
    // are not easy to list: fall back to loading it.
    !cfg!(windows) && engine_library(names).is_ok()
}
