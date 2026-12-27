//! One shared HTTP client for playlists, guides and logos.

use std::sync::OnceLock;
use std::time::Duration;

pub const USER_AGENT: &str = concat!("AuroraIPTV/", env!("CARGO_PKG_VERSION"));

fn agent(timeout_secs: u64) -> ureq::Agent {
    ureq::Agent::config_builder()
        .timeout_global(Some(Duration::from_secs(timeout_secs)))
        .timeout_connect(Some(Duration::from_secs(10)))
        .user_agent(USER_AGENT)
        .http_status_as_error(true)
        .build()
        .into()
}

fn long() -> &'static ureq::Agent {
    static A: OnceLock<ureq::Agent> = OnceLock::new();
    A.get_or_init(|| agent(120))
}

fn short() -> &'static ureq::Agent {
    static A: OnceLock<ureq::Agent> = OnceLock::new();
    A.get_or_init(|| agent(12))
}

fn describe(e: ureq::Error, url: &str) -> String {
    let host = crate::playlist::host_of(url);
    match e {
        ureq::Error::StatusCode(401) | ureq::Error::StatusCode(403) => {
            format!("{host} refused access (HTTP {}). Check the username and password.", match e { ureq::Error::StatusCode(c) => c, _ => 0 })
        }
        ureq::Error::StatusCode(404) => format!("{host} has nothing at that address (HTTP 404). Check the link."),
        ureq::Error::StatusCode(code) => format!("{host} answered with an error (HTTP {code})."),
        ureq::Error::HostNotFound => format!("Couldn't find the server {host}. Check the address."),
        ureq::Error::Timeout(_) => format!("{host} took too long to answer. Try again in a moment."),
        ureq::Error::Io(e) => format!("Couldn't reach {host}: {e}."),
        other => format!("Couldn't load from {host}: {other}."),
    }
}

/// Reads a playlist from an http(s) link or a local file path.
pub fn read_text(location: &str) -> Result<String, String> {
    let loc = location.trim();
    if loc.starts_with("http://") || loc.starts_with("https://") {
        let mut resp = long().get(loc).call().map_err(|e| describe(e, loc))?;
        let bytes = resp
            .body_mut()
            .with_config()
            .limit(1024 * 1024 * 1024)
            .read_to_vec()
            .map_err(|e| describe(e, loc))?;
        Ok(String::from_utf8_lossy(&bytes).into_owned())
    } else {
        let path = loc.strip_prefix("file://").unwrap_or(loc);
        let bytes = std::fs::read(path).map_err(|e| format!("Couldn't open {path}: {e}."))?;
        Ok(String::from_utf8_lossy(&bytes).into_owned())
    }
}

/// Downloads a large JSON answer and reads it straight into `T`, so only the
/// fields `T` keeps are ever held in memory.
pub fn get_typed<T: serde::de::DeserializeOwned>(url: &str) -> Result<T, String> {
    let mut resp = long().get(url).call().map_err(|e| describe(e, url))?;
    let bytes = resp
        .body_mut()
        .with_config()
        .limit(512 * 1024 * 1024)
        .read_to_vec()
        .map_err(|e| describe(e, url))?;
    serde_json::from_slice(&bytes).map_err(|_| format!("{} didn't send a valid answer.", crate::playlist::host_of(url)))
}

pub fn get_json(url: &str) -> Result<serde_json::Value, String> {
    let mut resp = long().get(url).call().map_err(|e| describe(e, url))?;
    let bytes = resp
        .body_mut()
        .with_config()
        .limit(512 * 1024 * 1024)
        .read_to_vec()
        .map_err(|e| describe(e, url))?;
    serde_json::from_slice(&bytes).map_err(|_| format!("{} didn't send a valid answer. Check the server address.", crate::playlist::host_of(url)))
}

pub fn get_json_quick(url: &str) -> Result<serde_json::Value, String> {
    let mut resp = short().get(url).call().map_err(|e| describe(e, url))?;
    let bytes = resp.body_mut().with_config().limit(8 * 1024 * 1024).read_to_vec().map_err(|e| describe(e, url))?;
    serde_json::from_slice(&bytes).map_err(|e| e.to_string())
}

pub fn get_bytes_small(url: &str) -> Result<Vec<u8>, String> {
    let mut resp = short().get(url).call().map_err(|e| e.to_string())?;
    resp.body_mut().with_config().limit(3 * 1024 * 1024).read_to_vec().map_err(|e| e.to_string())
}

/// Reads only the first `max` bytes of a response: enough to tell a live
/// playlist server from a dead one without downloading the whole list.
pub fn read_head(url: &str, max: u64) -> Result<String, String> {
    use std::io::Read;
    let mut resp = short().get(url).call().map_err(|e| describe(e, url))?;
    let mut buf = Vec::new();
    resp.body_mut().as_reader().take(max).read_to_end(&mut buf).map_err(|e| format!("{e}"))?;
    Ok(String::from_utf8_lossy(&buf).into_owned())
}
