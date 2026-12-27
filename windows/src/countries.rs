//! Country (or region) of a category or channel, read from the prefix IPTV
//! providers put in front of names: "PT: Sport TV", "UK| Sports",
//! "USI AT&T", "|DE| News", "ESP Deportes".

/// Region code to display name. Two-letter codes follow ISO 3166 with the
/// usual IPTV habits on top (UK, AR for Arabic, AF for Africa, EXYU...).
const NAMES: &[(&str, &str)] = &[
    ("AF", "Africa"),
    ("AL", "Albania"),
    ("AR", "Arabic"),
    ("AT", "Austria"),
    ("AU", "Australia"),
    ("AZ", "Azerbaijan"),
    ("BA", "Bosnia"),
    ("BD", "Bangladesh"),
    ("BE", "Belgium"),
    ("BG", "Bulgaria"),
    ("BR", "Brazil"),
    ("CA", "Canada"),
    ("CH", "Switzerland"),
    ("CL", "Chile"),
    ("CN", "China"),
    ("CO", "Colombia"),
    ("CY", "Cyprus"),
    ("CZ", "Czechia"),
    ("DE", "Germany"),
    ("DK", "Denmark"),
    ("EE", "Estonia"),
    ("EG", "Egypt"),
    ("ES", "Spain"),
    ("EXYU", "Ex-Yugoslavia"),
    ("FI", "Finland"),
    ("FR", "France"),
    ("GB", "United Kingdom"),
    ("GR", "Greece"),
    ("HK", "Hong Kong"),
    ("HR", "Croatia"),
    ("HU", "Hungary"),
    ("ID", "Indonesia"),
    ("IE", "Ireland"),
    ("IL", "Israel"),
    ("IN", "India"),
    ("IQ", "Iraq"),
    ("IR", "Iran"),
    ("IS", "Iceland"),
    ("IT", "Italy"),
    ("JP", "Japan"),
    ("KR", "South Korea"),
    ("KU", "Kurdistan"),
    ("LAT", "Latin America"),
    ("LB", "Lebanon"),
    ("LT", "Lithuania"),
    ("LU", "Luxembourg"),
    ("LV", "Latvia"),
    ("MA", "Morocco"),
    ("MK", "North Macedonia"),
    ("MT", "Malta"),
    ("MX", "Mexico"),
    ("MY", "Malaysia"),
    ("NL", "Netherlands"),
    ("NO", "Norway"),
    ("NZ", "New Zealand"),
    ("PE", "Peru"),
    ("PH", "Philippines"),
    ("PK", "Pakistan"),
    ("PL", "Poland"),
    ("PT", "Portugal"),
    ("RO", "Romania"),
    ("RS", "Serbia"),
    ("RU", "Russia"),
    ("SA", "Saudi Arabia"),
    ("SE", "Sweden"),
    ("SG", "Singapore"),
    ("SI", "Slovenia"),
    ("SK", "Slovakia"),
    ("TH", "Thailand"),
    ("TN", "Tunisia"),
    ("TR", "Turkey"),
    ("TW", "Taiwan"),
    ("UA", "Ukraine"),
    ("US", "United States"),
    ("VE", "Venezuela"),
    ("VN", "Vietnam"),
    ("ZA", "South Africa"),
];

/// Three-letter (and longer) spellings providers use.
const ALIASES: &[(&str, &str)] = &[
    ("UK", "GB"),
    ("ENG", "GB"),
    ("GBR", "GB"),
    ("USA", "US"),
    ("CAN", "CA"),
    ("POR", "PT"),
    ("PRT", "PT"),
    ("ESP", "ES"),
    ("SPA", "ES"),
    ("FRA", "FR"),
    ("GER", "DE"),
    ("DEU", "DE"),
    ("ITA", "IT"),
    ("NED", "NL"),
    ("NLD", "NL"),
    ("BEL", "BE"),
    ("BRA", "BR"),
    ("ARG", "AR"),
    ("MEX", "MX"),
    ("TUR", "TR"),
    ("POL", "PL"),
    ("ROM", "RO"),
    ("ROU", "RO"),
    ("SWE", "SE"),
    ("NOR", "NO"),
    ("DEN", "DK"),
    ("DNK", "DK"),
    ("FIN", "FI"),
    ("GRE", "GR"),
    ("GRC", "GR"),
    ("RUS", "RU"),
    ("UKR", "UA"),
    ("IND", "IN"),
    ("PAK", "PK"),
    ("ARA", "AR"),
    ("ARAB", "AR"),
    ("AFR", "AF"),
    ("LATAM", "LAT"),
    ("LATINO", "LAT"),
    ("LATIN", "LAT"),
    ("EX-YU", "EXYU"),
    ("YU", "EXYU"),
    ("ALB", "AL"),
    ("BUL", "BG"),
    ("CZE", "CZ"),
    ("HUN", "HU"),
    ("CRO", "HR"),
    ("SRB", "RS"),
    ("IRL", "IE"),
    ("AUS", "AU"),
    ("SUI", "CH"),
    ("CHE", "CH"),
    ("AUT", "AT"),
];

