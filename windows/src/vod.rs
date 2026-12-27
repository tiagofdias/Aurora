//! Movies and series: the catalogue a playlist offers besides live TV.
//!
//! Xtream accounts list them through their own API calls; those lists can be
//! large, so they are fetched only when Movies or Series is first opened and
//! then cached on disk like the channel list. M3U playlists mix them in with
//! the channels; [`split_m3u`] takes them out when the playlist loads.

use crate::playlist::Channel;
use serde::{Deserialize, Deserializer, Serialize};
use std::collections::HashMap;

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub enum Kind {
    #[default]
    Movies,
    Series,
}

impl Kind {
    pub fn file_tag(self) -> &'static str {
        match self {
            Kind::Movies => "movies",
            Kind::Series => "series",
        }
    }
}

/// A movie, or a series (whose episodes come from [`SeriesInfo`]).
#[derive(Clone, Debug, Default, Serialize, Deserialize)]
pub struct Title {
    /// Xtream stream or series id; for M3U, the position in the playlist.
    pub id: u64,
    pub name: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub poster: String,
    /// Index into [`Catalogue::categories`].
    #[serde(default)]
    pub category: u32,
    /// Out of 10; 0 when unknown.
    #[serde(default)]
    pub rating: f32,
    #[serde(default)]
    pub year: u16,
    /// When the provider added it (Unix seconds), 0 when unknown.
    #[serde(default)]
    pub added: i64,
    /// The file type Xtream serves it as (mp4, mkv...).
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub ext: String,
    /// The stream for M3U movies; Xtream builds it from the id.
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub url: String,
    /// M3U series carry their episodes; Xtream series fetch them on demand.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub episodes: Vec<Episode>,
}

#[derive(Clone, Debug, Default, Serialize, Deserialize)]
pub struct Episode {
    pub id: String,
    pub season: u32,
    pub number: u32,
    pub title: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub ext: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub url: String,
    #[serde(default)]
    pub duration_secs: u32,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub plot: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub still: String,
}

#[derive(Clone, Debug, Default, Serialize, Deserialize)]
pub struct Catalogue {
    pub categories: Vec<String>,
    pub titles: Vec<Title>,
}

impl Catalogue {
    pub fn is_empty(&self) -> bool {
        self.titles.is_empty()
    }

    /// How many titles each category holds, by category index.
    pub fn counts(&self) -> Vec<usize> {
        let mut out = vec![0; self.categories.len()];
        for t in &self.titles {
            if let Some(n) = out.get_mut(t.category as usize) {
                *n += 1;
            }
        }
        out
    }

    /// Titles in a category (`None`: all), matching every word of `query`,
    /// newest first when `newest` is set, otherwise in the provider's order.
    pub fn filter(&self, category: Option<u32>, query: &str, newest: bool) -> Vec<u32> {
        let words: Vec<String> = query.split_whitespace().map(fold).collect();
        let mut rows: Vec<u32> = self
            .titles
            .iter()
            .enumerate()
            .filter(|(_, t)| category.is_none_or(|c| t.category == c))
            .filter(|(_, t)| {
                if words.is_empty() {
                    return true;
                }
                let name = fold(&t.name);
                words.iter().all(|w| name.contains(w.as_str()))
            })
            .map(|(i, _)| i as u32)
            .collect();
        if newest {
            rows.sort_by_key(|&i| std::cmp::Reverse(self.titles[i as usize].added));
        }
        rows
    }
}

/// Lower case without accents, for search.
pub fn fold(s: &str) -> String {
    s.chars()
        .map(|c| match c {
            'á' | 'à' | 'â' | 'ã' | 'ä' | 'Á' | 'À' | 'Â' | 'Ã' | 'Ä' => 'a',
            'é' | 'è' | 'ê' | 'ë' | 'É' | 'È' | 'Ê' | 'Ë' => 'e',
            'í' | 'ì' | 'î' | 'ï' | 'Í' | 'Ì' | 'Î' | 'Ï' => 'i',
            'ó' | 'ò' | 'ô' | 'õ' | 'ö' | 'Ó' | 'Ò' | 'Ô' | 'Õ' | 'Ö' => 'o',
            'ú' | 'ù' | 'û' | 'ü' | 'Ú' | 'Ù' | 'Û' | 'Ü' => 'u',
            'ç' | 'Ç' => 'c',
            'ñ' | 'Ñ' => 'n',
            c => c.to_ascii_lowercase(),
        })
        .collect::<String>()
        .to_lowercase()
}

