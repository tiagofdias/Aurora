package app.aurora.core

/**
 * Country (or region) of a category or channel, read from the prefix IPTV providers put in front of
 * names: "PT: Sport TV", "UK| Sports", "USI AT&T", "|DE| News".
 */
object Countries {
    data class Prefix(
        val code: String,
        /** The token as written ("PTI"). */
        val token: String,
        /** A guess needs backing up by other names with the same token ("CNN" alone isn't China). */
        val guess: Boolean,
    )

    fun nameOf(code: String): String = names[code] ?: "Other"

    /** The region code a name certainly starts with. */
    fun codeOf(name: String): String? = prefixOf(name)?.takeIf { !it.guess }?.code

    fun prefixOf(name: String): Prefix? {
        val s = name.trim().trimStart('|', '[', '(', '#', '★', ' ')
        val end = s.indexOfFirst { !(it.isAsciiLetter() || it == '-') }.let { if (it < 0) s.length else it }
        if (end !in 2..6) return null
        val token = s.substring(0, end)
        // A prefix is written in capitals and followed by a separator. "News" isn't one.
        if (token.any { it in 'a'..'z' }) return null
        if (end < s.length && s[end] !in " |:])-_./") return null
        val (code, guess) = canonical(token) ?: return null
        return Prefix(code, token, guess)
    }

    private fun canonical(token: String): Pair<String, Boolean>? {
        aliases[token]?.let { return it to false }
        if (token in names) return token to false
        // "PTI", "USI", "PTV": a country code with a provider letter after it.
        if (token.length == 3) token.take(2).takeIf { it in names }?.let { return it to true }
        return null
    }

    private fun Char.isAsciiLetter() = this in 'a'..'z' || this in 'A'..'Z'

    private val names = mapOf(
        "AF" to "Africa", "AL" to "Albania", "AR" to "Arabic", "AT" to "Austria", "AU" to "Australia",
        "AZ" to "Azerbaijan", "BA" to "Bosnia", "BD" to "Bangladesh", "BE" to "Belgium", "BG" to "Bulgaria",
        "BR" to "Brazil", "CA" to "Canada", "CH" to "Switzerland", "CL" to "Chile", "CN" to "China",
        "CO" to "Colombia", "CY" to "Cyprus", "CZ" to "Czechia", "DE" to "Germany", "DK" to "Denmark",
        "EE" to "Estonia", "EG" to "Egypt", "ES" to "Spain", "EXYU" to "Ex-Yugoslavia", "FI" to "Finland",
        "FR" to "France", "GB" to "United Kingdom", "GR" to "Greece", "HK" to "Hong Kong", "HR" to "Croatia",
        "HU" to "Hungary", "ID" to "Indonesia", "IE" to "Ireland", "IL" to "Israel", "IN" to "India",
        "IQ" to "Iraq", "IR" to "Iran", "IS" to "Iceland", "IT" to "Italy", "JP" to "Japan", "KR" to "South Korea",
        "KU" to "Kurdistan", "LAT" to "Latin America", "LB" to "Lebanon", "LT" to "Lithuania",
        "LU" to "Luxembourg", "LV" to "Latvia", "MA" to "Morocco", "MK" to "North Macedonia", "MT" to "Malta",
        "MX" to "Mexico", "MY" to "Malaysia", "NL" to "Netherlands", "NO" to "Norway", "NZ" to "New Zealand",
        "PE" to "Peru", "PH" to "Philippines", "PK" to "Pakistan", "PL" to "Poland", "PT" to "Portugal",
        "RO" to "Romania", "RS" to "Serbia", "RU" to "Russia", "SA" to "Saudi Arabia", "SE" to "Sweden",
        "SG" to "Singapore", "SI" to "Slovenia", "SK" to "Slovakia", "TH" to "Thailand", "TN" to "Tunisia",
        "TR" to "Turkey", "TW" to "Taiwan", "UA" to "Ukraine", "US" to "United States", "VE" to "Venezuela",
        "VN" to "Vietnam", "ZA" to "South Africa",
    )

    private val aliases = mapOf(
        "UK" to "GB", "ENG" to "GB", "GBR" to "GB", "USA" to "US", "CAN" to "CA", "POR" to "PT", "PRT" to "PT",
        "ESP" to "ES", "SPA" to "ES", "FRA" to "FR", "GER" to "DE", "DEU" to "DE", "ITA" to "IT", "NED" to "NL",
        "NLD" to "NL", "BEL" to "BE", "BRA" to "BR", "ARG" to "AR", "MEX" to "MX", "TUR" to "TR", "POL" to "PL",
        "ROM" to "RO", "ROU" to "RO", "SWE" to "SE", "NOR" to "NO", "DEN" to "DK", "DNK" to "DK", "FIN" to "FI",
        "GRE" to "GR", "GRC" to "GR", "RUS" to "RU", "UKR" to "UA", "IND" to "IN", "PAK" to "PK", "ARA" to "AR",
        "ARAB" to "AR", "AFR" to "AF", "LATAM" to "LAT", "LATINO" to "LAT", "LATIN" to "LAT", "EX-YU" to "EXYU",
        "YU" to "EXYU", "ALB" to "AL", "BUL" to "BG", "CZE" to "CZ", "HUN" to "HU", "CRO" to "HR", "SRB" to "RS",
        "IRL" to "IE", "AUS" to "AU", "SUI" to "CH", "CHE" to "CH", "AUT" to "AT",
    )
}
