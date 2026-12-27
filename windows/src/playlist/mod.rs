//! Playlist sources: M3U (link or file) and Xtream Codes accounts.

pub mod m3u;
pub mod xtream;

use serde::{Deserialize, Serialize};

pub use crate::video::StreamHeaders;

#[derive(Clone, Debug, Serialize, Deserialize, Default)]
pub struct Channel {
    pub name: String,
    pub url: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub logo: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub group: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub tvg_id: String,
    #[serde(default)]
    pub number: u32,
    /// Xtream stream id, used to look up the programme guide.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub stream_id: Option<u64>,
    /// HTTP headers the playlist asks for when opening this stream.
    #[serde(default, skip_serializing_if = "StreamHeaders::is_empty")]
    pub headers: StreamHeaders,
    /// The playlist marks the stream as DRM-encrypted (Widevine, PlayReady,
    /// ClearKey...). Aurora does not decrypt protected streams.
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub drm: bool,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(tag = "kind", rename_all = "lowercase")]
pub enum SourceKind {
    M3u { location: String },
    Xtream { server: String, username: String, password: String },
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct Source {
    pub id: u64,
    pub name: String,
    #[serde(flatten)]
    pub kind: SourceKind,
    #[serde(default)]
    pub channel_count: usize,
    #[serde(default)]
    pub updated_unix: i64,
    /// Other addresses (scheme://host:port) of the same provider, tried when
    /// the one in use stops answering.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub backups: Vec<String>,
    /// Last check result per address.
    #[serde(default, skip_serializing_if = "std::collections::HashMap::is_empty")]
    pub health: std::collections::HashMap<String, ServerHealth>,
}

#[derive(Clone, Debug, Default, Serialize, Deserialize, PartialEq)]
pub struct ServerHealth {
    pub ok: bool,
    /// Response time of the last successful check.
    #[serde(default)]
    pub ms: u32,
    /// When it was last checked (unix seconds).
    #[serde(default)]
    pub checked: i64,
    /// When it started failing; 0 while it works.
    #[serde(default)]
    pub failing_since: i64,
}

/// "scheme://host:port" of an http(s) URL, lower-cased; None for anything else.
pub fn origin_of(url: &str) -> Option<String> {
    let url = url.trim();
    let (scheme, rest) = url.split_once("://")?;
    let scheme = scheme.to_ascii_lowercase();
    if scheme != "http" && scheme != "https" {
        return None;
    }
    let host = rest.split(['/', '?', '#']).next().unwrap_or("");
    if host.is_empty() {
        return None;
    }
    Some(format!("{scheme}://{}", host.to_ascii_lowercase()))
}

/// Swaps the origin of `url` when it is `from`; None when it isn't.
pub fn swap_origin(url: &str, from: &str, to: &str) -> Option<String> {
    let origin = origin_of(url)?;
    if origin != from {
        return None;
    }
    // Keep everything after the original-case origin.
    let cut = url.find("://").map(|i| i + 3)?;
    let rest = &url[cut..];
    let path = rest.find(['/', '?', '#']).map(|i| &rest[i..]).unwrap_or("");
    Some(format!("{to}{path}"))
}

impl Source {
    /// The address in use, if this playlist comes from a server.
    pub fn origin(&self) -> Option<String> {
        match &self.kind {
            SourceKind::M3u { location } => origin_of(location),
            SourceKind::Xtream { server, .. } => origin_of(&xtream::normalize_server(server)),
        }
    }

    /// Every known address, the one in use first.
    pub fn origins(&self) -> Vec<String> {
        let mut out: Vec<String> = self.origin().into_iter().collect();
        for b in &self.backups {
            if !out.contains(b) {
                out.push(b.clone());
            }
        }
        out
    }

