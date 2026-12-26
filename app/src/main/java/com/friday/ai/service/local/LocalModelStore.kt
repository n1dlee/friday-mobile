package com.friday.ai.service.local

import android.app.ActivityManager
import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.util.Log
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

/**
 * The on-device model's file: Gemma 4 E2B, 2.5 GB, Apache 2.0.
 *
 * Android's own download manager fetches it — over Wi-Fi only, going on by
 * itself after a break in the connection or a restart. The file is used
 * only once its SHA-256 is the one published for this exact version; a
 * marker next to it remembers that, as checking takes a while.
 */
class LocalModelStore(private val context: Context) {

    sealed interface State {
        data object Absent : State
        data class Downloading(val percent: Int) : State
        data object Checking : State
        data object Ready : State
        data class Failed(val reason: String) : State
    }

    companion object {
        private const val TAG = "LocalModel"
        private const val FILE = "gemma-4-E2B-it.litertlm"

        /** A fixed revision, so what is downloaded is what was tested. */
        private const val REVISION = "c6a1202a829ddd234650c1adaebfa7215c935c8b"
        private const val URL =
            "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/$REVISION/$FILE"
        const val SHA256 = "3bbd6af6e175fec302cf1a0ebbbf13a0dd15a446215e20abec980042d9f27415"
        const val BYTES = 2_481_831_936L

        /** An "8 GB" phone reports a little over 7; below that the model would push everything else out. */
        private const val MIN_RAM_BYTES = 7_000_000_000L
        private const val FOLDER = "models"
        private const val POLL_MS = 1_000L
        private const val PERCENT = 100
        private const val BUFFER = 1 shl 20
    }

    private val downloads get() = context.getSystemService(DownloadManager::class.java)
    private val folder: File? get() = context.getExternalFilesDir(FOLDER)

    val file: File? get() = folder?.let { File(it, FILE) }
    private val verified: File? get() = folder?.let { File(it, "$FILE.ok") }

    fun ready(): Boolean = verified?.exists() == true && file?.length() == BYTES

    fun enoughMemory(): Boolean {
        val info = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
        return info.totalMem >= MIN_RAM_BYTES
    }

    /** Starts the download unless one is under way. */
    fun download() {
        if (ready() || current() != null) return
        remove()
        val request = DownloadManager.Request(Uri.parse(URL))
            .setTitle("Офлайн-ИИ для Пятницы")
            .setDescription("Gemma 4 E2B, 2,5 ГБ")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setAllowedOverMetered(false)
            .setAllowedOverRoaming(false)
            .setDestinationInExternalFilesDir(context, FOLDER, FILE)
        downloads.enqueue(request)
    }

    /** Stops a download and frees the space. */
    fun remove() {
        current()?.let { downloads.remove(it.id) }
        verified?.delete()
        file?.delete()
    }

    /** Where things stand, until the model is ready, absent or failed. */
    fun watch(): Flow<State> = flow {
        while (true) {
            currentCoroutineContext().ensureActive()
            val job = current()
            val state = when {
                ready() -> State.Ready
                job?.status == DownloadManager.STATUS_FAILED -> State.Failed("Загрузка не удалась, попробуйте ещё раз")
                job != null && job.status != DownloadManager.STATUS_SUCCESSFUL -> State.Downloading(job.percent)
                file?.length() == BYTES -> State.Checking
                else -> State.Absent
            }
            emit(state)
            if (state == State.Checking) {
                emit(if (check()) State.Ready else State.Failed("Файл повреждён, скачайте заново"))
            }
            if (state !is State.Downloading) return@flow
            delay(POLL_MS)
        }
    }.flowOn(Dispatchers.IO)

    private class Job(val id: Long, val status: Int, val percent: Int)

    private fun current(): Job? = downloads.query(DownloadManager.Query())?.use { c ->
        while (c.moveToNext()) {
            if (c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_URI)) != URL) continue
            val done = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
            return Job(
                id = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)),
                status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)),
                percent = (done * PERCENT / BYTES).toInt()
            )
        }
        null
    }

    /** Compares the file with the published checksum; a wrong one is deleted. */
    suspend fun check(): Boolean = withContext(Dispatchers.IO) {
        val model = file ?: return@withContext false
        val right = try {
            sha256(model) == SHA256
        } catch (e: IOException) {
            Log.w(TAG, "Could not read the model: ${e.message}")
            false
        }
        if (right) verified?.writeText(SHA256) else remove()
        Log.i(TAG, "Model checked: ${if (right) "right" else "wrong, removed"}")
        right
    }

    private suspend fun sha256(model: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER)
        model.inputStream().use { input ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
