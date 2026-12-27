//! Settings and playlist cache, stored as small JSON files in the user's
//! config and cache folders.

use crate::playlist::{Channel, Source};
use crate::video::EngineKind;
use crate::vod::{Catalogue, Kind};
use serde::{Deserialize, Serialize};
use std::path::PathBuf;

#[derive(Serialize, Deserialize)]
#[serde(default)]
pub struct Config {
    pub sources: Vec<Source>,
    pub active_source: Option<u64>,
    pub favorites: Vec<String>,
    pub recent: Vec<String>,
    pub engine: EngineKind,
    pub hardware_decoding: bool,
    pub buffer_secs: f32,
    pub volume: f32,
    pub muted: bool,
    pub last_url: Option<String>,
    pub next_id: u64,
    /// Channels (by URL) that only play on the other engine. Filled in
    /// automatically when a channel fails on the default engine and the
    /// other one plays it.
    #[serde(default, skip_serializing_if = "std::collections::HashMap::is_empty")]
    pub engine_for: std::collections::HashMap<String, EngineKind>,
    /// Sidebar category order and hidden categories, per playlist id.
    #[serde(default, skip_serializing_if = "std::collections::HashMap::is_empty")]
    pub group_layout: std::collections::HashMap<u64, GroupLayout>,
    /// Show each channel once, picking its best version.
    pub merge_duplicates: bool,
    /// Channel orders you arranged, by playlist and list ("3|c:PT").
    #[serde(default, skip_serializing_if = "std::collections::HashMap::is_empty")]
    pub channel_order: std::collections::HashMap<String, Vec<String>>,
    /// Versions you picked by hand, by channel (family key -> stream).
    #[serde(default, skip_serializing_if = "std::collections::HashMap::is_empty")]
    pub pinned_versions: std::collections::HashMap<String, String>,
    /// Movies and episodes started, newest first, with how far they got.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub watch: Vec<WatchEntry>,
}

/// How far a movie or episode was watched.
#[derive(Clone, Debug, Default, Serialize, Deserialize)]
pub struct WatchEntry {
    pub source: u64,
    pub kind: Kind,
    /// The movie's or the series' id in its catalogue.
    pub title_id: u64,
    /// The episode's id; empty for a movie.
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub episode: String,
    pub name: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub subtitle: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub poster: String,
    /// Where to find it again: the stream for M3U, the file type for Xtream.
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub url: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub ext: String,
    #[serde(default)]
    pub season: u32,
    #[serde(default)]
    pub number: u32,
    pub position: f64,
    pub duration: f64,
    pub updated: i64,
}

/// Entries kept; the oldest are forgotten.
pub const WATCH_MAX: usize = 150;

impl WatchEntry {
    pub fn same_item(&self, other: &WatchEntry) -> bool {
        self.source == other.source && self.kind == other.kind && self.title_id == other.title_id && self.episode == other.episode
    }

    /// Watched to the end (the credits count as the end).
    pub fn finished(&self) -> bool {
        self.duration > 0.0 && self.position >= self.duration - (self.duration * 0.05).clamp(30.0, 300.0)
    }

    /// Started and worth resuming.
    pub fn resumable(&self) -> bool {
        self.position >= 30.0 && !self.finished()
    }

    pub fn fraction(&self) -> f32 {
        if self.duration > 0.0 { (self.position / self.duration).clamp(0.0, 1.0) as f32 } else { 0.0 }
    }
}

#[derive(Clone, Debug, Default, Serialize, Deserialize)]
#[serde(default)]
pub struct GroupLayout {
    pub order: Vec<String>,
    pub hidden: Vec<String>,
}

impl Default for Config {
    fn default() -> Self {
        Self {
            sources: Vec::new(),
            active_source: None,
            favorites: Vec::new(),
            recent: Vec::new(),
            engine: EngineKind::Mdk,
            hardware_decoding: true,
            buffer_secs: 2.0,
            volume: 0.8,
            muted: false,
            last_url: None,
            next_id: 1,
            engine_for: Default::default(),
            group_layout: Default::default(),
            merge_duplicates: true,
            channel_order: Default::default(),
            pinned_versions: Default::default(),
            watch: Vec::new(),
        }
    }
}

/// Where the app's log goes: next to the settings, so it is easy to find.
pub fn log_path() -> Option<std::path::PathBuf> {
    dirs().map(|d| d.config_dir().join("aurora.log"))
}

