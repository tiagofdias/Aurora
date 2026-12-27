//! Spots the same channel listed several times ("Sport 1", "Sport 1 HD",
//! "Sport 1 4K", "Sport 1 ᴿᴬᵂ") so the list can show it once.

/// Superscript and small-capital letters providers use for tags, mapped to
/// plain letters: "ᴿᴬᵂ ⁶⁰ᶠᵖˢ" reads as "RAW 60fps".
fn plain(c: char) -> Option<char> {
    Some(match c {
        'ᴬ' | 'ᵃ' | 'ᴀ' => 'a',
        'ᴮ' | 'ᵇ' | 'ʙ' => 'b',
        'ᶜ' | 'ᴄ' => 'c',
        'ᴰ' | 'ᵈ' | 'ᴅ' => 'd',
        'ᴱ' | 'ᵉ' | 'ᴇ' => 'e',
        'ᶠ' | 'ꜰ' => 'f',
        'ᴳ' | 'ᵍ' | 'ɢ' => 'g',
        'ᴴ' | 'ʰ' | 'ʜ' => 'h',
        'ᴵ' | 'ⁱ' | 'ɪ' => 'i',
        'ᴶ' | 'ʲ' | 'ᴊ' => 'j',
        'ᴷ' | 'ᵏ' | 'ᴋ' => 'k',
        'ᴸ' | 'ˡ' | 'ʟ' => 'l',
        'ᴹ' | 'ᵐ' | 'ᴍ' => 'm',
        'ᴺ' | 'ⁿ' | 'ɴ' => 'n',
        'ᴼ' | 'ᵒ' | 'ᴏ' => 'o',
        'ᴾ' | 'ᵖ' | 'ᴘ' => 'p',
        'ᴿ' | 'ʳ' | 'ʀ' => 'r',
        'ˢ' | 'ꜱ' => 's',
        'ᵀ' | 'ᵗ' | 'ᴛ' => 't',
        'ᵁ' | 'ᵘ' | 'ᴜ' => 'u',
        'ⱽ' | 'ᵛ' | 'ᴠ' => 'v',
        'ᵂ' | 'ʷ' | 'ᴡ' => 'w',
        'ˣ' => 'x',
        'ʸ' | 'ʏ' => 'y',
        'ᶻ' | 'ᴢ' => 'z',
        '⁰' => '0',
        '¹' => '1',
        '²' => '2',
        '³' => '3',
        '⁴' => '4',
        '⁵' => '5',
        '⁶' => '6',
        '⁷' => '7',
        '⁸' => '8',
        '⁹' => '9',
        '⁺' => '+',
        _ => return None,
    })
}

fn is_fancy(c: char) -> bool {
    plain(c).is_some()
}

/// What a quality tag says about the picture height, 0 when it says
/// nothing about it ("raw", "60fps"). None when the word isn't a tag.
fn tag_height(word: &str) -> Option<u16> {
    Some(match word {
        "4k" | "uhd" | "2160p" | "2160" | "8k" | "3840p" | "3840" | "4320p" | "ultra" => 2160,
        "fhd" | "1080p" | "1080" | "1080i" => 1080,
        "hd" | "720p" | "720" | "hdtv" => 720,
        "sd" | "576p" | "576" | "480p" | "480" => 480,
        "low" | "lq" | "mobile" | "360p" | "360" => 360,
        "raw" | "hq" | "hevc" | "h265" | "h264" | "265" | "264" | "fps" | "60fps" | "50fps" | "30fps" | "25fps" | "hdr" | "backup"
        | "bk" | "alt" | "vip" | "multi" | "audio" | "orig" | "original" | "direct" | "source" | "src" | "x265" => 0,
        _ => {
            // "60fps", "50fps"...
            if let Some(n) = word.strip_suffix("fps") {
                if n.chars().all(|c| c.is_ascii_digit()) {
                    return Some(0);
                }
            }
            return None;
        }
    })
}

/// Words of a name: plain letters, lower case, split on anything that isn't
/// a letter, digit, "+" or "&". Fancy-letter runs are kept apart from plain
/// text so "SPORTᴿᴬᵂ" splits into "sport" and "raw".
fn words(name: &str) -> Vec<String> {
    words_marked(name).into_iter().map(|(w, _)| w).collect()
}

