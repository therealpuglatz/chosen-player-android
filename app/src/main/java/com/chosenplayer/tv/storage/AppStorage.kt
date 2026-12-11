package com.chosenplayer.tv.storage

import android.content.Context
import com.chosenplayer.tv.model.AppSettings
import com.chosenplayer.tv.model.EpgOverride
import com.chosenplayer.tv.model.EpgSourceConfig
import com.chosenplayer.tv.model.ImdbMeta
import com.chosenplayer.tv.model.ServerProfile
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

class AppStorage(private val context: Context) {
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    val dataDir: File get() = context.filesDir
    val cacheDir: File get() = context.cacheDir

    private fun file(name: String): File = File(dataDir, name)

    fun loadServers(): List<ServerProfile> = readOrDefault("servers.json", emptyList())
    fun saveServers(list: List<ServerProfile>) = write("servers.json", list)

    fun loadFavorites(): Set<String> = readOrDefault("favorites.json", emptySet())
    fun saveFavorites(favs: Set<String>) = write("favorites.json", favs)

    fun loadSettings(): AppSettings = readOrDefault("settings.json", AppSettings())
    fun saveSettings(settings: AppSettings) = write("settings.json", settings)

    fun loadEpgOverrides(): Map<String, EpgOverride> = readOrDefault("epg-overrides.json", emptyMap())
    fun saveEpgOverrides(map: Map<String, EpgOverride>) = write("epg-overrides.json", map)

    fun loadImdbCache(): Map<String, ImdbMeta> = readOrDefault("imdb-cache.json", emptyMap())
    fun saveImdbCache(map: Map<String, ImdbMeta>) = write("imdb-cache.json", map)

    fun loadBundledEpgSources(): List<EpgSourceConfig> {
        return try {
            val raw = context.assets.open("epg-sources.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
                .trimStart('\uFEFF')
            json.decodeFromString<List<EpgSourceConfig>>(raw)
        } catch (_: Exception) {
            emptyList()
        }
    }

    private inline fun <reified T> readOrDefault(name: String, fallback: T): T {
        val f = file(name)
        if (!f.exists()) return fallback
        return try {
            val txt = f.readText(Charsets.UTF_8).trimStart('\uFEFF')
            if (txt.isBlank()) fallback else json.decodeFromString<T>(txt)
        } catch (_: Exception) {
            fallback
        }
    }

    private inline fun <reified T> write(name: String, value: T) {
        try {
            val f = file(name)
            val tmp = File(dataDir, "$name.tmp")
            tmp.writeText(json.encodeToString(value), Charsets.UTF_8)
            if (f.exists()) f.delete()
            tmp.renameTo(f)
        } catch (_: Exception) {
        }
    }
}