fn dirs() -> Option<directories::ProjectDirs> {
    directories::ProjectDirs::from("app", "Aurora", "Aurora IPTV")
}

fn config_path() -> Option<PathBuf> {
    dirs().map(|d| d.config_dir().join("config.json"))
}

fn cache_path(source_id: u64) -> Option<PathBuf> {
    dirs().map(|d| d.cache_dir().join(format!("playlist-{source_id}.json")))
}

fn write_atomic(path: &PathBuf, bytes: &[u8]) -> std::io::Result<()> {
    if let Some(dir) = path.parent() {
        std::fs::create_dir_all(dir)?;
    }
    let tmp = path.with_extension("tmp");
    std::fs::write(&tmp, bytes)?;
    std::fs::rename(&tmp, path)
}

impl Config {
    pub fn load() -> Self {
        config_path()
            .and_then(|p| std::fs::read(p).ok())
            .and_then(|b| serde_json::from_slice(&b).ok())
            .unwrap_or_default()
    }

    pub fn save(&self) {
        if let (Some(path), Ok(bytes)) = (config_path(), serde_json::to_vec_pretty(self)) {
            if let Err(e) = write_atomic(&path, &bytes) {
                log::warn!("could not save settings: {e}");
            }
        }
    }

    pub fn allocate_id(&mut self) -> u64 {
        let id = self.next_id.max(1);
        self.next_id = id + 1;
        id
    }

    pub fn active(&self) -> Option<&Source> {
        let id = self.active_source?;
        self.sources.iter().find(|s| s.id == id)
    }
}

pub fn save_channels(source_id: u64, channels: &[Channel]) {
    if let (Some(path), Ok(bytes)) = (cache_path(source_id), serde_json::to_vec(channels)) {
        if let Err(e) = write_atomic(&path, &bytes) {
            log::warn!("could not cache playlist: {e}");
        }
    }
}

pub fn load_channels(source_id: u64) -> Option<Vec<Channel>> {
    let bytes = std::fs::read(cache_path(source_id)?).ok()?;
    serde_json::from_slice(&bytes).ok()
}

pub fn delete_channels(source_id: u64) {
    if let Some(p) = cache_path(source_id) {
        let _ = std::fs::remove_file(&p);
        let _ = std::fs::remove_file(probes_path(&p));
    }
    for kind in [Kind::Movies, Kind::Series] {
        if let Some(p) = catalogue_path(source_id, kind) {
            let _ = std::fs::remove_file(p);
        }
    }
}

fn catalogue_path(source_id: u64, kind: Kind) -> Option<PathBuf> {
    dirs().map(|d| d.cache_dir().join(format!("{}-{source_id}.json", kind.file_tag())))
}

pub fn save_catalogue(source_id: u64, kind: Kind, cat: &Catalogue) {
    if let (Some(path), Ok(bytes)) = (catalogue_path(source_id, kind), serde_json::to_vec(cat)) {
        if let Err(e) = write_atomic(&path, &bytes) {
            log::warn!("could not cache the {} list: {e}", kind.file_tag());
        }
    }
}

/// The cached catalogue and when it was saved (Unix seconds).
pub fn load_catalogue(source_id: u64, kind: Kind) -> Option<(Catalogue, i64)> {
    let path = catalogue_path(source_id, kind)?;
    let saved = std::fs::metadata(&path)
        .and_then(|m| m.modified())
        .ok()
        .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
        .map(|d| d.as_secs() as i64)
        .unwrap_or(0);
    let bytes = std::fs::read(path).ok()?;
    serde_json::from_slice(&bytes).ok().map(|c| (c, saved))
}

fn games_path() -> Option<PathBuf> {
    dirs().map(|d| d.cache_dir().join("games.json"))
}

pub fn save_games(json: &str) {
    if let Some(path) = games_path() {
        if let Err(e) = write_atomic(&path, json.as_bytes()) {
            log::warn!("could not cache the games: {e}");
        }
    }
}

pub fn load_games() -> Option<String> {
    std::fs::read_to_string(games_path()?).ok()
}

/// Results of the old channel tester, which no longer exists.
fn probes_path(cache: &std::path::Path) -> PathBuf {
    cache.with_extension("tests.json")
}

/// Deletes what the old channel tester left behind for a playlist.
pub fn forget_channel_tests(source_id: u64) {
    if let Some(p) = cache_path(source_id) {
        let _ = std::fs::remove_file(probes_path(&p));
    }
}

pub fn now_unix() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_secs() as i64)
        .unwrap_or(0)
}
