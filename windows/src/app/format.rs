//! Small text helpers for what the interface shows.

use crate::playlist::{self, xtream};

/// Server addresses typed by the user, separated by commas, spaces or
/// lines, reduced to "scheme://host:port".
pub(super) fn parse_addresses(text: &str) -> Vec<String> {
    let mut out: Vec<String> = Vec::new();
    for part in text.split(|c: char| c == ',' || c == ';' || c.is_whitespace()) {
        let part = part.trim();
        if part.is_empty() {
            continue;
        }
        if let Some(o) = playlist::origin_of(&xtream::normalize_server(part)) {
            if o.len() > "http://".len() + 2 && !out.contains(&o) {
                out.push(o);
            }
        }
    }
    out
}

/// A check error without the OS error code and final full stop.
pub(super) fn short_error(e: &str) -> String {
    let e = match e.find(" (os error") {
        Some(i) => &e[..i],
        None => e,
    };
    e.trim_end_matches('.').to_string()
}

/// "just now", "5 minutes ago", "2 hours ago".
pub(super) fn ago(secs: i64) -> String {
    if secs < 60 {
        "just now".into()
    } else {
        format!("{} ago", span(secs))
    }
}

/// "5 minutes", "2 hours", "3 days".
pub(super) fn span(secs: i64) -> String {
    let (n, unit) = match secs.max(0) {
        s if s < 3600 => ((s / 60).max(1), "minute"),
        s if s < 86_400 => (s / 3600, "hour"),
        s => (s / 86_400, "day"),
    };
    format!("{n} {unit}{}", if n == 1 { "" } else { "s" })
}

pub(super) fn default_name(location: &str) -> String {
    let base = location.trim_end_matches('/').rsplit(['/', '\\']).next().unwrap_or(location);
    let base = base.split('?').next().unwrap_or(base);
    let stem = base.trim_end_matches(".m3u8").trim_end_matches(".m3u");
    if stem.is_empty() || stem.contains("get.php") {
        playlist::host_of(location)
    } else {
        stem.to_string()
    }
}

pub(super) fn resolution(w: i32, h: i32) -> String {
    if w <= 0 || h <= 0 {
        return String::new();
    }
    match h {
        h if h >= 2000 => "4K".into(),
        h if h >= 1400 => "1440p".into(),
        h if h >= 1000 => "1080p".into(),
        h if h >= 700 => "720p".into(),
        h => format!("{h}p"),
    }
}

pub(super) fn codec_label(raw: &str) -> String {
    let first = raw.split([' ', '(']).next().unwrap_or("").to_ascii_lowercase();
    match first.as_str() {
        "" => String::new(),
        "h264" | "avc" | "avc1" => "H.264".into(),
        "hevc" | "h265" => "HEVC".into(),
        "mpeg2video" => "MPEG-2".into(),
        "mpeg4" => "MPEG-4".into(),
        "av1" => "AV1".into(),
        "vp9" => "VP9".into(),
        "aac" => "AAC".into(),
        "ac3" => "AC-3".into(),
        "eac3" => "E-AC-3".into(),
        "mp2" => "MP2".into(),
        "mp3" | "mp3float" => "MP3".into(),
        "opus" => "Opus".into(),
        other => other.to_ascii_uppercase(),
    }
}

pub(super) fn decoder_label(raw: &str) -> String {
    let l = raw.to_ascii_lowercase();
    if l.is_empty() {
        String::new()
    } else if l == "ffmpeg" || l == "software" || l == "no" {
        "software".into()
    } else {
        format!("hardware ({raw})")
    }
}

pub(super) fn time_range(start: i64, end: i64) -> String {
    use chrono::{Local, TimeZone};
    let f = |t: i64| Local.timestamp_opt(t, 0).single().map(|d| d.format("%H:%M").to_string()).unwrap_or_default();
    format!("{} – {}", f(start), f(end))
}

/// "Last minute: 2 stops, 5 s in all, 3% of the picture lost"; empty when
/// nothing went wrong.
pub(super) fn health_detail(r: &crate::health::Report) -> String {
    let mut parts = Vec::new();
    if r.stops > 0 {
        let word = if r.stops == 1 { "stop" } else { "stops" };
        parts.push(format!("{} {word}, {} s in all", r.stops, r.stopped.as_secs_f32().round()));
    }
    let lost = (r.lost * 100.0).round();
    if lost > 0.0 {
        parts.push(format!("{lost}% of the picture lost"));
    }
    if parts.is_empty() { String::new() } else { format!("Last minute: {}", parts.join(", ")) }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn addresses() {
        assert_eq!(
            parse_addresses("http://A.example:8080/, b.example:25461\nhttps://c.example/get.php?x=1;;"),
            vec!["http://a.example:8080", "http://b.example:25461", "https://c.example"]
        );
        assert!(parse_addresses("  , ").is_empty());
        assert_eq!(ago(30), "just now");
        assert_eq!(short_error("Couldn't reach h: Connection refused (os error 111)."), "Couldn't reach h: Connection refused");
        assert_eq!(span(3 * 3600 + 5), "3 hours");
        assert_eq!(span(86_400), "1 day");
    }

    #[test]
    fn labels() {
        assert_eq!(resolution(1920, 1080), "1080p");
        assert_eq!(codec_label("h264 (H.264 / AVC)"), "H.264");
        assert_eq!(decoder_label("d3d11va"), "hardware (d3d11va)");
        assert_eq!(default_name("http://x.y/lists/sports.m3u?token=1"), "sports");
        assert_eq!(default_name("http://x.y/get.php?username=a"), "x.y");
    }
}
