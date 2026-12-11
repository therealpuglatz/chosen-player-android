package com.chosenplayer.tv.epg

import java.util.Locale

object ChannelNormalizer {
    private val prefixRegex = Regex("^(?:[A-Z]{2,3}|UK|US|IL|DE|FR|ES|IT|NL|PT|TR|AR|CA|AU|PL|RO|RU|GR|BEIN|VIP|RAW|HEVC|UHD|FHD|HD|SD|4K)\\s*[|:_\\-/]+\\s*", RegexOption.IGNORE_CASE)
    private val qualityRegex = Regex("\\b(?:4k|uhd|fhd|hd|sd|hevc|h265|h264|50fps|60fps|raw|vip|backup|bak|low|hq|lq|ppv|live|tv)\\b", RegexOption.IGNORE_CASE)
    private val bracketRegex = Regex("\\[[^\\]]*]|\\([^)]*\\)")
    private val punctRegex = Regex("[^\\p{L}\\p{Nd}\\s]+")
    private val spacesRegex = Regex("\\s+")
    private val numRegex = Regex("\\b(\\d+)\\b")

    private val sportsKeywords = listOf(
        "sport", "espn", "bein", "sky sport", "tnt sport", "bt sport", "dazn", "eurosport",
        "fox sport", "nba", "nfl", "mlb", "nhl", "ufc", "ppv", "f1", "formula", "premier league",
        "champions", "movistar", "canal+ sport", "eleven", "setanta", "viaplay", "supersport",
        "tsn", "sportsnet", "golf", "tennis", "boxing", "cricket", "one hd", "5sport", "5live",
        "5plus", "5gold", "5stars", "ספורט", "צ'רלטון"
    )

    private val countryPrefixMap = mapOf(
        "IL" to "IL", "ISR" to "IL", "ISRAEL" to "IL",
        "UK" to "UK", "GB" to "UK", "ENG" to "UK",
        "US" to "US", "USA" to "US",
        "DE" to "DE", "GER" to "DE",
        "FR" to "FR", "FRA" to "FR",
        "ES" to "ES", "ESP" to "ES",
        "IT" to "IT", "ITA" to "IT",
        "NL" to "NL", "PT" to "PT", "TR" to "TR",
        "PL" to "PL", "CA" to "CA", "AU" to "AU",
        "AR" to "AR", "BEIN" to "AR"
    )

    private val canonicalAliases = mapOf(
        "ספורט 1" to "il_sport_1", "sport 1 il" to "il_sport_1", "charlton 1" to "il_sport_1",
        "ספורט 2" to "il_sport_2", "sport 2 il" to "il_sport_2", "charlton 2" to "il_sport_2",
        "ספורט 3" to "il_sport_3", "sport 3 il" to "il_sport_3", "charlton 3" to "il_sport_3",
        "ספורט 4" to "il_sport_4", "sport 4 il" to "il_sport_4", "charlton 4" to "il_sport_4",
        "ספורט 5" to "il_sport_5", "5sport" to "il_sport_5", "sport 5" to "il_sport_5",
        "5 פלוס" to "il_sport_5plus", "5plus" to "il_sport_5plus", "sport 5 plus" to "il_sport_5plus",
        "5 לייב" to "il_sport_5live", "5live" to "il_sport_5live", "sport 5 live" to "il_sport_5live",
        "5 גולד" to "il_sport_5gold", "5gold" to "il_sport_5gold", "sport 5 gold" to "il_sport_5gold",
        "5 סטארס" to "il_sport_5stars", "5stars" to "il_sport_5stars", "sport 5 stars" to "il_sport_5stars",
        "כאן 11" to "il_kan_11", "kan 11" to "il_kan_11",
        "קשת 12" to "il_keshet_12", "keshet 12" to "il_keshet_12", "channel 12" to "il_keshet_12",
        "רשת 13" to "il_reshet_13", "reshet 13" to "il_reshet_13", "channel 13" to "il_reshet_13",
        "עכשיו 14" to "il_now_14", "channel 14" to "il_now_14",
        "bt sport 1" to "uk_tnt_sports_1", "tnt sports 1" to "uk_tnt_sports_1",
        "bt sport 2" to "uk_tnt_sports_2", "tnt sports 2" to "uk_tnt_sports_2",
        "bt sport 3" to "uk_tnt_sports_3", "tnt sports 3" to "uk_tnt_sports_3",
        "bt sport 4" to "uk_tnt_sports_4", "tnt sports 4" to "uk_tnt_sports_4",
        "sky sports main event" to "uk_sky_sports_main",
        "sky sports premier league" to "uk_sky_sports_pl",
        "sky sports football" to "uk_sky_sports_football",
        "sky sports f1" to "uk_sky_sports_f1"
    )

