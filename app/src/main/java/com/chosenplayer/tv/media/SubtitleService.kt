package com.chosenplayer.tv.media

import com.chosenplayer.tv.model.SubtitleItem
import com.chosenplayer.tv.sources.SharedHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.charset.Charset
import java.util.zip.ZipInputStream

class SubtitleService(private val filesDir: File) {
    private val subsDir = File(filesDir, "subtitles").apply { mkdirs() }

    suspend fun search(
        imdbId: String,
        season: Int? = null,
        episode: Int? = null
    ): List<SubtitleItem> = withContext(Dispatchers.IO) {
        val results = ArrayList<SubtitleItem>()
        if (imdbId.isBlank() || !imdbId.startsWith("tt")) return@withContext results

        runCatching {
            val url = if (season != null && episode != null) {
                "https://wizdom.xyz/api/files/sub/$imdbId?season=$season&episode=$episode"
            } else {
                "https://wizdom.xyz/api/files/sub/$imdbId"
            }
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "ChosenPlayer/1.0 (AndroidTV)")
                .build()
            SharedHttp.client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string()?.trim() ?: ""
                    if (body.startsWith("[")) {
                        val arr = JSONArray(body)
                        for (i in 0 until minOf(arr.length(), 15)) {
                            val o = arr.optJSONObject(i) ?: continue
                            val id = o.optString("id", "").trim()
                            val ver = o.optString("versioname", "Hebrew Release $id").trim()
                            if (id.isNotEmpty()) {
                                results.add(
                                    SubtitleItem(
                                        id = "wiz_$id",
                                        title = ver,
                                        language = "he",
                                        source = "Wizdom",
                                        downloadUrl = "https://wizdom.xyz/api/files/sub/$id",
                                        isZip = true
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }

        runCatching {
            val path = if (season != null && episode != null) {
                "subtitles/series/$imdbId:$season:$episode.json"
            } else {
                "subtitles/movie/$imdbId.json"
            }
            val req = Request.Builder()
                .url("https://opensubtitles-v3.strem.io/$path")
                .header("User-Agent", "ChosenPlayer/1.0 (AndroidTV)")
                .build()
            SharedHttp.client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string() ?: ""
                    val arr = JSONObject(body).optJSONArray("subtitles") ?: return@use
                    val langPriority = mapOf("heb" to 0, "he" to 0, "eng" to 1, "en" to 1)
                    val temp = ArrayList<SubtitleItem>()
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val lang = o.optString("lang", "").trim()
                        val dl = o.optString("url", "").trim()
                        val id = o.optString("id", "os_$i")
                        if (dl.startsWith("http")) {
                            temp.add(
                                SubtitleItem(
                                    id = "os_$id",
                                    title = "OpenSubtitles ($lang) #$id",
                                    language = if (lang.startsWith("heb", true)) "he" else lang,
                                    source = "OpenSubtitles",
                                    downloadUrl = dl,
                                    isZip = false
                                )
                            )
                        }
                    }
                    temp.sortBy { langPriority[it.language.lowercase()] ?: 5 }
                    results.addAll(temp.take(25))
                }
            }
        }

        results
    }

    suspend fun downloadToUtf8Srt(item: SubtitleItem): File = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(item.downloadUrl)
            .header("User-Agent", "ChosenPlayer/1.0 (AndroidTV)")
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