/// Like `words`, telling which words were written in small superscript
/// letters ("ᴿᴬᵂ", "ᴱᴼᴺ", "³⁸⁴⁰ᴾ"). Providers only use those for tags.
fn words_marked(name: &str) -> Vec<(String, bool)> {
    let mut out = Vec::new();
    let mut cur = String::new();
    let mut cur_fancy = false;
    for c in name.chars() {
        let fancy = is_fancy(c);
        let c2 = plain(c).unwrap_or(c);
        let keep = c2.is_alphanumeric() || c2 == '+' || c2 == '&';
        // "+" is a word of its own: "TV+" and "TV +" are the same name.
        if (c2 == '+') != cur.ends_with('+') && !cur.is_empty() {
            out.push((std::mem::take(&mut cur), cur_fancy));
        }
        if !keep || (fancy != cur_fancy && !cur.is_empty()) {
            if !cur.is_empty() {
                out.push((std::mem::take(&mut cur), cur_fancy));
            }
        }
        if keep {
            cur.extend(c2.to_lowercase());
            cur_fancy = fancy;
        }
    }
    if !cur.is_empty() {
        out.push((cur, cur_fancy));
    }
    out
}

/// The part of a channel name that identifies the channel, and the picture
/// height its tags promise (0 if they promise none).
///
/// `region` is the region prefix already read from the name or its group;
/// the prefix itself is dropped from the key.
/// Short labels providers put before a channel name to say which feed or
/// package it comes from ("MEO: ", "VO: ", "VIP| ", "PLAY+: "). They say
/// nothing about which channel it is, so families ignore them. A country code
/// for another country is kept, so "US: FOX" never joins "PT: FOX".
fn strip_labels<'a>(mut name: &'a str, region: &str, height: &mut u16) -> &'a str {
    for _ in 0..3 {
        let t = name.trim_start();
        let Some(end) = t.find([':', '|']) else { break };
        let label = t[..end].trim();
        let ok = !label.is_empty()
            && label.chars().count() <= 6
            && label.chars().all(|c| c.is_ascii_uppercase() || c.is_ascii_digit() || c == '+' || c == '&')
            && !t[end + 1..].trim().is_empty();
        if !ok {
            break;
        }
        if let Some(p) = crate::countries::prefix_of(&format!("{label}:")) {
            if !p.guess && p.code != region {
                break;
            }
        }
        if let Some(h) = tag_height(&label.to_ascii_lowercase()) {
            *height = (*height).max(h);
        }
        name = &t[end + 1..];
    }
    name
}

fn fold_accent(c: char) -> char {
    match c {
        'à' | 'á' | 'â' | 'ã' | 'ä' | 'å' => 'a',
        'ç' => 'c',
        'è' | 'é' | 'ê' | 'ë' => 'e',
        'ì' | 'í' | 'î' | 'ï' => 'i',
        'ñ' => 'n',
        'ò' | 'ó' | 'ô' | 'õ' | 'ö' => 'o',
        'ù' | 'ú' | 'û' | 'ü' => 'u',
        'ý' | 'ÿ' => 'y',
        _ => c,
    }
}

pub fn identity(name: &str, region: &str) -> (String, u16) {
    let mut height = 0u16;
    let name = strip_labels(name, region, &mut height);
    let mut ws = words_marked(name);
    // Drop a leading region prefix ("pt", "uk", "pti").
    if let Some((first, _)) = ws.first() {
        if crate::countries::prefix_of(&first.to_ascii_uppercase()).is_some_and(|p| p.code == region) {
            ws.remove(0);
        }
    }
    let mut kept: Vec<String> = Vec::with_capacity(ws.len());
    for (w, fancy) in ws {
        if w == "&" {
            continue;
        }
        match tag_height(&w) {
            Some(h) => height = height.max(h),
            // Superscript words are always tags (feed names like ᴱᴼᴺ, ˢᵃᵗ).
            None if fancy => {}
            None => kept.push(w),
        }
    }
    // "Canal 11" is "11"; "Channel 5" is "5" (but a lone "Canal" stays).
    if kept.len() > 1 && matches!(kept[0].as_str(), "canal" | "channel" | "kanal" | "chaine") {
        kept.remove(0);
    }
    if kept.is_empty() {
        // The whole name was tags ("HD"): don't merge it with anything.
        return (format!("{region}:{}", name.to_lowercase()), height);
    }
    // Spacing and accents vary between copies ("CM TV" / "CMTV", "RTP
    // MEMÓRIA" / "RTP MEMORIA"), and some channels go by two names.
    let joined: String = kept.concat().chars().map(fold_accent).collect();
    let joined = match joined.as_str() {
        // Benfica TV is one channel, however a copy is numbered.
        "btv" | "benficatv1" => "benficatv".to_string(),
        _ => joined,
    };
    (format!("{region}:{joined}"), height)
}

