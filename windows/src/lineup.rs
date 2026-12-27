//! The usual channel order of a country: free-to-air numbering first, then
//! the big pay channels in the order operators commonly list them. Channels
//! a country's list doesn't name keep the provider's order after these.

/// Country code, then channel names in order. A name matches a channel's
/// family key with spaces removed; `|` separates spellings.
const LINEUPS: &[(&str, &[&str])] = &[
    (
        "PT",
        &[
            "rtp1", "rtp2", "sic", "tvi", "rtp3", "rtpmemoria", "artv|canalparlamento", "rtpmadeira", "rtpacores",
            "sicnoticias", "cnnportugal|tvi24", "cmtv", "portocanal", "rtpinternacional|rtpi", "sicmulher", "sicradical",
            "sick", "tvificcao", "tvireality", "sicinternacional", "11|canal11", "sporttv1", "sporttv2", "sporttv3", "sporttv4",
            "sporttv5", "sporttv6", "sporttv7", "sporttv+|sporttvplus", "sporttvnba", "dazn1|eleven1", "dazn2|eleven2", "dazn3|eleven3",
            "dazn4|eleven4", "dazn5|eleven5", "dazn6|eleven6", "benficatv|btv", "sportingtv", "fctv|portotv", "a bola tv|abolatv",
        ],
    ),
    (
        "GB",
        &[
            "bbcone|bbc1", "bbctwo|bbc2", "itv1|itv", "channel4|4", "channel5|5", "itv2", "bbcthree|bbc3", "bbcfour|bbc4", "itv3",
            "pick", "quest", "e4", "film4", "more4", "itv4", "itvbe", "bbcnews", "skynews", "skysportsmainevent", "skysportspremierleague",
            "skysportsfootball", "skysportscricket", "skysportsgolf", "skysportsf1", "skysportsaction", "skysportsarena", "skysportsnews",
            "tntsports1", "tntsports2", "tntsports3", "tntsports4",
        ],
    ),
    (
        "ES",
        &[
            "la1|tve1", "la2|tve2", "antena3", "cuatro", "telecinco", "lasexta", "teledeporte", "24h|canal24h", "clan", "neox", "nova",
            "fdf", "energy", "divinity", "atreseries", "be mad|bemad", "megA|mega", "dmax", "trece", "paramount network|paramountnetwork",
            "movistarlaliga|laliga", "dazn laliga|daznlaliga", "movistarligadecampeones", "movistardeportes",
        ],
    ),
    (
        "FR",
        &[
            "tf1", "france2", "france3", "canal+|canalplus", "france5", "m6", "arte", "c8", "w9", "tmc", "tfx", "nrj12", "lcp", "france4",
            "bfmtv", "cnews", "cstar", "gulli", "tf1seriesfilms", "lequipe", "6ter", "rmcstory", "rmcdecouverte", "cherie25", "lci",
            "franceinfo", "canal+sport|canalplussport", "beinsports1", "beinsports2", "beinsports3", "rmcsport1", "rmcsport2",
        ],
    ),
    (
        "DE",
        &[
            "daserste|ard", "zdf", "rtl", "sat1", "prosieben|pro7", "vox", "kabeleins|kabel1", "rtlzwei|rtl2", "superrtl", "ntv", "welt",
            "3sat", "arte", "phoenix", "kika", "zdfneo", "one", "tagesschau24", "sixx", "prosiebenmaxx", "nitro", "dmax", "tele5",
            "sport1", "eurosport1", "skysportbundesliga", "skysportnews", "dazn1", "dazn2",
        ],
    ),
    (
        "IT",
        &[
            "rai1", "rai2", "rai3", "rete4", "canale5", "italia1", "la7", "tv8", "nove", "rai4", "iris", "rai5", "raimovie", "raipremium",
            "cielo", "twentyseven|27twentyseven", "tv2000", "la7d", "la5", "realtime", "dmax", "rainews24", "raisport",
            "skysport24", "skysportuno", "skysportcalcio", "dazn1", "dazn2",
        ],
    ),
    (
        "BR",
        &[
            "globo|redeglobo", "sbt", "record|recordtv", "band", "redetv", "tvcultura|cultura", "globonews", "sportv", "sportv2", "sportv3",
            "espn", "espn2", "espn4", "premiere", "cazetv",
        ],
    ),
    (
        "NL",
        &["npo1", "npo2", "npo3", "rtl4", "rtl5", "sbs6", "rtl7", "veronica", "net5", "rtl8", "sbs9", "rtlz", "ziggosport", "espn"],
    ),
    (
        "BE",
        &["een|vrt1", "canvas|vrtcanvas", "vtm", "play4|vier", "play5|vijf", "vtm2", "la une|laune", "tipik", "rtltvi", "plug rtl"],
    ),
];

/// Position of a channel in its country's usual order, if it has one.
/// `key` is the family key without its region ("rtp 1").
pub fn position(code: &str, key: &str) -> Option<usize> {
    let (_, names) = LINEUPS.iter().find(|(c, _)| *c == code)?;
    let compact: String = key.chars().filter(|c| !c.is_whitespace()).collect();
    names.iter().position(|n| n.split('|').any(|alt| alt.replace(' ', "").eq_ignore_ascii_case(&compact)))
}

/// The names a channel goes by in its country ("dazn1", "eleven1"),
/// `key` first. `key` is a compact family key, as in [`position`].
pub fn aliases(code: &str, key: &str) -> Vec<String> {
    let mut names = vec![key.to_string()];
    if let (Some(at), Some((_, lineup))) = (position(code, key), LINEUPS.iter().find(|(c, _)| *c == code)) {
        names.extend(lineup[at].split('|').map(|alt| alt.replace(' ', "")).filter(|alt| alt != key));
    }
    names
}

#[cfg(test)]
mod tests {
    use super::position;

    #[test]
    fn portugal() {
        assert_eq!(position("PT", "rtp 1"), Some(0));
        assert_eq!(position("PT", "sic"), Some(2));
        assert_eq!(position("PT", "sic noticias"), Some(9));
        assert!(position("PT", "11") < position("PT", "sport tv 1"));
        assert_eq!(position("PT", "sic mulherx"), None);
        assert_eq!(position("US", "abc"), None);
    }
}
