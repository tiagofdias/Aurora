//! Extended M3U parser (`#EXTM3U` / `#EXTINF` with tvg-* attributes).

use super::{Channel, StreamHeaders};

pub fn parse(text: &str) -> Vec<Channel> {
    let mut out = Vec::new();
    let mut pending: Option<Channel> = None;
    let mut group_hint = String::new();
    // Headers and DRM tags may sit before or after #EXTINF, always before the URL.
    let mut headers = StreamHeaders::default();
    let mut drm = false;
    // Playlist-wide headers from the #EXTM3U line.
    let mut base = StreamHeaders::default();

    for raw in text.lines() {
        let line = raw.trim().trim_start_matches('\u{feff}');
        if line.is_empty() {
            continue;
        }
        if let Some(rest) = line.strip_prefix("#EXTM3U") {
            for (key, value) in attributes(rest) {
                header_attribute(&mut base, &key, &value);
            }
            continue;
        }
        if let Some(rest) = line.strip_prefix("#EXTINF:") {
            let (ch, h) = parse_extinf(rest);
            headers.inherit(&h);
            pending = Some(ch);
            continue;
        }
        if let Some(rest) = line.strip_prefix("#EXTGRP:") {
            group_hint = rest.trim().to_string();
            continue;
        }
        if let Some(rest) = line.strip_prefix("#EXTVLCOPT:") {
            // e.g. http-user-agent=..., http-referrer=..., http-origin=...
            if let Some((k, v)) = rest.split_once('=') {
                let k = k.trim().to_ascii_lowercase();
                if k.starts_with("http-") {
                    headers.set(&k, v);
                }
            }
            continue;
        }
        if let Some(rest) = line.strip_prefix("#EXTHTTP:") {
            // A JSON object of headers: {"cookie":"...","User-Agent":"..."}
            if let Ok(serde_json::Value::Object(map)) = serde_json::from_str::<serde_json::Value>(rest.trim()) {
                for (k, v) in map {
                    if let Some(v) = v.as_str() {
                        headers.set(&k, v);
                    }
                }
            }
            continue;
        }
        if let Some(rest) = line.strip_prefix("#KODIPROP:") {
            if let Some((k, v)) = rest.split_once('=') {
                let k = k.trim().to_ascii_lowercase();
                match k.as_str() {
                    "inputstream.adaptive.stream_headers" | "inputstream.adaptive.manifest_headers" => {
                        query_headers(&mut headers, v)
                    }
                    "inputstream.adaptive.license_type"
                    | "inputstream.adaptive.license_key"
                    | "inputstream.adaptive.drm"
                    | "inputstream.adaptive.drm_legacy" => drm = true,
                    _ => {}
                }
            }
            continue;
        }
        if line.starts_with('#') {
            continue;
        }
        // A stream URL, possibly followed by "|User-Agent=...&Referer=...".
        let mut ch = pending.take().unwrap_or_else(|| Channel { name: line.to_string(), ..Default::default() });
        if ch.group.is_empty() && !group_hint.is_empty() {
            ch.group = group_hint.clone();
        }
        let (url, suffix) = line.split_once('|').unwrap_or((line, ""));
        ch.url = url.trim().to_string();
        query_headers(&mut headers, suffix);
        headers.inherit(&base);
        ch.headers = std::mem::take(&mut headers);
        ch.drm = std::mem::take(&mut drm);
        if ch.name.is_empty() {
            ch.name = ch.url.rsplit('/').next().unwrap_or("Channel").to_string();
        }
        out.push(ch);
    }
    out
}

/// Header-like attributes on #EXTM3U / #EXTINF lines.
fn header_attribute(h: &mut StreamHeaders, key: &str, value: &str) {
    match key.to_ascii_lowercase().as_str() {
        "user-agent" | "http-user-agent" | "tvg-user-agent" => h.set("user-agent", value),
        "referer" | "referrer" | "http-referer" | "http-referrer" => h.set("referer", value),
        "http-origin" | "origin" => h.set("origin", value),
        _ => {}
    }
}

/// Parses "User-Agent=x&Referer=y" (values may be percent-encoded).
fn query_headers(h: &mut StreamHeaders, s: &str) {
    for pair in s.trim().split('&') {
        if let Some((k, v)) = pair.split_once('=') {
            h.set(&percent_decode(k), &percent_decode(v));
        }
    }
}