    /// Points the playlist at another of its addresses; the old one becomes
    /// a backup.
    pub fn switch_origin(&mut self, to: &str) {
        let Some(from) = self.origin() else { return };
        if from == to {
            return;
        }
        match &mut self.kind {
            SourceKind::M3u { location } => {
                if let Some(u) = swap_origin(location, &from, to) {
                    *location = u;
                }
            }
            SourceKind::Xtream { server, .. } => {
                let s = xtream::normalize_server(server);
                if let Some(u) = swap_origin(&s, &from, to) {
                    *server = u;
                }
            }
        }
        self.backups.retain(|b| b != to);
        if !self.backups.contains(&from) {
            self.backups.insert(0, from);
        }
    }
}

impl Source {
    pub fn detail(&self) -> String {
        let what = match &self.kind {
            SourceKind::M3u { location } => {
                if location.starts_with("http://") || location.starts_with("https://") {
                    "M3U link".to_string()
                } else {
                    "M3U file".to_string()
                }
            }
            SourceKind::Xtream { server, .. } => format!("Xtream Codes, {}", host_of(server)),
        };
        let what = match self.backups.len() {
            0 => what,
            1 => format!("{what}, 1 backup server"),
            n => format!("{what}, {n} backup servers"),
        };
        match self.channel_count {
            0 => what,
            1 => format!("{what}, 1 channel"),
            n => format!("{what}, {} channels", group_thousands(n)),
        }
    }
}

pub fn host_of(url: &str) -> String {
    let rest = url.split("://").nth(1).unwrap_or(url);
    rest.split(['/', '?']).next().unwrap_or(rest).to_string()
}

pub fn group_thousands(n: usize) -> String {
    let s = n.to_string();
    let mut out = String::with_capacity(s.len() + s.len() / 3);
    for (i, c) in s.chars().enumerate() {
        if i > 0 && (s.len() - i) % 3 == 0 {
            out.push(',');
        }
        out.push(c);
    }
    out
}

/// Downloads or reads a source and returns its channels, numbered in order.
/// An M3U playlist's movies and episodes are taken out and cached as its
/// movie and series catalogues.
pub fn load(source: &Source) -> Result<Vec<Channel>, String> {
    let mut channels = match &source.kind {
        SourceKind::M3u { location } => {
            let text = crate::net::read_text(location)?;
            let mut all = m3u::parse(&text);
            drop(text);
            let (movies, series) = crate::vod::split_m3u(&mut all);
            let has_vod = !movies.is_empty() || !series.is_empty();
            crate::config::save_catalogue(source.id, crate::vod::Kind::Movies, &movies);
            crate::config::save_catalogue(source.id, crate::vod::Kind::Series, &series);
            if all.is_empty() && has_vod {
                return Ok(all);
            }
            all
        }
        SourceKind::Xtream { server, username, password } => xtream::Account::new(server, username, password).live_channels()?,
    };
    if channels.is_empty() {
        return Err("The playlist has no channels in it.".into());
    }
    for (i, ch) in channels.iter_mut().enumerate() {
        if ch.number == 0 {
            ch.number = i as u32 + 1;
        }
    }
    Ok(channels)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn origins_and_swapping() {
        assert_eq!(origin_of("http://Dns.Example:8080/get.php?u=1").as_deref(), Some("http://dns.example:8080"));
        assert_eq!(origin_of("C:/lists/a.m3u"), None);
        assert_eq!(
            swap_origin("http://dns.example:8080/live/u/p/1.ts", "http://dns.example:8080", "http://b.example:80").as_deref(),
            Some("http://b.example:80/live/u/p/1.ts")
        );
        assert_eq!(swap_origin("http://other:1/x", "http://dns.example:8080", "http://b"), None);

        let mut s = Source {
            id: 1,
            name: "x".into(),
            kind: SourceKind::Xtream { server: "dns.example:8080".into(), username: "u".into(), password: "p".into() },
            channel_count: 0,
            updated_unix: 0,
            backups: vec!["http://b.example".into()],
            health: Default::default(),
        };
        assert_eq!(s.origins(), vec!["http://dns.example:8080".to_string(), "http://b.example".to_string()]);
        s.switch_origin("http://b.example");
        assert_eq!(s.origin().as_deref(), Some("http://b.example"));
        assert_eq!(s.backups, vec!["http://dns.example:8080".to_string()]);
    }
}