/// Details shown on a movie's page, fetched when it opens.
#[derive(Clone, Debug, Default)]
pub struct Details {
    pub plot: String,
    pub genre: String,
    pub cast: String,
    pub duration_secs: u32,
    pub year: u16,
    pub rating: f32,
}

/// A series' page: its details and every episode, by season.
#[derive(Clone, Debug, Default)]
pub struct SeriesInfo {
    pub details: Details,
    pub episodes: Vec<Episode>,
}

// ---------------------------------------------------------------------------
// Names
// ---------------------------------------------------------------------------

/// The year in a title such as "Heat (1995)" or "Heat - 1995", and the
/// title without it.
pub fn split_year(name: &str) -> (String, u16) {
    let t = name.trim();
    let bytes = t.as_bytes();
    // "(1995)" or "[1995]" anywhere, or a trailing "1995".
    for (open, close) in [(b'(', b')'), (b'[', b']')] {
        if let Some(i) = t.rfind(open as char) {
            // Byte offsets are checked with get(): titles are often not ASCII.
            if bytes.len() >= i + 6 && bytes.get(i + 5) == Some(&close) {
                if let (Some(y), Some(tail)) = (t.get(i + 1..i + 5).and_then(year_at), t.get(i + 6..)) {
                    let rest = format!("{}{}", t[..i].trim_end(), tail);
                    return (rest.trim().trim_end_matches(['-', ' ']).to_string(), y);
                }
            }
        }
    }
    if t.len() > 6 && t.is_char_boundary(t.len() - 4) {
        let (head, tail) = t.split_at(t.len() - 4);
        if head.trim_end().ends_with('-') {
            if let Some(y) = year_at(tail) {
                return (head.trim_end_matches(['-', ' ']).to_string(), y);
            }
        }
    }
    (t.to_string(), 0)
}

fn year_at(s: &str) -> Option<u16> {
    let y: u16 = s.parse().ok()?;
    (1900..=2100).contains(&y).then_some(y)
}

/// "Show S01E02", "Show S1 E2", "Show 1x02": the show, season and episode.
pub fn episode_of(name: &str) -> Option<(String, u32, u32)> {
    let (start, _, season, ep) = episode_marker(name)?;
    let show = name[..start].trim().trim_end_matches(['-', '|', ':', ' ']).trim().to_string();
    (!show.is_empty()).then_some((show, season, ep))
}

/// What follows the episode marker: "Dark S01E02 - Lies" gives "Lies".
pub fn episode_suffix(name: &str) -> Option<&str> {
    let (_, end, _, _) = episode_marker(name)?;
    let rest = name[end..].trim_start_matches([' ', '-', ':', '|', '.']).trim();
    (!rest.is_empty()).then_some(rest)
}

/// Where the season and episode marker sits: (start, end, season, episode).
fn episode_marker(name: &str) -> Option<(usize, usize, u32, u32)> {
    let b = name.as_bytes();
    let up = |i: usize| b.get(i).map(|c| c.to_ascii_uppercase());
    for i in 0..b.len() {
        let word_start = i == 0 || !b[i - 1].is_ascii_alphanumeric();
        if !word_start {
            continue;
        }
        // SxxExx, with an optional space before E.
        if up(i) == Some(b'S') {
            let (season, j) = digits(b, i + 1);
            if j > i + 1 {
                let k = if b.get(j) == Some(&b' ') { j + 1 } else { j };
                if up(k) == Some(b'E') {
                    let (ep, end) = digits(b, k + 1);
                    if end > k + 1 && b.get(end).is_none_or(|c| !c.is_ascii_alphabetic()) {
                        return Some((i, end, season, ep));
                    }
                }
            }
        }
        // 1x02
        if b[i].is_ascii_digit() && i > 0 {
            let (season, j) = digits(b, i);
            if up(j) == Some(b'X') {
                let (ep, end) = digits(b, j + 1);
                if end == j + 3 && b.get(end).is_none_or(|c| !c.is_ascii_alphanumeric()) {
                    return Some((i, end, season, ep));
                }
            }
        }
    }
    None
}

