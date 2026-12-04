package com.vecolam.dngcamera.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.os.Build
import android.os.Process
import com.vecolam.dngcamera.camera.CameraDiagnostics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.Executors

/**
 * Fast photo previews while the app runs. Decoding a DNG takes seconds, so after a shot a JPEG is saved
 * to the cache in the background. It runs at the lowest priority and waits during capture so it doesn't slow it down.
 * JPEG instead of a bitmap in RAM: a 12 MP bitmap takes 48 MB, a series of photos would fill the memory.
 */
object DngPreviewCache {
    private const val JPEG_QUALITY = 95
    private const val MAX_CACHE_BYTES = 600L * 1024 * 1024
    private const val BUSY_POLL_MS = 300L
    private const val WAIT_FOR_WORKER_MS = 15_000L

    private val dispatcher = Executors.newSingleThreadExecutor { task ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_LOWEST)
            task.run()
        }, "DngPreviewCache")
    }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    private val queue = ArrayDeque<DngSaveResult>()
    private var workerRunning = false
    @Volatile private var decodingFile: File? = null
    private val isPaused = MutableStateFlow(false)

    /** Nothing is decoded in the background; work waits without waking the CPU until the app returns. */
    fun setPaused(paused: Boolean) {
        isPaused.value = paused
    }

    private fun dir(context: Context) = File(context.cacheDir, "preview_cache").apply { mkdirs() }

    private fun fileFor(context: Context, result: DngSaveResult): File =
        File(dir(context), "${result.uri.toString().hashCode()}_${result.orientationDegrees}.jpg")

    /** Full-resolution preview: our own fast development, Android's DNG decoder if that can't read the file. */
    fun decodeFull(context: Context, result: DngSaveResult): Bitmap? {
        val uri = result.uri ?: return null
        val started = System.currentTimeMillis()
        try {
            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
            val size = DngDeveloper.outputSize(bytes)
            if (size != null) {
                val bitmap = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
                val lock = Any()
                DngDeveloper.develop(bytes) { y, row -> synchronized(lock) { bitmap.setPixels(row, 0, row.size, 0, y, row.size, 1) } }
                CameraDiagnostics.log("PREVIEW_DEVELOP", "${result.fileName}: developed ${size.width}x${size.height} in ${System.currentTimeMillis() - started} ms")
                return bitmap
            }
            CameraDiagnostics.log("PREVIEW_DEVELOP", "${result.fileName}: not readable here, using Android's decoder")
        } catch (e: Throwable) {
            CameraDiagnostics.log("PREVIEW_DEVELOP", "${result.fileName}: own development failed (${e.message}), using Android's decoder")
        }
        return decodeWithAndroid(context, result)
    }

    private fun decodeWithAndroid(context: Context, result: DngSaveResult): Bitmap? {
        val uri = result.uri ?: return null
        val targetDegrees = result.orientationDegrees
        val rawBmp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            ImageDecoder.decodeBitmap(source) { decoder, _, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } else {
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
        } ?: return null

        val needsRotation = when {
            (targetDegrees == 90 || targetDegrees == 270) && rawBmp.width > rawBmp.height -> true
            targetDegrees == 180 && rawBmp.height > rawBmp.width -> true
            targetDegrees != 0 && (targetDegrees == 180 || rawBmp.width > rawBmp.height) -> true
            else -> false
        }
        if (!needsRotation) return rawBmp
        val matrix = Matrix().apply { postRotate(targetDegrees.toFloat()) }
        val rotated = Bitmap.createBitmap(rawBmp, 0, 0, rawBmp.width, rawBmp.height, matrix, true)
        if (rotated != rawBmp) rawBmp.recycle()
        return rotated
    }

    private val developLock = kotlinx.coroutines.sync.Mutex()

    /**
     * The preview file of a photo: waits for the background worker if it is making it right now, otherwise
     * develops it here. One at a time, so that neighbouring viewer pages don't develop several DNGs at once.
     */
    suspend fun ensureCached(context: Context, result: DngSaveResult): File? {
        val file = fileFor(context, result)
        val started = System.currentTimeMillis()
        while (decodingFile == file && System.currentTimeMillis() - started < WAIT_FOR_WORKER_MS) {
            delay(50)
        }
        if (file.exists()) return file
        return developLock.withLock {
            if (!file.exists()) {
                val bitmap = decodeFull(context, result) ?: return@withLock null
                store(context, result, bitmap)
                bitmap.recycle()
            }
            if (file.exists()) file else null
        }
    }

    fun imageSize(file: File): android.util.Size? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, options)
        return if (options.outWidth > 0 && options.outHeight > 0) android.util.Size(options.outWidth, options.outHeight) else null
    }

    /** Decodes at the largest power-of-two reduction that still covers [target] (fast, small in memory). */
    fun decodeSampled(file: File, size: android.util.Size, target: android.util.Size): Bitmap? {
        var sample = 1
        while (size.width / (sample * 2) >= minOf(target.width, target.height) &&
            size.height / (sample * 2) >= minOf(target.width, target.height)) sample *= 2
        return BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    fun decodeFile(file: File): Bitmap? = BitmapFactory.decodeFile(file.absolutePath)

    fun store(context: Context, result: DngSaveResult, bitmap: Bitmap) {
        val file = fileFor(context, result)
        val temp = File(file.path + ".tmp")
        try {
            temp.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }
            temp.renameTo(file)
            trim(context)
        } catch (e: Exception) {
            temp.delete()
            CameraDiagnostics.log("PREVIEW_CACHE", "Saving the preview failed: ${e.message}")
        }
    }

    /** Queues a photo for preview preparation. The newest goes first; isBusy = a capture is running. */
    fun enqueue(context: Context, result: DngSaveResult, isBusy: () -> Boolean) {
        if (result.uri == null) return
        val appContext = context.applicationContext
        synchronized(queue) {
            queue.addFirst(result)
            if (workerRunning) return
            workerRunning = true
        }
        scope.launch {
            while (true) {
                isPaused.first { !it }
                while (isBusy()) delay(BUSY_POLL_MS)
                val next = synchronized(queue) {
                    queue.removeFirstOrNull().also { if (it == null) workerRunning = false }
                } ?: break
                prepare(appContext, next)
            }
        }
    }

    private fun prepare(context: Context, result: DngSaveResult) {
        val file = fileFor(context, result)
        if (file.exists()) return
        decodingFile = file
        val started = System.currentTimeMillis()
        try {
            val bitmap = decodeFull(context, result) ?: return
            store(context, result, bitmap)
            bitmap.recycle()
            CameraDiagnostics.log("PREVIEW_CACHE", "${result.fileName}: ready in ${System.currentTimeMillis() - started} ms, ${file.length() / 1024} kB")
        } catch (e: Throwable) {
            // Including OutOfMemoryError: a preview is not more important than taking photos
            CameraDiagnostics.log("PREVIEW_CACHE", "${result.fileName}: preparation failed: ${e.message}")
        } finally {
            decodingFile = null
        }
    }

    private fun trim(context: Context) {
        val files = dir(context).listFiles()?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (file in files) {
            if (total <= MAX_CACHE_BYTES) break
            total -= file.length()
            file.delete()
        }
    }

    /** Deletes all previews (app start and close). */
    fun clear(context: Context) {
        synchronized(queue) { queue.clear() }
        CoroutineScope(Dispatchers.IO).launch {
            dir(context.applicationContext).listFiles()?.forEach { it.delete() }
        }
    }
}
