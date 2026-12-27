package app.aurora.core

/**
 * The usual channel order of a country: free-to-air numbering first, then the big pay channels.
 * Names match a channel's compact family key; `|` separates spellings.
 */
object Lineup {
    private val lineups: Map<String, List<List<String>>> = mapOf(
        "PT" to parse(
            "rtp1 rtp2 sic tvi rtp3 rtpmemoria artv|canalparlamento rtpmadeira rtpacores sicnoticias " +
            "cnnportugal|tvi24 cmtv portocanal rtpinternacional|rtpi sicmulher sicradical sick tvificcao " +
            "tvireality sicinternacional 11|canal11 sporttv1 sporttv2 sporttv3 sporttv4 sporttv5 sporttv6 " +
            "sporttv7 sporttv+|sporttvplus sporttvnba dazn1|eleven1 dazn2|eleven2 dazn3|eleven3 " +
            "dazn4|eleven4 dazn5|eleven5 dazn6|eleven6 benficatv|btv sportingtv fctv|portotv " +
            "abolatv|abolatv",
        ),
        "GB" to parse(
            "bbcone|bbc1 bbctwo|bbc2 itv1|itv channel4|4 channel5|5 itv2 bbcthree|bbc3 bbcfour|bbc4 itv3 " +
            "pick quest e4 film4 more4 itv4 itvbe bbcnews skynews skysportsmainevent " +
            "skysportspremierleague skysportsfootball skysportscricket skysportsgolf skysportsf1 " +
            "skysportsaction skysportsarena skysportsnews tntsports1 tntsports2 tntsports3 tntsports4",
        ),
        "ES" to parse(
            "la1|tve1 la2|tve2 antena3 cuatro telecinco lasexta teledeporte 24h|canal24h clan neox nova " +
            "fdf energy divinity atreseries bemad|bemad mega|mega dmax trece " +
            "paramountnetwork|paramountnetwork movistarlaliga|laliga daznlaliga|daznlaliga " +
            "movistarligadecampeones movistardeportes",
        ),
        "FR" to parse(
            "tf1 france2 france3 canal+|canalplus france5 m6 arte c8 w9 tmc tfx nrj12 lcp france4 bfmtv " +
            "cnews cstar gulli tf1seriesfilms lequipe 6ter rmcstory rmcdecouverte cherie25 lci franceinfo " +
            "canal+sport|canalplussport beinsports1 beinsports2 beinsports3 rmcsport1 rmcsport2",
        ),
        "DE" to parse(
            "daserste|ard zdf rtl sat1 prosieben|pro7 vox kabeleins|kabel1 rtlzwei|rtl2 superrtl ntv welt " +
            "3sat arte phoenix kika zdfneo one tagesschau24 sixx prosiebenmaxx nitro dmax tele5 sport1 " +
            "eurosport1 skysportbundesliga skysportnews dazn1 dazn2",
        ),
        "IT" to parse(
            "rai1 rai2 rai3 rete4 canale5 italia1 la7 tv8 nove rai4 iris rai5 raimovie raipremium cielo " +
            "twentyseven|27twentyseven tv2000 la7d la5 realtime dmax rainews24 raisport skysport24 " +
            "skysportuno skysportcalcio dazn1 dazn2",
        ),
        "BR" to parse(
            "globo|redeglobo sbt record|recordtv band redetv tvcultura|cultura globonews sportv sportv2 " +
            "sportv3 espn espn2 espn4 premiere cazetv",
        ),
        "NL" to parse(
            "npo1 npo2 npo3 rtl4 rtl5 sbs6 rtl7 veronica net5 rtl8 sbs9 rtlz ziggosport espn",
        ),
        "BE" to parse(
            "een|vrt1 canvas|vrtcanvas vtm play4|vier play5|vijf vtm2 laune|laune tipik rtltvi plugrtl",
        ),
    )

    private fun parse(names: String) = names.split(' ').map { it.split('|') }

    /** Position of a channel in its country's usual order, or null. */
    fun position(code: String, key: String): Int? =
        lineups[code]?.indexOfFirst { key in it }?.takeIf { it >= 0 }

    /** The names a channel goes by in its country ("dazn1", "eleven1"), [key] first. */
    fun aliases(code: String, key: String): List<String> {
        val at = position(code, key) ?: return listOf(key)
        return listOf(key) + lineups.getValue(code)[at].filter { it != key }
    }
}