/// Rows like "####### SKY SPORTS #######" that providers put in lists as
/// headings; they are not channels.
pub fn is_separator(name: &str) -> bool {
    let t = name.trim();
    let marks = t.chars().filter(|c| matches!(c, '#' | '=' | '-' | '*' | '~' | '_' | '•' | '★' | '▬' | '━')).count();
    t.starts_with("###") || t.starts_with("===") || t.starts_with("---") || t.starts_with("***") || (t.chars().count() > 0 && marks * 3 >= t.chars().count())
}

/// Event slots the provider fills only while a match is on ("NO EVENT
/// STREAMING - | SE: MAX PPV 4"). The provider renames the slot when an event
/// starts, so the name alone says it has nothing to play right now.
pub fn is_placeholder(name: &str) -> bool {
    let l = name.to_ascii_lowercase();
    ["no event streaming", "no event live", "no live event", "no events now", "event offline"].iter().any(|p| l.contains(p))
}

/// The name to show: no quality tags, and no feed or country label in
/// front ("VO: RTP 1" shows as "RTP 1").
pub fn short_name(name: &str, merged: bool) -> String {
    let base = if merged { display_name(name) } else { name.trim().to_string() };
    let mut s = base.as_str();
    for _ in 0..3 {
        let t = s.trim_start();
        let Some(end) = t.find([':', '|']) else { break };
        let label = t[..end].trim();
        let rest = t[end + 1..].trim();
        let is_label = !label.is_empty()
            && label.chars().count() <= 6
            && label.chars().all(|c| c.is_ascii_uppercase() || c.is_ascii_digit() || c == '+' || c == '&');
        if !is_label || rest.is_empty() {
            break;
        }
        s = rest;
    }
    s.trim().to_string()
}

