//! Xtream Codes player API (`player_api.php`).

use super::Channel;
use base64::Engine;
use serde_json::Value;
use std::collections::HashMap;

pub struct Account {
    base: String,
    user: String,
    pass: String,
}

#[derive(Clone, Debug, Default)]
pub struct Programme {
    pub title: String,
    pub start: i64,
    pub end: i64,
}

fn enc(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for b in s.bytes() {
        if b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_' | b'.' | b'~') {
            out.push(b as char);
        } else {
            out.push_str(&format!("%{b:02X}"));
        }
    }
    out
}

fn as_string(v: &Value) -> String {
    match v {
        Value::String(s) => s.clone(),
        Value::Number(n) => n.to_string(),
        _ => String::new(),
    }
}

fn details(info: &Value) -> crate::vod::Details {
    let year = ["releasedate", "releaseDate", "release_date", "year"]
        .iter()
        .find_map(|k| as_string(&info[*k]).get(..4).and_then(|y| y.parse::<u16>().ok()))
        .filter(|y| (1900..=2100).contains(y))
        .unwrap_or(0);
    crate::vod::Details {
        plot: as_string(&info["plot"]).trim().to_string(),
        genre: as_string(&info["genre"]),
        cast: as_string(&info["cast"]),
        duration_secs: duration_secs(info),
        year,
        rating: as_string(&info["rating"]).parse().unwrap_or(0.0),
    }
}

/// "duration_secs", or "duration" as HH:MM:SS.
fn duration_secs(info: &Value) -> u32 {
    if let Some(s) = as_u64(&info["duration_secs"]) {
        return s as u32;
    }
    as_string(&info["duration"]).split(':').filter_map(|p| p.trim().parse::<u32>().ok()).fold(0, |acc, n| acc * 60 + n)
}

/// Providers often repeat the show and "S01E02" in each episode's title.
fn clean_episode_title(title: &str, number: u32) -> String {
    let t = title.trim();
    let cleaned = if crate::vod::episode_of(t).is_some() { crate::vod::episode_suffix(t).unwrap_or("") } else { t };
    if cleaned.is_empty() { format!("Episode {number}") } else { cleaned.to_string() }
}

fn as_u64(v: &Value) -> Option<u64> {
    match v {
        Value::Number(n) => n.as_u64(),
        Value::String(s) => s.trim().parse().ok(),
        _ => None,
    }
}

pub fn normalize_server(server: &str) -> String {
    let mut s = server.trim().trim_end_matches('/').to_string();
    if !s.starts_with("http://") && !s.starts_with("https://") {
        s = format!("http://{s}");
    }
    // People often paste the whole API link.
    if let Some(i) = s.find("/player_api.php") {
        s.truncate(i);
    }
    if let Some(i) = s.find("/get.php") {
        s.truncate(i);
    }
    s
}

impl Account {
    pub fn new(server: &str, user: &str, pass: &str) -> Self {
        Self { base: normalize_server(server), user: user.trim().to_string(), pass: pass.trim().to_string() }
    }

    fn api(&self, action: &str) -> String {
        format!("{}/player_api.php?username={}&password={}&action={action}", self.base, enc(&self.user), enc(&self.pass))
    }

    /// Quick check that the server answers and accepts the login.
    pub fn check_login(&self) -> Result<(), String> {
        let login = crate::net::get_json_quick(&self.login_url())?;
        let info = login.get("user_info").ok_or("the server didn't answer like an Xtream server")?;
        if info.get("auth").map(|a| as_string(a) == "0").unwrap_or(false) {
            return Err("login refused".into());
        }
        Ok(())
    }


    fn login_url(&self) -> String {
        format!("{}/player_api.php?username={}&password={}", self.base, enc(&self.user), enc(&self.pass))
    }

    pub fn live_channels(&self) -> Result<Vec<Channel>, String> {
        // The bare call tells us whether the login works.
        let login = crate::net::get_json(&self.login_url())?;
        if let Some(info) = login.get("user_info") {
            if info.get("auth").map(|a| as_string(a) == "0").unwrap_or(false) {
                return Err("The server didn't accept this username and password.".into());
            }
            if let Some(status) = info.get("status").map(as_string) {
                if !status.is_empty() && !status.eq_ignore_ascii_case("active") {
                    return Err(format!("This account is {}. Contact your provider.", status.to_lowercase()));
                }
            }
        }

        let cats = crate::net::get_json(&self.api("get_live_categories"))?;
        let mut names: HashMap<String, String> = HashMap::new();
        if let Value::Array(items) = &cats {
            for c in items {
                names.insert(as_string(&c["category_id"]), as_string(&c["category_name"]));
            }
        }
        let streams = crate::net::get_json(&self.api("get_live_streams"))?;
        let Value::Array(items) = streams else {
            return Err("The server didn't return a channel list.".into());
        };
        let mut out = Vec::with_capacity(items.len());
        for s in &items {
            let Some(id) = as_u64(&s["stream_id"]) else { continue };
            let cat = as_string(&s["category_id"]);
            out.push(Channel {
                name: as_string(&s["name"]).trim().to_string(),
                url: format!("{}/live/{}/{}/{id}.ts", self.base, enc(&self.user), enc(&self.pass)),
                logo: as_string(&s["stream_icon"]),
                group: names.get(&cat).cloned().unwrap_or_default(),
                tvg_id: as_string(&s["epg_channel_id"]),
                number: as_u64(&s["num"]).unwrap_or(0) as u32,
                stream_id: Some(id),
                ..Default::default()
            });
        }
        Ok(out)
    }