/// The number starting at `from` (up to 4 digits) and where it ends.
fn digits(b: &[u8], from: usize) -> (u32, usize) {
    let mut end = from;
    let mut n = 0u32;
    while end < b.len() && b[end].is_ascii_digit() && end - from < 4 {
        n = n * 10 + (b[end] - b'0') as u32;
        end += 1;
    }
    (n, end)
}

// ---------------------------------------------------------------------------
// M3U
// ---------------------------------------------------------------------------

/// Whether an M3U entry is a movie or an episode rather than a channel.
fn vod_kind(ch: &Channel) -> Option<Kind> {
    let url = ch.url.to_ascii_lowercase();
    let path = url.split(['?', '|']).next().unwrap_or("");
    if path.contains("/series/") {
        return Some(Kind::Series);
    }
    let file_like = [".mp4", ".mkv", ".avi", ".mov", ".m4v", ".wmv", ".webm"].iter().any(|e| path.ends_with(e));
    if path.contains("/movie/") || file_like {
        return Some(if episode_of(&ch.name).is_some() { Kind::Series } else { Kind::Movies });
    }
    None
}

/// Takes the movies and episodes out of an M3U playlist's entries.
pub fn split_m3u(channels: &mut Vec<Channel>) -> (Catalogue, Catalogue) {
    let mut movies = Catalogue::default();
    let mut series = Catalogue::default();
    let mut movie_cats: HashMap<String, u32> = HashMap::new();
    let mut series_cats: HashMap<String, u32> = HashMap::new();
    let mut shows: HashMap<(u32, String), usize> = HashMap::new();
    let mut live = Vec::with_capacity(channels.len());
    for (pos, ch) in std::mem::take(channels).into_iter().enumerate() {
        let Some(kind) = vod_kind(&ch) else {
            live.push(ch);
            continue;
        };
        let group = category_name(&ch.group);
        match kind {
            Kind::Movies => {
                let category = category_index(&mut movies.categories, &mut movie_cats, group);
                let (name, year) = split_year(&ch.name);
                movies.titles.push(Title {
                    id: pos as u64,
                    name,
                    poster: ch.logo,
                    category,
                    year,
                    url: ch.url,
                    ..Default::default()
                });
            }
            Kind::Series => {
                let category = category_index(&mut series.categories, &mut series_cats, group);
                let (show, season, number) = episode_of(&ch.name).unwrap_or_else(|| (ch.name.clone(), 1, 0));
                let (show_name, year) = split_year(&show);
                let key = (category, fold(&show_name));
                let at = *shows.entry(key).or_insert_with(|| {
                    series.titles.push(Title {
                        id: pos as u64,
                        name: show_name,
                        poster: ch.logo.clone(),
                        category,
                        year,
                        ..Default::default()
                    });
                    series.titles.len() - 1
                });
                let t = &mut series.titles[at];
                let number = if number == 0 { t.episodes.len() as u32 + 1 } else { number };
                t.episodes.push(Episode {
                    id: pos.to_string(),
                    season,
                    number,
                    title: format!("Episode {number}"),
                    url: ch.url,
                    ..Default::default()
                });
            }
        }
    }
    for t in &mut series.titles {
        t.episodes.sort_by_key(|e| (e.season, e.number));
    }
    *channels = live;
    (movies, series)
}

/// "Movies | Action" is just "Action" on the Movies page.
fn category_name(group: &str) -> String {
    let g = group.trim();
    let lower = g.to_lowercase();
    for prefix in ["movies", "movie", "films", "filmes", "film", "vod", "tv series", "tv shows", "series", "séries"] {
        if let Some(rest) = lower.strip_prefix(prefix) {
            let rest_trim = rest.trim_start();
            if let Some(sep) = rest_trim.chars().next().filter(|c| matches!(c, '|' | ':' | '-' | '/')) {
                let cut = g.len() - rest_trim.len() + sep.len_utf8();
                // Lower case can change byte lengths; skip if the cut is off.
                let name = g.get(cut..).unwrap_or("").trim();
                if !name.is_empty() {
                    return name.to_string();
                }
            }
        }
    }
    if g.is_empty() { "Other".into() } else { g.to_string() }
}

