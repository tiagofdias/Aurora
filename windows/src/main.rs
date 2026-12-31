// No console window on Windows release builds.
#![cfg_attr(all(windows, not(debug_assertions)), windows_subsystem = "windows")]

mod app;
mod config;
mod countries;
mod dedupe;
mod failover;
mod games;
mod health;
mod library;
mod lineup;
mod logos;
mod net;
mod playlist;
mod video;
mod vod;

slint::include_modules!();

fn main() -> Result<(), slint::PlatformError> {
    init_logging();
    // femtovg draws through OpenGL, which is also the API both video engines
    // render with, so the picture never leaves the GPU.
    slint::BackendSelector::new()
        .backend_name("winit".into())
        .renderer_name("femtovg".into())
        .require_opengl()
        .select()?;
    app::run()
}

static LOG_FILE: std::sync::OnceLock<std::sync::Mutex<std::fs::File>> = std::sync::OnceLock::new();

fn write_log(line: &str) {
    eprintln!("{line}");
    if let Some(f) = LOG_FILE.get() {
        if let Ok(mut f) = f.lock() {
            use std::io::Write;
            let _ = writeln!(f, "{} {line}", chrono::Local::now().format("%H:%M:%S%.3f"));
            let _ = f.flush();
        }
    }
}

fn init_logging() {
    // A fresh log each start, so it only ever holds the last session.
    if let Some(path) = config::log_path() {
        if let Some(dir) = path.parent() {
            let _ = std::fs::create_dir_all(dir);
        }
        if let Ok(f) = std::fs::File::create(&path) {
            let _ = LOG_FILE.set(std::sync::Mutex::new(f));
        }
    }

    struct Logger;
    impl log::Log for Logger {
        fn enabled(&self, m: &log::Metadata) -> bool {
            // Debug detail only from the app itself, not its libraries.
            m.level() <= log::max_level() && (m.level() <= log::Level::Info || m.target().starts_with("aurora"))
        }
        fn log(&self, r: &log::Record) {
            if self.enabled(r.metadata()) {
                write_log(&format!("[{}] {}", r.level(), r.args()));
            }
        }
        fn flush(&self) {}
    }
    static LOGGER: Logger = Logger;
    let _ = log::set_logger(&LOGGER);
    let level = if std::env::var_os("AURORA_DEBUG").is_some() { log::LevelFilter::Debug } else { log::LevelFilter::Info };
    log::set_max_level(level);
    log::info!("Aurora {} starting", env!("CARGO_PKG_VERSION"));

    std::panic::set_hook(Box::new(|info| {
        let thread = std::thread::current().name().unwrap_or("unnamed").to_string();
        write_log(&format!("[CRASH] panic in thread '{thread}': {info}"));
    }));
    #[cfg(windows)]
    crash::install();
}

/// Records which library a native crash happened in (MDK, mpv, a driver...).
#[cfg(windows)]
mod crash {
    use std::ffi::c_void;

    #[repr(C)]
    struct ExceptionRecord {
        code: u32,
        flags: u32,
        next: *mut ExceptionRecord,
        address: *mut c_void,
    }
    #[repr(C)]
    struct ExceptionPointers {
        record: *mut ExceptionRecord,
        context: *mut c_void,
    }

    #[link(name = "kernel32")]
    unsafe extern "system" {
        fn SetUnhandledExceptionFilter(f: Option<unsafe extern "system" fn(*mut ExceptionPointers) -> i32>) -> *mut c_void;
        fn GetModuleHandleExW(flags: u32, addr: *const c_void, module: *mut *mut c_void) -> i32;
        fn GetModuleFileNameW(module: *mut c_void, name: *mut u16, size: u32) -> u32;
    }

    unsafe extern "system" fn on_crash(info: *mut ExceptionPointers) -> i32 {
        unsafe {
            if let Some(rec) = info.as_ref().and_then(|i| i.record.as_ref()) {
                let mut module = std::ptr::null_mut();
                let mut name = [0u16; 512];
                let mut file = String::from("unknown module");
                // FROM_ADDRESS | UNCHANGED_REFCOUNT
                if GetModuleHandleExW(0x4 | 0x2, rec.address, &mut module) != 0 {
                    let n = GetModuleFileNameW(module, name.as_mut_ptr(), name.len() as u32) as usize;
                    file = String::from_utf16_lossy(&name[..n.min(name.len())]);
                }
                super::write_log(&format!(
                    "[CRASH] exception 0x{:08X} at {:p} in {file}",
                    rec.code, rec.address
                ));
            }
        }
        0 // EXCEPTION_CONTINUE_SEARCH: let Windows end the process as usual
    }

    pub fn install() {
        unsafe {
            SetUnhandledExceptionFilter(Some(on_crash));
        }
    }
}
