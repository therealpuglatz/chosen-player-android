package com.chosenplayer.tv.media

import com.chosenplayer.tv.model.SubtitleItem
import com.chosenplayer.tv.sources.SharedHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayInputStream
import java.io.File
import java.net.URLEncoder
import java.nio.charset.Charset
import java.util.Locale
import java.util.zip.ZipInputStream

class SubtitleService(private val filesDir: File) {
    private val subsDir = File(filesDir, "subtitles").apply { mkdirs() }

    private fun normalizeImdbId(raw: String): String {
        val s = raw.trim()
        if (s.isEmpty()) return ""
        val digits = s.removePrefix("tt").removePrefix("TT").filter { it.isDigit() }
        if (digits.isEmpty()) return ""
        return "tt" + digits.padStart(7, '0')
    }

    private fun getStringSafe(url: String): String {
        return try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/126.0.0.0 Safari/537.36")
                .header("Accept", "application/json, text/plain, */*")
                .build()
            SharedHttp.client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) "" else (resp.body?.string() ?: "")
            }
        } catch (_: Exception) {
            ""
        }
    }

    suspend fun search(
        imdbId: String,
        queryTitle: String = "",
        season: Int? = null,
        episode: Int? = null
    ): List<SubtitleItem> = withContext(Dispatchers.IO) {
        val isSeries = season != null && episode != null && season > 0 && episode > 0
        var resolvedImdb = normalizeImdbId(imdbId)

        // If IMDb ID is missing, try Wizdom autocomplete by movie/series title (just like PC v5.2!)
        if (resolvedImdb.isEmpty() && queryTitle.trim().length >= 2) {
            val qEnc = URLEncoder.encode(queryTitle.trim(), "UTF-8")
            val acRaw = getStringSafe("https://wizdom.xyz/api/search?action=autocomplete&search=$qEnc").trim()
            if (acRaw.startsWith("[")) {
                runCatching {
                    val arr = JSONArray(acRaw)
                    if (arr.length() > 0) {
                        val first = arr.optJSONObject(0)
                        val found = first?.optString("imdb", first.optString("imdb_id", "")) ?: ""
                        if (found.isNotBlank()) resolvedImdb = normalizeImdbId(found)
                    }
                }
            }
        }

        if (resolvedImdb.isEmpty()) return@withContext emptyList()

        val wizdomResults = searchWizdom(resolvedImdb, isSeries, season ?: 0, episode ?: 0)
        val osResults = ArrayList<SubtitleItem>()
        osResults.addAll(searchOpenSubtitles("https://opensubtitles-v3.strem.io", "OpenSubtitles v3", resolvedImdb, isSeries, season ?: 0, episode ?: 0))
        if (osResults.isEmpty()) {
            osResults.addAll(searchOpenSubtitles("https://opensubtitles.strem.io", "OpenSubtitles", resolvedImdb, isSeries, season ?: 0, episode ?: 0))
        }

        // Put Wizdom (IL) Hebrew subtitles FIRST, then OpenSubtitles Hebrew, then English, then others
        val merged = ArrayList<SubtitleItem>(wizdomResults.size + osResults.size)
        val seen = HashSet<String>()
        for (item in wizdomResults) {
            if (seen.add(item.downloadUrl)) merged.add(item)
        }
        for (item in osResults) {
            if (seen.add(item.downloadUrl)) merged.add(item)
        }
        merged
    }

    private fun searchWizdom(imdbId: String, isSeries: Boolean, season: Int, episode: Int): List<SubtitleItem> {
        val out = ArrayList<SubtitleItem>()
        val imdbEnc = URLEncoder.encode(imdbId, "UTF-8")
        val urls = ArrayList<String>()
        var byId = "https://wizdom.xyz/api/search?action=by_id&imdb=$imdbEnc"
        if (isSeries) byId += "&season=$season&episode=$episode"
        urls.add(byId)
        urls.add("https://json.wizdom.xyz/$imdbEnc.json")

        for (url in urls) {
            val raw = getStringSafe(url).trim()
            if (raw.isEmpty()) continue
            val parsed = runCatching { JSONTokener(raw).nextValue() }.getOrNull() ?: continue
            val rows = extractWizdomRows(parsed, isSeries, season, episode)
            for (row in rows) {
                val subId = row.optString("id", row.optString("sub_id", "")).trim()
                if (subId.isEmpty()) continue
                val version = row.optString("versioname", "")
                    .ifBlank { row.optString("version", "") }
                    .ifBlank { row.optString("release", "") }
                    .ifBlank { row.optString("name", "") }
                    .ifBlank { "Wizdom Hebrew #$subId" }
                    .trim()
                val score = row.optString("score", "").trim()
                val label = if (score.isNotEmpty() && score != "0") "$version  (★$score)" else version
                out.add(
                    SubtitleItem(
                        id = "wiz_$subId",
                        title = label,
                        language = "he",
                        source = "Wizdom (IL)",
                        downloadUrl = "https://wizdom.xyz/api/files/sub/${URLEncoder.encode(subId, "UTF-8")}",
                        isZip = true
                    )
                )
            }
            if (out.isNotEmpty()) break
        }
        return out.take(25)
    }

    private fun extractWizdomRows(parsed: Any?, isSeries: Boolean, season: Int, episode: Int): List<JSONObject> {
        val rows = ArrayList<JSONObject>()
        when (parsed) {
            is JSONArray -> {
                for (i in 0 until parsed.length()) parsed.optJSONObject(i)?.let { rows.add(it) }
            }
            is JSONObject -> {
                val subsObj = parsed.opt("subs")
                when (subsObj) {
                    is JSONArray -> {
                        for (i in 0 until subsObj.length()) subsObj.optJSONObject(i)?.let { rows.add(it) }
                    }
                    is JSONObject -> {
                        if (isSeries && season > 0 && episode > 0) {
                            val seasonObj = subsObj.optJSONObject(season.toString())
                            val epArr = seasonObj?.optJSONArray(episode.toString())
                            if (epArr != null) {
                                for (i in 0 until epArr.length()) epArr.optJSONObject(i)?.let { rows.add(it) }
                            }
                        } else {
                            // Flatten any movie subs stored inside keyed object
                            val keys = subsObj.keys()
                            while (keys.hasNext()) {
                                val k = keys.next()
                                when (val v = subsObj.opt(k)) {
                                    is JSONArray -> for (i in 0 until v.length()) v.optJSONObject(i)?.let { rows.add(it) }
                                    is JSONObject -> rows.add(v)
                                }
                            }
                        }
                    }
                }
            }
        }
        return rows
    }

    private fun searchOpenSubtitles(
        baseUrl: String,
        sourceLabel: String,
        imdbId: String,
        isSeries: Boolean,
        season: Int,
        episode: Int
    ): List<SubtitleItem> {
        val path = if (isSeries) "subtitles/series/$imdbId:$season:$episode.json" else "subtitles/movie/$imdbId.json"
        val body = getStringSafe("$baseUrl/$path").trim()
        if (!body.startsWith("{")) return emptyList()
        val arr = runCatching { JSONObject(body).optJSONArray("subtitles") }.getOrNull() ?: return emptyList()
        val langPriority = mapOf("he" to 0, "heb" to 0, "en" to 1, "eng" to 1)
        val temp = ArrayList<SubtitleItem>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val rawLang = o.optString("lang", "").trim()
            val dl = o.optString("url", "").trim()
            val id = o.optString("id", "os_$i")
            if (dl.startsWith("http")) {
                val normLang = when {
                    rawLang.startsWith("heb", true) || rawLang.equals("he", true) -> "he"
                    rawLang.startsWith("eng", true) || rawLang.equals("en", true) -> "en"
                    else -> rawLang.lowercase(Locale.ROOT)
                }
                temp.add(
                    SubtitleItem(
                        id = "os_${sourceLabel}_$id",
                        title = "$sourceLabel (${normLang.uppercase(Locale.ROOT)}) #$id",
                        language = normLang,
                        source = sourceLabel,
                        downloadUrl = dl,
                        isZip = false
                    )
                )
            }
        }
        temp.sortBy { langPriority[it.language] ?: 5 }
        return temp.take(25)
    }

    suspend fun downloadToUtf8Srt(item: SubtitleItem): File = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(item.downloadUrl)
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/126.0.0.0 Safari/537.36")
            .build()
        val rawBytes = SharedHttp.client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("Subtitle HTTP ${resp.code}")
            resp.body?.bytes() ?: throw IllegalStateException("Empty subtitle response")
        }

        val srtBytes = if (rawBytes.size >= 2 && rawBytes[0] == 0x50.toByte() && rawBytes[1] == 0x4B.toByte()) {
            extractFirstSrtFromZip(rawBytes) ?: throw IllegalStateException("No .srt file inside ZIP")
        } else {
            rawBytes
        }

        val decoded = decodeSubtitleSmart(srtBytes)
        val outFile = File(subsDir, "active_${System.currentTimeMillis()}.srt")
        subsDir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(5)?.forEach { it.delete() }
        outFile.writeText(decoded, Charsets.UTF_8)
        outFile
    }

    private fun extractFirstSrtFromZip(zipBytes: ByteArray): ByteArray? {
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory && (entry.name.endsWith(".srt", true) || entry.name.endsWith(".vtt", true))) {
                    return zis.readBytes()
                }
                entry = zis.nextEntry
            }
        }
        return null
    }

    private fun decodeSubtitleSmart(bytes: ByteArray): String {
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        val utf8 = String(bytes, Charsets.UTF_8)
        if (!utf8.contains('\uFFFD')) return utf8
        return try {
            String(bytes, Charset.forName("windows-1255"))
        } catch (_: Exception) {
            utf8
        }
    }
}