fn percent_decode(s: &str) -> String {
    let b = s.as_bytes();
    let mut out = Vec::with_capacity(b.len());
    let mut i = 0;
    while i < b.len() {
        if b[i] == b'%' && i + 2 < b.len() && s.is_char_boundary(i + 3) {
            if let Ok(v) = u8::from_str_radix(&s[i + 1..i + 3], 16) {
                out.push(v);
                i += 3;
                continue;
            }
        }
        out.push(b[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

fn parse_extinf(rest: &str) -> (Channel, StreamHeaders) {
    let mut ch = Channel::default();
    let mut headers = StreamHeaders::default();
    // Split attributes from the display name at the first comma outside quotes.
    let mut in_quotes = false;
    let mut split = None;
    for (i, c) in rest.char_indices() {
        match c {
            '"' => in_quotes = !in_quotes,
            ',' if !in_quotes => {
                split = Some(i);
                break;
            }
            _ => {}
        }
    }
    let (attrs, name) = match split {
        Some(i) => (&rest[..i], rest[i + 1..].trim()),
        None => (rest, ""),
    };
    let mut tvg_name = String::new();
    for (key, value) in attributes(attrs) {
        match key.to_ascii_lowercase().as_str() {
            "tvg-id" => ch.tvg_id = value,
            "tvg-name" => tvg_name = value,
            "tvg-logo" | "logo" => ch.logo = value,
            "group-title" => ch.group = value,
            "tvg-chno" | "channel-number" => ch.number = value.trim().parse().unwrap_or(0),
            k => header_attribute(&mut headers, k, &value),
        }
    }
    ch.name = if !name.is_empty() { name.to_string() } else { tvg_name };
    (ch, headers)
}

/// Yields `key="value"` pairs (quotes optional).
fn attributes(s: &str) -> impl Iterator<Item = (String, String)> + '_ {
    let bytes = s.as_bytes();
    let mut i = 0;
    std::iter::from_fn(move || {
        loop {
            while i < bytes.len() && bytes[i].is_ascii_whitespace() {
                i += 1;
            }
            if i >= bytes.len() {
                return None;
            }
            let key_start = i;
            while i < bytes.len() && bytes[i] != b'=' && !bytes[i].is_ascii_whitespace() {
                i += 1;
            }
            let key = &s[key_start..i];
            if i >= bytes.len() || bytes[i] != b'=' {
                // A bare token such as the duration "-1": skip it.
                continue;
            }
            i += 1;
            let value = if i < bytes.len() && bytes[i] == b'"' {
                i += 1;
                let start = i;
                while i < bytes.len() && bytes[i] != b'"' {
                    i += 1;
                }
                let v = &s[start..i];
                i = (i + 1).min(bytes.len());
                v
            } else {
                let start = i;
                while i < bytes.len() && !bytes[i].is_ascii_whitespace() {
                    i += 1;
                }
                &s[start..i]
            };
            return Some((key.to_string(), value.trim().to_string()));
        }
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_attributes_and_names() {
        let text = "#EXTM3U url-tvg=\"http://x/epg.xml\"\n\
            #EXTINF:-1 tvg-id=\"bbc1.uk\" tvg-name=\"BBC One\" tvg-logo=\"http://x/bbc.png\" group-title=\"UK, News\",BBC One HD\n\
            http://x/1.ts|User-Agent=foo\n\
            #EXTINF:0,Plain\n\
            #EXTGRP:Movies\n\
            http://x/2.m3u8\n\
            http://x/3.ts\n";
        let ch = parse(text);
        assert_eq!(ch.len(), 3);
        assert_eq!(ch[0].name, "BBC One HD");
        assert_eq!(ch[0].tvg_id, "bbc1.uk");
        assert_eq!(ch[0].logo, "http://x/bbc.png");
        assert_eq!(ch[0].group, "UK, News");
        assert_eq!(ch[0].url, "http://x/1.ts");
        assert_eq!(ch[1].name, "Plain");
        assert_eq!(ch[1].group, "Movies");
        assert_eq!(ch[2].name, "http://x/3.ts");
    }

    #[test]
    fn reads_stream_headers_and_drm_tags() {
        let text = "#EXTM3U user-agent=\"Base/1.0\"\n\
            #EXTINF:-1 tvg-id=\"a\",A\n\
            #EXTVLCOPT:http-user-agent=\"Mozilla/5.0 (X11)\"\n\
            #EXTVLCOPT:http-origin=https://www.rtp.pt\n\
            #EXTVLCOPT:http-referrer=https://www.rtp.pt/play/\n\
            https://x/a.mpd\n\
            #EXTINF:-1,B\n\
            #KODIPROP:inputstream.adaptive.drm_legacy=org.w3.clearkey|k:v\n\
            https://x/b.mpd\n\
            #EXTINF:-1,C\n\
            #EXTHTTP:{\"cookie\":\"s=1\"}\n\
            https://x/c.m3u8|Referer=https%3A%2F%2Fsite%2F&User-Agent=Kodi\n";
        let ch = parse(text);
        assert_eq!(ch[0].headers.user_agent, "Mozilla/5.0 (X11)");
        assert_eq!(ch[0].headers.referrer, "https://www.rtp.pt/play/");
        assert_eq!(ch[0].headers.extra, vec![("Origin".to_string(), "https://www.rtp.pt".to_string())]);
        assert!(!ch[0].drm);
        assert!(ch[1].drm);
        assert_eq!(ch[1].headers.user_agent, "Base/1.0");
        assert_eq!(ch[2].url, "https://x/c.m3u8");
        assert_eq!(ch[2].headers.referrer, "https://site/");
        assert_eq!(ch[2].headers.user_agent, "Kodi");
        assert_eq!(ch[2].headers.extra, vec![("Cookie".to_string(), "s=1".to_string())]);
    }

    #[test]
    fn falls_back_to_tvg_name() {
        let ch = parse("#EXTINF:-1 tvg-name=\"Only Attr\",\nhttp://a/b\n");
        assert_eq!(ch[0].name, "Only Attr");
    }
}
