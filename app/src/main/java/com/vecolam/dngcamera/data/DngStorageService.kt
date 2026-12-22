package com.vecolam.dngcamera.data

import android.content.ContentValues
import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.DngCreator
import android.media.ExifInterface
import android.media.Image
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import android.util.Size
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import com.vecolam.dngcamera.camera.CameraDiagnostics
import java.util.Locale

data class DngSaveResult(
    val fileName: String,
    val formattedSize: String,
    val uri: Uri?,
    val fullPath: String,
    val iso: Int = 100,
    val exposureTimeFormatted: String = "--",
    val evOffsetFormatted: String = "±0.0 EV",
    val lensLabel: String = "1x",
    val orientationDegrees: Int = 0
)

class DngStorageService(private val context: Context) {

    companion object {
        private const val TAG = "DngStorageService"
        private const val MIME_TYPE_DNG = "image/x-adobe-dng"
    }

    suspend fun saveRawImage(
        image: Image,
        characteristics: CameraCharacteristics,
        captureResult: CaptureResult,
        deviceRotationDegrees: Int = 0,
        profileName: String = "DNG Camera",
        iso: Int = 100,
        exposureTimeFormatted: String = "--",
        evOffsetFormatted: String = "±0.0 EV",
        lensLabel: String = "1x",
        customFileName: String? = null
    ): Result<DngSaveResult> = withContext(Dispatchers.IO) {
        val fileName = customFileName ?: run {
            val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            PhotoFileName.build(context, timestamp)
        }
        // Set until the photo is completely written, so a failed save leaves no empty entry in the gallery
        var unfinishedUri: android.net.Uri? = null
        val tempFile = File(context.cacheDir, "temp_raw_${System.currentTimeMillis()}.dng")

        try {
            val sensorOrientation = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            val facing = characteristics.get(CameraCharacteristics.LENS_FACING) ?: CameraCharacteristics.LENS_FACING_BACK
            val isFront = facing == CameraCharacteristics.LENS_FACING_FRONT

            // Standard Camera2 formula: back camera (sensor + device) % 360, front camera (sensor - device + 360) % 360
            val photoRotation = if (isFront) {
                (sensorOrientation - deviceRotationDegrees + 360) % 360
            } else {
                (sensorOrientation + deviceRotationDegrees) % 360
            }

            val exifOrientation = when (photoRotation) {
                90 -> ExifInterface.ORIENTATION_ROTATE_90
                180 -> ExifInterface.ORIENTATION_ROTATE_180
                270 -> ExifInterface.ORIENTATION_ROTATE_270
                else -> ExifInterface.ORIENTATION_NORMAL
            }

            CameraDiagnostics.log("ORIENTATION", "Sensor: $sensorOrientation°, Device: $deviceRotationDegrees°, Calculated: $photoRotation°, ExifTag: $exifOrientation")
            Log.d(TAG, "Writing DNG: model=${Build.MODEL}, make=${Build.MANUFACTURER}, rotation=$photoRotation°, exifTag=$exifOrientation")

            // 1. Write the raw data with DngCreator (full matrix without cropping, and As-Shot WB)
            // The phone may report a different value range than it really sends (RawLevelFix); then the data is rescaled
            val blackLevel = characteristics.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN)?.getOffsetForIndex(0, 0) ?: 0
            val whiteLevel = characteristics.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL) ?: 0
            val levelScale = try {
                RawLevelFix.scaleFor(RawLevelFix.sample(image), blackLevel, whiteLevel)
            } catch (e: Exception) {
                Log.w(TAG, "RAW level check failed", e)
                1
            }
            if (levelScale != 1) {
                CameraDiagnostics.log(
                    "RAW_LEVELS",
                    "Data do not match the reported levels (black $blackLevel, white $whiteLevel): values scaled ×$levelScale"
                )
            }
            FileOutputStream(tempFile).use { fos ->
                DngCreator(characteristics, captureResult).use { dngCreator ->
                    dngCreator.setOrientation(exifOrientation)
                    dngCreator.setDescription("DNG Camera DNG")
                    if (levelScale == 1) {
                        dngCreator.writeImage(fos, image)
                    } else {
                        val data = RawLevelFix.scaled(image, levelScale, whiteLevel)
                        dngCreator.writeByteBuffer(fos, Size(image.width, image.height), data, 0)
                    }
                }
            }

            // 2. EXIF with the device's manufacturer and model
            try {
                val exif = ExifInterface(tempFile.absolutePath)
                exif.setAttribute(ExifInterface.TAG_ORIENTATION, exifOrientation.toString())
                exif.setAttribute(ExifInterface.TAG_MAKE, Build.MANUFACTURER)
                exif.setAttribute(ExifInterface.TAG_MODEL, Build.MODEL)
                exif.setAttribute(ExifInterface.TAG_SOFTWARE, "DNG Camera")
                exif.setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION, "DNG Camera")
                exif.saveAttributes()
            } catch (e: Exception) {
                Log.w(TAG, "ExifInterface saveAttributes failed", e)
            }

            val fileSize = tempFile.length()
            if (fileSize <= 0L) {
                throw IllegalStateException("DngCreator wrote an empty file (0 B).")
            }

            // 3. Publish to the chosen folder (DCIM or Pictures)/DNG Camera via MediaStore
            val directoryName = PhotoFolder.relativePath(context)
            val contentResolver = context.contentResolver
            val contentValues = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, MIME_TYPE_DNG)
                put(MediaStore.MediaColumns.SIZE, fileSize)
                put(MediaStore.MediaColumns.ORIENTATION, photoRotation)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.MediaColumns.RELATIVE_PATH, directoryName)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
            }

            val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, contentValues)
                ?: throw IllegalStateException("Could not create the MediaStore entry")
            unfinishedUri = uri

            contentResolver.openOutputStream(uri, "wt")?.use { os ->
                tempFile.inputStream().use { input ->
                    input.copyTo(os)
                }
                os.flush()
            } ?: throw IllegalStateException("Could not open the MediaStore stream: $uri")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val finishValues = ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }
                contentResolver.update(uri, finishValues, null, null)
            }

            unfinishedUri = null

            val formattedSize = formatFileSize(fileSize)
            Log.d(TAG, "DNG saved: $fileName ($formattedSize), profile: $profileName")
            Result.success(
                DngSaveResult(
                    fileName = fileName,
                    formattedSize = formattedSize,
                    uri = uri,
                    fullPath = "$directoryName/$fileName",
                    iso = iso,
                    exposureTimeFormatted = exposureTimeFormatted,
                    evOffsetFormatted = evOffsetFormatted,
                    lensLabel = lensLabel,
                    orientationDegrees = photoRotation
                )
            )
        } catch (e: Exception) {
            Log.e(TAG, "Writing the RAW DNG failed", e)
            unfinishedUri?.let { try { context.contentResolver.delete(it, null, null) } catch (_: Exception) {} }
            Result.failure(e)
        } finally {
            try { image.close() } catch (e: Exception) { Log.w(TAG, "Closing the Image buffer failed", e) }
            try { if (tempFile.exists()) tempFile.delete() } catch (_: Exception) {}
        }
    }

    private fun formatFileSize(bytes: Long): String {
        if (bytes <= 0) return "-- MB"
        val mb = bytes.toDouble() / (1024.0 * 1024.0)
        return String.format(Locale.US, "%.1f MB", mb)
    }
}