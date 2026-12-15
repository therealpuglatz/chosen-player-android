package com.chosenplayer.tv.player

import android.content.Context
import android.os.Environment
import com.chosenplayer.tv.model.RecordingFileItem
import com.chosenplayer.tv.sources.SharedHttp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.Request
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ActiveRecordingState(
    val isRecording: Boolean = false,
    val channelKey: String = "",
    val channelName: String = "",
    val filePath: String = "",
    val bytesWritten: Long = 0L,
    val startedAtMs: Long = 0L,
    val error: String? = null
)

class StreamRecorder(
    private val context: Context,
    private val scope: CoroutineScope
) {
    @Volatile var customDirPath: String = ""

    val recordingsDir: File
        get() {
            if (customDirPath.isNotBlank()) {
                val c = File(customDirPath)
                if (c.exists() || c.mkdirs()) return c
            }
            return defaultRecordingsDir
        }

    private val defaultRecordingsDir: File by lazy {
        val base = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir
        File(base, "ChosenRecordings").apply { mkdirs() }
    }

    private val _active = MutableStateFlow(ActiveRecordingState())
    val active: StateFlow<ActiveRecordingState> = _active

    private val _files = MutableStateFlow<List<RecordingFileItem>>(emptyList())
    val files: StateFlow<List<RecordingFileItem>> = _files

    private var recordJob: Job? = null
    @Volatile private var activeCall: Call? = null

    init {
        refreshFiles()
    }

    fun startRecording(channelKey: String, channelName: String, streamUrl: String, headers: Map<String, String>) {
        stopRecording()
        val safeName = channelName.replace(Regex("[^\\p{L}\\p{Nd}_\\- ]+"), "_").trim().take(36).ifBlank { "Channel" }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val outFile = File(recordingsDir, "${safeName}_$stamp.ts")

        _active.value = ActiveRecordingState(
            isRecording = true,
            channelKey = channelKey,
            channelName = channelName,
            filePath = outFile.absolutePath,
            bytesWritten = 0L,
            startedAtMs = System.currentTimeMillis(),
            error = null
        )

        recordJob = scope.launch(Dispatchers.IO) {
            try {
                val reqBuilder = Request.Builder().url(streamUrl)
                headers.forEach { (k, v) -> if (v.isNotBlank()) reqBuilder.header(k, v) }
                if (!headers.containsKey("User-Agent")) {
                    reqBuilder.header("User-Agent", "ChosenPlayer/1.1 (AndroidTV)")
                }
                val call = SharedHttp.client.newCall(reqBuilder.build())
                activeCall = call
                call.execute().use { resp ->
                    if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
                    val body = resp.body ?: throw IllegalStateException("Empty stream")
                    body.byteStream().use { inp ->
                        outFile.outputStream().use { out ->
                            val buf = ByteArray(32 * 1024)
                            var total = 0L
                            var lastEmit = 0L
                            while (isActive) {
                                val n = inp.read(buf)
                                if (n <= 0) break
                                out.write(buf, 0, n)
                                total += n
                                val now = System.currentTimeMillis()
                                if (now - lastEmit >= 1000L) {
                                    lastEmit = now
                                    _active.value = _active.value.copy(bytesWritten = total)
                                }
                            }
                            out.flush()
                            _active.value = _active.value.copy(bytesWritten = total)
                        }
                    }
                }
            } catch (e: Exception) {
                if (isActive && _active.value.isRecording) {
                    _active.value = _active.value.copy(error = e.message ?: "Recording interrupted")
                }
            } finally {
                activeCall = null
                _active.value = _active.value.copy(isRecording = false)
                if (outFile.exists() && outFile.length() == 0L) outFile.delete()
                refreshFiles()
            }
        }
    }

    fun stopRecording() {
        val call = activeCall
        activeCall = null
        runCatching { call?.cancel() }
        recordJob?.cancel()
        recordJob = null
        if (_active.value.isRecording) {
            _active.value = _active.value.copy(isRecording = false)
        }
        refreshFiles()
    }

    fun refreshFiles() {
        val list = recordingsDir.listFiles()
            ?.filter { it.isFile && (it.name.endsWith(".ts", true) || it.name.endsWith(".mp4", true)) && it.length() > 0L }
            ?.sortedByDescending { it.lastModified() }
            ?.map { f ->
                val chName = f.nameWithoutExtension.substringBeforeLast("_").substringBeforeLast("_").replace('_', ' ')
                RecordingFileItem(
                    filePath = f.absolutePath,
                    fileName = f.name,
                    channelName = chName.ifBlank { f.nameWithoutExtension },
                    sizeBytes = f.length(),
                    lastModifiedMs = f.lastModified()
                )
            }
            ?: emptyList()
        _files.value = list
    }

    fun deleteRecording(filePath: String) {
        runCatching { File(filePath).delete() }
        refreshFiles()
    }
}