fn category_index(names: &mut Vec<String>, index: &mut HashMap<String, u32>, group: String) -> u32 {
    *index.entry(group.clone()).or_insert_with(|| {
        names.push(group);
        names.len() as u32 - 1
    })
}

// ---------------------------------------------------------------------------
// Xtream
// ---------------------------------------------------------------------------

/// Xtream servers send numbers as numbers or strings, and null for both.
fn loose_string<'de, D: Deserializer<'de>>(d: D) -> Result<String, D::Error> {
    Ok(match serde_json::Value::deserialize(d)? {
        serde_json::Value::String(s) => s,
        serde_json::Value::Number(n) => n.to_string(),
        _ => String::new(),
    })
}

fn loose_f64<'de, D: Deserializer<'de>>(d: D) -> Result<f64, D::Error> {
    Ok(match serde_json::Value::deserialize(d)? {
        serde_json::Value::Number(n) => n.as_f64().unwrap_or(0.0),
        serde_json::Value::String(s) => s.trim().parse().unwrap_or(0.0),
        _ => 0.0,
    })
}

#[derive(Deserialize)]
pub(crate) struct RawCategory {
    #[serde(default, deserialize_with = "loose_string")]
    pub category_id: String,
    #[serde(default, deserialize_with = "loose_string")]
    pub category_name: String,
}

/// One entry of `get_vod_streams` or `get_series`; only what is shown.
#[derive(Deserialize)]
pub(crate) struct RawTitle {
    #[serde(default, deserialize_with = "loose_f64")]
    pub stream_id: f64,
    #[serde(default, deserialize_with = "loose_f64")]
    pub series_id: f64,
    #[serde(default, deserialize_with = "loose_string")]
    pub name: String,
    #[serde(default, deserialize_with = "loose_string")]
    pub stream_icon: String,
    #[serde(default, deserialize_with = "loose_string")]
    pub cover: String,
    #[serde(default, deserialize_with = "loose_f64")]
    pub rating: f64,
    #[serde(default, deserialize_with = "loose_f64")]
    pub added: f64,
    #[serde(default, deserialize_with = "loose_f64")]
    pub last_modified: f64,
    #[serde(default, deserialize_with = "loose_string")]
    pub category_id: String,
    #[serde(default, deserialize_with = "loose_string")]
    pub container_extension: String,
    #[serde(default, deserialize_with = "loose_string")]
    pub year: String,
    #[serde(default, deserialize_with = "loose_string", rename = "releaseDate")]
    pub release_date: String,
}