    fun normalize(raw: String): String {
        if (raw.isBlank()) return ""
        var s = raw.trim()
        repeat(2) { s = prefixRegex.replace(s, "") }
        s = bracketRegex.replace(s, " ")
        s = s.lowercase(Locale.ROOT)
        s = punctRegex.replace(s, " ")
        s = qualityRegex.replace(s, " ")
        s = spacesRegex.replace(s, " ").trim()
        return s
    }

    fun extractNumbersKey(normalized: String): String {
        if (normalized.isEmpty()) return ""
        return numRegex.findAll(normalized).map { it.groupValues[1] }.joinToString(",")
    }

    fun getCanonicalAlias(normalized: String, country: String): String {
        if (normalized.isEmpty()) return ""
        canonicalAliases[normalized]?.let { return it }
        if (country == "IL" && normalized.startsWith("sport ")) {
            val n = normalized.removePrefix("sport ").trim()
            if (n in listOf("1", "2", "3", "4", "5")) return "il_sport_$n"
        }
        return ""
    }

    fun detectCountry(name: String, category: String, tvgId: String): String {
        if (name.any { it in '\u0590'..'\u05FF' }) return "IL"
        val dotSuffix = tvgId.substringAfterLast('.', "").uppercase(Locale.ROOT)
        if (dotSuffix.length == 2 && dotSuffix in setOf("IL", "UK", "US", "DE", "FR", "ES", "IT", "NL", "PT", "TR", "PL", "CA", "AU")) {
            return dotSuffix
        }
        val probe = "$name $category".uppercase(Locale.ROOT)
        val prefixMatch = Regex("^([A-Z]{2,6})\\s*[|:_\\-/]").find(name.trim().uppercase(Locale.ROOT))
        if (prefixMatch != null) {
            countryPrefixMap[prefixMatch.groupValues[1]]?.let { return it }
        }
        for ((k, v) in countryPrefixMap) {
            if (probe.startsWith("$k ") || probe.contains(" $k ")) return v
        }
        return ""
    }

    fun isSportsChannel(name: String, category: String): Boolean {
        val hay = "$name $category".lowercase(Locale.ROOT)
        return sportsKeywords.any { hay.contains(it) }
    }

    fun computeSimilarity(normA: String, normB: String, countryA: String, countryB: String): Double {
        if (normA.isEmpty() || normB.isEmpty()) return 0.0
        if (normA == normB) return if (countryA.isNotEmpty() && countryA == countryB) 1.0 else 0.94

        val numsA = extractNumbersKey(normA)
        val numsB = extractNumbersKey(normB)
        if (numsA != numsB) return 0.0

        val tokA = normA.split(' ').filter { it.isNotEmpty() }.toSet()
        val tokB = normB.split(' ').filter { it.isNotEmpty() }.toSet()
        if (tokA.isEmpty() || tokB.isEmpty()) return 0.0
        val inter = tokA.count { it in tokB }
        val jaccard = inter.toDouble() / (tokA.size + tokB.size - inter).toDouble()

        val cA = normA.replace(" ", "")
        val cB = normB.replace(" ", "")
        val maxLen = maxOf(cA.length, cB.length)
        val lev = if (maxLen == 0) 0.0 else 1.0 - (levenshtein(cA, cB).toDouble() / maxLen.toDouble())

        var score = jaccard * 0.55 + lev * 0.45
        if (countryA.isNotEmpty() && countryB.isNotEmpty()) {
            score += if (countryA == countryB) 0.08 else -0.10
        }
        return score.coerceIn(0.0, 1.0)
    }

    private fun levenshtein(a: String, b: String): Int {
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            val ca = a[i - 1]
            for (j in 1..b.length) {
                val cost = if (ca == b[j - 1]) 0 else 1
                curr[j] = minOf(curr[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
            }
            val tmp = prev; prev = curr; curr = tmp
        }
        return prev[b.length]
    }
}