    /// The movie or series catalogue.
    pub fn catalogue(&self, kind: crate::vod::Kind) -> Result<crate::vod::Catalogue, String> {
        use crate::vod::{build_catalogue, Kind, RawCategory, RawTitle};
        let (cats, list) = match kind {
            Kind::Movies => ("get_vod_categories", "get_vod_streams"),
            Kind::Series => ("get_series_categories", "get_series"),
        };
        // Some servers answer an empty catalogue with {} or null.
        let cats: Vec<RawCategory> = crate::net::get_typed::<Option<Vec<RawCategory>>>(&self.api(cats)).ok().flatten().unwrap_or_default();
        let raw: Vec<RawTitle> = match crate::net::get_typed::<Option<Vec<RawTitle>>>(&self.api(list)) {
            Ok(v) => v.unwrap_or_default(),
            Err(e) => return Err(e),
        };
        Ok(build_catalogue(kind, cats, raw))
    }

    pub fn movie_url(&self, id: u64, ext: &str) -> String {
        let ext = if ext.is_empty() { "mp4" } else { ext };
        format!("{}/movie/{}/{}/{id}.{ext}", self.base, enc(&self.user), enc(&self.pass))
    }

    pub fn episode_url(&self, id: &str, ext: &str) -> String {
        let ext = if ext.is_empty() { "mp4" } else { ext };
        format!("{}/series/{}/{}/{id}.{ext}", self.base, enc(&self.user), enc(&self.pass))
    }

    pub fn movie_details(&self, id: u64) -> Result<crate::vod::Details, String> {
        let v = crate::net::get_json_quick(&format!("{}&vod_id={id}", self.api("get_vod_info")))?;
        Ok(details(&v["info"]))
    }

    pub fn series_info(&self, id: u64) -> Result<crate::vod::SeriesInfo, String> {
        let v = crate::net::get_json(&format!("{}&series_id={id}", self.api("get_series_info")))?;
        let mut out = crate::vod::SeriesInfo { details: details(&v["info"]), episodes: Vec::new() };
        // "episodes" is an object keyed by season number, each a list.
        if let Value::Object(seasons) = &v["episodes"] {
            for (key, list) in seasons {
                let Value::Array(items) = list else { continue };
                for e in items {
                    let info = &e["info"];
                    let season = as_u64(&e["season"]).or_else(|| key.parse().ok()).unwrap_or(1) as u32;
                    let number = as_u64(&e["episode_num"]).unwrap_or(0) as u32;
                    let title = as_string(&e["title"]);
                    out.episodes.push(crate::vod::Episode {
                        id: as_string(&e["id"]),
                        season,
                        number,
                        title: clean_episode_title(&title, number),
                        ext: as_string(&e["container_extension"]),
                        url: String::new(),
                        duration_secs: duration_secs(info),
                        plot: as_string(&info["plot"]),
                        still: as_string(&info["movie_image"]),
                    });
                }
            }
        }
        out.episodes.sort_by_key(|e| (e.season, e.number));
        Ok(out)
    }

    pub fn short_epg(&self, stream_id: u64) -> Result<Vec<Programme>, String> {
        let v = crate::net::get_json_quick(&format!("{}&stream_id={stream_id}&limit=4", self.api("get_short_epg")))?;
        let mut out = Vec::new();
        if let Some(Value::Array(items)) = v.get("epg_listings") {
            for it in items {
                let title = decode_b64(&as_string(&it["title"]));
                let start = as_u64(&it["start_timestamp"]).unwrap_or(0) as i64;
                let end = as_u64(&it["stop_timestamp"]).unwrap_or(0) as i64;
                if !title.is_empty() && end > start {
                    out.push(Programme { title, start, end });
                }
            }
        }
        out.sort_by_key(|p| p.start);
        Ok(out)
    }
}

fn decode_b64(s: &str) -> String {
    base64::engine::general_purpose::STANDARD
        .decode(s.trim())
        .ok()
        .and_then(|b| String::from_utf8(b).ok())
        .unwrap_or_else(|| s.to_string())
        .trim()
        .to_string()
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn server_normalization() {
        assert_eq!(normalize_server("tv.example:8080/"), "http://tv.example:8080");
        assert_eq!(normalize_server("https://a.b/player_api.php?username=x"), "https://a.b");
    }
    #[test]
    fn encoding() {
        assert_eq!(enc("a b&c"), "a%20b%26c");
    }
}