/// The code for a prefix token, and whether the match is a guess (a
/// three-letter token read as country + provider letter, like "PTI").
fn canonical(token: &str) -> Option<(&'static str, bool)> {
    let up = token.to_ascii_uppercase();
    if let Some((_, to)) = ALIASES.iter().find(|(a, _)| *a == up) {
        return Some((to, false));
    }
    if let Some((code, _)) = NAMES.iter().find(|(c, _)| *c == up) {
        return Some((code, false));
    }
    // "PTI", "USI", "PTV": a country code with a provider letter after it.
    if up.len() == 3 {
        if let Some((code, _)) = NAMES.iter().find(|(c, _)| c.len() == 2 && up.starts_with(c)) {
            return Some((code, true));
        }
    }
    None
}

/// The region code a name starts with, if it starts with one.
pub fn code_of(name: &str) -> Option<&'static str> {
    prefix_of(name).filter(|p| !p.guess).map(|p| p.code)
}

pub struct Prefix {
    pub code: &'static str,
    /// The token as written ("PTI").
    pub token: String,
    /// True when the code is a guess that needs backing up by other names
    /// with the same token ("CNN" alone must not become China).
    pub guess: bool,
}

pub fn prefix_of(name: &str) -> Option<Prefix> {
    let s = name.trim().trim_start_matches(['|', '[', '(', '#', '★', ' ']);
    let end = s.find(|c: char| !(c.is_ascii_alphabetic() || c == '-')).unwrap_or(s.len());
    let (token, rest) = s.split_at(end);
    if !(2..=6).contains(&token.len()) {
        return None;
    }
    // A prefix is written in capitals and followed by a separator: "PT:",
    // "UK |", "USI AT&T". "News" or "Sports" are not prefixes.
    if token.chars().any(|c| c.is_ascii_lowercase()) {
        return None;
    }
    let next = rest.chars().next();
    if !matches!(next, None | Some(' ' | '|' | ':' | ']' | ')' | '-' | '_' | '.' | '/')) {
        return None;
    }
    canonical(token).map(|(code, guess)| Prefix { code, token: token.to_ascii_uppercase(), guess })
}

pub fn name_of(code: &str) -> &'static str {
    NAMES.iter().find(|(c, _)| *c == code).map(|(_, n)| *n).unwrap_or("Other")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn prefixes() {
        assert_eq!(prefix_of("PTI MEO RAW").map(|p| (p.code, p.guess)), Some(("PT", true)));
        assert_eq!(prefix_of("USI AT&T RAW 60fps").map(|p| p.code), Some("US"));
        assert_eq!(code_of("CNN International"), None);
        assert_eq!(code_of("UK| SPORTS"), Some("GB"));
        assert_eq!(code_of("|DE| Nachrichten"), Some("DE"));
        assert_eq!(code_of("PT: SPORT TV 1"), Some("PT"));
        assert_eq!(code_of("ESP Deportes"), Some("ES"));
        assert_eq!(code_of("EX-YU Sport"), Some("EXYU"));
        assert_eq!(code_of("News"), None);
        assert_eq!(code_of("VIP SPORTS"), None);
        assert_eq!(code_of("4K UHD"), None);
        assert_eq!(code_of("NBA League Pass"), None);
        assert_eq!(name_of("PT"), "Portugal");
    }
}