pub(crate) fn build_catalogue(kind: Kind, cats: Vec<RawCategory>, raw: Vec<RawTitle>) -> Catalogue {
    let mut out = Catalogue::default();
    let mut index: HashMap<String, u32> = HashMap::new();
    for c in cats {
        let name = c.category_name.trim().to_string();
        index.insert(c.category_id, out.categories.len() as u32);
        out.categories.push(if name.is_empty() { "Other".into() } else { name });
    }
    out.titles.reserve_exact(raw.len());
    for r in raw {
        let id = match kind {
            Kind::Movies => r.stream_id,
            Kind::Series => r.series_id,
        } as u64;
        if id == 0 || r.name.trim().is_empty() {
            continue;
        }
        let category = match index.get(&r.category_id) {
            Some(&c) => c,
            None => *index.entry(r.category_id).or_insert_with(|| {
                out.categories.push("Other".into());
                out.categories.len() as u32 - 1
            }),
        };
        let (name, name_year) = split_year(&r.name);
        let year = year_at(r.year.get(..4).unwrap_or(""))
            .or_else(|| year_at(r.release_date.get(..4).unwrap_or("")))
            .unwrap_or(name_year);
        let poster = if r.stream_icon.is_empty() { r.cover } else { r.stream_icon };
        out.titles.push(Title {
            id,
            name,
            poster,
            category,
            rating: (r.rating as f32).clamp(0.0, 10.0),
            year,
            added: if r.added > 0.0 { r.added as i64 } else { r.last_modified as i64 },
            ext: r.container_extension,
            ..Default::default()
        });
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn ch(name: &str, url: &str, group: &str) -> Channel {
        Channel { name: name.into(), url: url.into(), group: group.into(), ..Default::default() }
    }

    #[test]
    fn years_and_episodes() {
        assert_eq!(split_year("Heat (1995)"), ("Heat".to_string(), 1995));
        assert_eq!(split_year("Heat - 1995"), ("Heat".to_string(), 1995));
        assert_eq!(split_year("2012"), ("2012".to_string(), 0));
        // Not ASCII: no byte offset may land inside a character.
        for name in ["ハウルの動く城 (2004)", "千と千尋の神隠しラン", "ドラゴンボールーン", "アニメ (ン)", "Été - 1999", "x (ンン)", "ab - ンン", "İstanbul (2019)"] {
            let _ = split_year(name);
            let _ = episode_of(name);
            let _ = category_name(name);
            let _ = category_name(&format!("Movies | {name}"));
        }
        assert_eq!(split_year("ハウルの動く城 (2004)"), ("ハウルの動く城".to_string(), 2004));
        assert_eq!(category_name("İİ | Action"), "İİ | Action".to_string());
        assert_eq!(split_year("Blade Runner 2049"), ("Blade Runner 2049".to_string(), 0));
        assert_eq!(episode_of("Dark S01E02"), Some(("Dark".into(), 1, 2)));
        assert_eq!(episode_of("PT: Dark - S2 E10"), Some(("PT: Dark".into(), 2, 10)));
        assert_eq!(episode_of("Friends 3x07"), Some(("Friends".into(), 3, 7)));
        assert_eq!(episode_of("Sport TV 1"), None);
        assert_eq!(episode_of("SIC Mulher"), None);
        assert_eq!(episode_suffix("Dark S01E02 - The Lies"), Some("The Lies"));
        assert_eq!(episode_suffix("Dark S01E02"), None);
    }

    #[test]
    fn m3u_split() {
        let mut list = vec![
            ch("RTP 1", "http://x/live/u/p/1.ts", "PT"),
            ch("Heat (1995)", "http://x/movie/u/p/5.mp4", "Action"),
            ch("Dark S01E02", "http://x/series/u/p/9.mkv", "Drama"),
            ch("Dark S01E01", "http://x/series/u/p/8.mkv", "Drama"),
            ch("Clip", "http://x/clip.mp4", ""),
        ];
        let (movies, series) = split_m3u(&mut list);
        assert_eq!(list.len(), 1);
        assert_eq!(movies.titles.len(), 2);
        assert_eq!(movies.titles[0].year, 1995);
        assert_eq!(movies.categories, vec!["Action".to_string(), "Other".to_string()]);
        assert_eq!(category_name("Movies | Drama"), "Drama");
        assert_eq!(category_name("VOD: Kids"), "Kids");
        assert_eq!(category_name("Moviestar"), "Moviestar");
        assert_eq!(series.titles.len(), 1);
        let eps: Vec<u32> = series.titles[0].episodes.iter().map(|e| e.number).collect();
        assert_eq!(eps, vec![1, 2]);
    }

    #[test]
    fn xtream_catalogue() {
        let cats: Vec<RawCategory> = serde_json::from_str(r#"[{"category_id":"3","category_name":"Action"}]"#).unwrap();
        let raw: Vec<RawTitle> = serde_json::from_str(
            r#"[{"stream_id":"11","name":"Heat (1995)","stream_icon":"http://i/1.jpg","rating":"7.9","added":"1700000000","category_id":"3","container_extension":"mkv"},
                {"stream_id":12,"name":"Ronin","rating":null,"category_id":"99"}]"#,
        )
        .unwrap();
        let c = build_catalogue(Kind::Movies, cats, raw);
        assert_eq!(c.titles.len(), 2);
        assert_eq!(c.titles[0].id, 11);
        assert_eq!(c.titles[0].year, 1995);
        assert_eq!(c.titles[0].ext, "mkv");
        assert_eq!(c.titles[1].category, 1);
        assert_eq!(c.filter(None, "", true), vec![0, 1]);
        assert_eq!(c.filter(Some(0), "he", false), vec![0]);
    }
}