/// The name without quality tags, as written: "PT: SPORT TV 1 4K ᴿᴬᵂ" shows
/// as "PT: SPORT TV 1".
pub fn display_name(name: &str) -> String {
    let mut out: Vec<String> = Vec::new();
    for raw in name.split_whitespace() {
        // Strip fancy runs glued to a word ("SPORTᴿᴬᵂ").
        let plain_part: String = raw.chars().filter(|c| !is_fancy(*c)).collect();
        let had_fancy = plain_part.len() != raw.len();
        let ws = words(raw);
        let all_tags = !ws.is_empty() && ws.iter().all(|w| tag_height(w).is_some());
        if all_tags {
            continue;
        }
        let trimmed = plain_part.trim_matches(|c: char| c == '(' || c == ')' || c == '[' || c == ']');
        let w = if had_fancy { plain_part.as_str() } else { raw };
        // Drop bracketed tags like "(HD)" or "[4K]".
        if trimmed != plain_part && words(trimmed).iter().all(|w| tag_height(w).is_some()) {
            continue;
        }
        if !w.is_empty() {
            out.push(w.to_string());
        }
    }
    // Separators left dangling at the end ("SPORT TV 1 |").
    while out.last().is_some_and(|w| w.chars().all(|c| !c.is_alphanumeric() && c != '+')) {
        out.pop();
    }
    if out.is_empty() {
        name.trim().to_string()
    } else {
        out.join(" ")
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn same_channel() {
        let a = identity("PT: SPORT TV 1", "PT");
        let b = identity("PT: SPORT TV 1 4K", "PT");
        let c = identity("PT: SPORT TV 1 HD", "PT");
        let d = identity("PT: SPORT TV 1 ᴿᴬᵂ ⁶⁰ᶠᵖˢ", "PT");
        let e = identity("PT: SPORT TV 1 Low", "PT");
        let f = identity("PT: SPORT TV 1 (FHD)", "PT");
        assert_eq!(a.0, "PT:sporttv1");
        for x in [&b, &c, &d, &e, &f] {
            assert_eq!(x.0, a.0);
        }
        assert_eq!((a.1, b.1, c.1, d.1, e.1, f.1), (0, 2160, 720, 0, 360, 1080));
        assert_ne!(identity("PT: SPORT TV 2", "PT").0, a.0);
        assert_ne!(identity("PT: SPORT TV +", "PT").0, a.0);
        assert_ne!(identity("UK: Sport 1", "GB").0, identity("DE: Sport 1", "DE").0);
        assert_eq!(identity("SPORTᴿᴬᵂ", "").0, ":sport");
        let nova = identity("GR: NOVA SPORTS 1 ᴴᴰ ◉", "GR");
        assert_eq!(identity("GR: NOVA SPORTS 1 ᴿᴬᵂ ᴱᴼᴺ", "GR").0, nova.0);
        assert_eq!(identity("GR: NOVA SPORTS 1 ᴿᴬᵂ ˢᵃᵗ", "GR").0, nova.0);
        let e = identity("UK: BBC EVENTS 1 ᵁᴴᴰ ³⁸⁴⁰ᴾ", "GB");
        assert_eq!(e, (identity("UK: BBC EVENTS 1 ᴿᴬᵂ", "GB").0, 2160));
        assert_eq!(identity("SE: V Sport 1 ᴴᴰ ◉ *MULTI* ⁵⁰ᶠᵖˢ", "SE").0, identity("SE: V SPORT 1 ᴴᴰ ⁵⁰ ᶠᵖˢ ⱽᴵᴾ", "SE").0);
        assert_eq!(identity("PT: Canal 11", "PT").0, identity("VO: 11", "PT").0);
        assert_eq!(identity("MEO: RTP AÇORES ᴿᴬᵂ", "PT").0, identity("VO: RTP ACORES ᴴᴰ", "PT").0);
        assert_eq!(identity("VO: CM TV ᴴᴰ", "PT").0, identity("PT: CMTV 4K", "PT").0);
        assert_eq!(identity("MEO: BTV ᴿᴬᵂ", "PT").0, identity("VIP: BENFICA TV ᴴᴰ", "PT").0);
        // Feed labels from the provider don't split a channel.
        assert_eq!(identity("MEO: SPORT TV 1 ᴿᴬᵂ", "PT").0, a.0);
        assert_eq!(identity("VIP: SPORT TV 1 ᴴᴰ", "PT").0, a.0);
        assert_eq!(identity("VO | PT: SPORT TV 1", "PT").0, a.0);
        assert_eq!(identity("4K: SPORT TV 1", "PT"), (a.0.clone(), 2160));
        assert_eq!(identity("PLAY+: SPORT TV 1", "PT").0, a.0);
        // Another country's code is not a feed label.
        assert_ne!(identity("US: SPORT TV 1", "PT").0, a.0);
        // A name written in mixed case keeps its colon part.
        assert_ne!(identity("Csi: Miami", "US").0, identity("Miami", "US").0);
        assert_eq!(identity("NL: ZIGGO SPORT 6 ᴿᴬᵂ ◉", "NL").0, identity("NL: ZIGGO SPORT 6 ᵁᴸᵀᴿᴬ ᴿᴬᵂ", "NL").0);
    }

    #[test]
    fn placeholders() {
        assert!(is_placeholder("- NO EVENT STREAMING - | 8K EXCLUSIVE | SE: MAX PPV 4"));
        assert!(is_placeholder("NO EVENT STREAMING NOW - | 8K EXCLUSIVE | US: DAZN PPV 1"));
        assert!(!is_placeholder("US: ESPN+ PPV 1 | UFC 310"));
    }

    #[test]
    fn short_names() {
        assert_eq!(short_name("VO: RTP 1 ᴴᴰ", true), "RTP 1");
        assert_eq!(short_name("MEO: SIC NOTÍCIAS ᴿᴬᵂ", true), "SIC NOTÍCIAS");
        assert_eq!(short_name("AT&T: 4UV", true), "4UV");
        assert_eq!(short_name("VO | PT: SPORT TV 1", true), "SPORT TV 1");
        assert_eq!(short_name("Csi: Miami", true), "Csi: Miami");
        assert_eq!(short_name("PT: Canal 11 4K", false), "Canal 11 4K");
        assert_eq!(identity("PT: BENFICA TV 1", "PT").0, identity("BENFICA TV", "PT").0);
    }

    #[test]
    fn display() {
        assert_eq!(display_name("PT: SPORT TV 1 4K"), "PT: SPORT TV 1");
        assert_eq!(display_name("PT: SPORT TV 1 ᴿᴬᵂ ⁶⁰ᶠᵖˢ"), "PT: SPORT TV 1");
        assert_eq!(display_name("BBC One (HD)"), "BBC One");
        assert_eq!(display_name("SPORT TV +"), "SPORT TV +");
        assert_eq!(display_name("HD"), "HD");
        assert_eq!(display_name("Canal 60 | HD"), "Canal 60");
    }
}
