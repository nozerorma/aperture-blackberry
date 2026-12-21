/*
 * SPDX-FileCopyrightText: Arco (github.com/giannoccarol/cityman-camera) contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 *
 * One multi-frame photo through CameraX: see arco/README.md for the design and what it relies on.
 */

package org.lineageos.aperture.arco

import android.app.ActivityManager
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.location.Location
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.view.LifecycleCameraController
import androidx.core.content.ContextCompat
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.lineageos.aperture.ext.camera2CameraControl
import org.lineageos.aperture.utils.StorageUtils

/**
 * Takes one multi-frame photo with the controller's ImageCapture, which must be bound with the RAW output
 * format:
 *
 * 1. A DNG at the camera's own auto exposure gives the white balance, the lens shading map and the ISO.
 * 2. [BurstPlanner] picks ISO, exposure and frame count (under-exposed to protect highlights).
 * 3. AE is switched off and AWB locked through Camera2 options, and the burst is taken frame by frame in
 *    memory; each frame is merged on the GPU as it arrives.
 * 4. The digital gain that brings the result back to the metering frame's brightness is measured from the
 *    pixels of both (the DNG header's exposure is not reliable), then the image is finished, encoded and saved.
 *
 * The Camera2 options Aperture had set (manual exposure, focus, white balance) are saved first and put back
 * at the end; manual ISO and shutter are used as the plan.
 */
@androidx.annotation.OptIn(ExperimentalCamera2Interop::class, ExperimentalGetImage::class)
class ArcoBurst(
    private val context: Context,
    private val controller: LifecycleCameraController,
    private val engine: ArcoEngine,
) {
    private val executor = ContextCompat.getMainExecutor(context)

    /** Takes and saves the photo. Throws when it cannot (the caller reports it). */
    suspend fun capture(location: Location?, zoomRatio: Float): Uri {
        val t0 = SystemClock.elapsedRealtime()
        val info = controller.cameraInfo ?: error("camera not ready")
        val c2info = Camera2CameraInfo.from(info)
        val c2 = controller.camera2CameraControl ?: error("no Camera2 control")
        val saved = c2.getCaptureRequestOptions()
        val meterFile = File(context.cacheDir, "arco_meter.dng")
        try {
            // 1. Metering frame, at whatever the camera and the user have set.
            takeFile(meterFile)
            val meter = withContext(Dispatchers.IO) { DngReader.read(meterFile) }
            val meterClipped = withContext(Dispatchers.IO) { meterStats(meterFile, meter) }
            Log.i(TAG, "meter: ISO ${meter.iso}, ${meter.exposureNs / 1000} us (header), neutral ${meter.neutral.toList()}, " +
                "${meter.shading?.let { "${it.columnCount}x${it.rowCount} shading" } ?: "no shading"}, clipped ${"%.3f".format(meterClipped)}, " +
                "${SystemClock.elapsedRealtime() - t0} ms")

            // 2. Plan.
            val isoRange = c2info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
            val expRange = c2info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
            val maxAnalog = c2info.getCameraCharacteristic(CameraCharacteristics.SENSOR_MAX_ANALOG_SENSITIVITY)
            val ois = c2info.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
                ?.contains(CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON) == true
            val front = c2info.getCameraCharacteristic(CameraCharacteristics.LENS_FACING) == CameraMetadata.LENS_FACING_FRONT
            val isoMin = isoRange?.lower ?: 100
            // The HAL applies at most the analog maximum to RAW frames (asked 3000, got 1600 on the KEY2).
            val isoMax = isoRange?.let { r -> maxAnalog?.coerceIn(r.lower, r.upper) ?: r.upper } ?: 800
            val manual = manualExposure(saved, meter)
            val plan = BurstPlanner.plan(
                PlanInput(
                    isoMin = isoMin, isoMax = isoMax,
                    exposureMinNs = expRange?.lower ?: 100_000L, exposureMaxNs = expRange?.upper ?: 1_000_000_000L,
                    autoIso = meter.iso.coerceIn(isoMin, isoMax), autoExposureNs = max(meter.exposureNs, 1L),
                    manual = manual, clipped = meterClipped, rawWidth = meter.width, front = front, ois = ois,
                ),
            ).copy(shortFrames = 0, shortExposureNs = 0) // no highlight frames in this version
            Log.i(TAG, "plan: ${plan.frames} x ISO ${plan.iso} ${plan.exposureNs / 1000} us, planned gain ${plan.gain}, underEv ${plan.underEv}" +
                (if (manual != null) " (manual)" else ""))

            // 3. Burst with fixed exposure and white balance.
            val burstOptions = CaptureRequestOptions.Builder()
                .setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
                .setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, plan.iso)
                .setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, plan.exposureNs)
                .setCaptureRequestOption(CaptureRequest.SENSOR_FRAME_DURATION, plan.exposureNs)
                .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, true)
                .build()
            c2.addCaptureRequestOptions(burstOptions).await()
            delay(SETTLE_MS) // the repeating request has to carry the new values before the first frame
            val gains = ArcoColor.gainValues(meter.neutral)
            val pending = ArrayList<CompletableDeferred<Unit>>()
            var rotation = 0
            for (i in 0 until plan.frames) {
                // A frame the GPU side could not merge ends the burst early; its error surfaces when we await below.
                if (pending.any { it.isCompleted && it.getCompletionExceptionOrNull() != null }) break
                val image = takeFrame()
                if (image.format != ImageFormat.RAW_SENSOR) {
                    image.close()
                    throw IllegalStateException("CameraX returned format ${image.format}, not RAW_SENSOR")
                }
                if (i == 0) rotation = image.imageInfo.rotationDegrees
                val done = CompletableDeferred<Unit>()
                pending += done
                val first = i == 0
                val rot = rotation
                // Merge on the GPU thread while the next frame is being captured.
                engine.runAsync(done) { p ->
                    try {
                        if (first) {
                            val s = beginBurst(p, image, meter, meterFile, plan, rot, zoomRatio, c2info, manual != null)
                            Log.i(TAG, "begin: gain ${s.gain} (planned ${plan.gain}), AE mean ${"%.3f".format(s.aeMean)}, rotation ${s.rotation}, ${image.width}x${image.height}")
                        }
                        p.addFrame(image.image!!)
                    } finally {
                        image.close()
                    }
                }
            }
            pending.forEach { it.await() }
            Log.i(TAG, "frames merged: ${SystemClock.elapsedRealtime() - t0} ms")

            // 4. Finish, encode, save.
            val finished = engine.run { it.finish(ArcoColor.gains(meter.neutral), ArcoColor.transform(gains), meter.shading) }
            val jpeg = withContext(Dispatchers.Default) {
                ByteArrayOutputStream(finished.width * finished.height / 3).also {
                    ParallelJpeg.encodeNv21(finished.nv21, finished.width, finished.height, 95, it)
                }.toByteArray()
            }
            val uri = withContext(Dispatchers.IO) { save(jpeg, finished.width, finished.height, plan, meter, location, front) }
            Log.i(TAG, "saved $uri, ${SystemClock.elapsedRealtime() - t0} ms in total")
            return uri
        } catch (t: Throwable) {
            runCatching { engine.run { it.abort() } }
            throw t
        } finally {
            withContext(NonCancellable) {
                runCatching { c2.setCaptureRequestOptions(saved).await() }
                meterFile.delete()
            }
        }
    }

    // ---- GPU side ---------------------------------------------------------------------------

    private fun beginBurst(
        p: MultiFrameProcessor, image: ImageProxy, meter: DngInfo, meterFile: File, plan: BurstPlan,
        rotation: Int, zoom: Float, c2info: Camera2CameraInfo, manual: Boolean,
    ): BurstSetup {
        val frame = image.planes[0]
        // Digital gain: how much brighter the metering frame was than a burst frame, measured on the pixels.
        val measured = if (manual) null else RandomAccessFile(meterFile, "r").use { raf ->
            val m = raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, raf.length())
            RawStats.ratio(
                m, meter.rawOffset.toInt(), meter.rowStride,
                frame.buffer, 0, frame.rowStride, image.width, image.height, meter.black.average().toFloat(), meter.white,
            )
        }
        val gain = (measured ?: plan.gain.toDouble()).coerceIn(1.0, 64.0).toFloat()
        // Brightness of the metering frame (the camera's own auto exposure), as a share of the sensor's range.
        val aeMean = if (manual) 0f else RandomAccessFile(meterFile, "r").use { raf ->
            val m = raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, raf.length())
            (RawStats.mean(m, meter.rowStride.let { meter.rawOffset.toInt() }, meter.rowStride, meter.width, meter.height, meter.black.average().toFloat()) /
                (meter.white - meter.black.average().toFloat())).toFloat()
        }
        val active = c2info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        val setup = BurstSetup(
            width = image.width, height = image.height, chanAt = meter.chanAt, black = meter.black, white = meter.white,
            gain = gain, rotation = rotation, iso = plan.iso, options = ProcessingOptions(), frames = plan.frames,
            underEv = plan.underEv.coerceIn(0.4f, 1.6f),
            zoom = zoom, shortFrames = 0, aeMean = aeMean,
            crop = if (active != null && image.width == active.width() && image.height == active.height()) 0 else 16,
        )
        p.begin(setup)
        return setup
    }

    private fun meterStats(file: File, meter: DngInfo): Float = RandomAccessFile(file, "r").use { raf ->
        val m = raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, raf.length())
        RawStats.clippedShare(m, meter.rawOffset.toInt(), meter.rowStride, meter.width, meter.height, meter.black.average().toFloat(), meter.white)
    }

    // ---- capture ----------------------------------------------------------------------------

    private suspend fun takeFile(file: File) = suspendCancellableCoroutine<Unit> { cont ->
        controller.takePicture(
            ImageCapture.OutputFileOptions.Builder(file).build(), executor,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) = cont.resume(Unit)
                override fun onError(exc: ImageCaptureException) = cont.resumeWithException(exc)
            },
        )
    }

    private suspend fun takeFrame(): ImageProxy = suspendCancellableCoroutine { cont ->
        controller.takePicture(
            executor,
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    if (cont.isActive) cont.resume(image) else image.close()
                }

                override fun onError(exc: ImageCaptureException) = cont.resumeWithException(exc)
            },
        )
    }

    /** ISO and exposure the user set in Aperture's manual controls, or null when exposure is automatic. */
    private fun manualExposure(options: CaptureRequestOptions, meter: DngInfo): Pair<Int, Long>? {
        val ae = options.getCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE)
        if (ae != CameraMetadata.CONTROL_AE_MODE_OFF) return null
        val iso = options.getCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY) ?: meter.iso
        val exp = options.getCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME) ?: meter.exposureNs
        return iso to exp
    }

    // ---- saving -----------------------------------------------------------------------------

    private fun save(jpeg: ByteArray, w: Int, h: Int, plan: BurstPlan, meter: DngInfo, location: Location?, front: Boolean): Uri {
        val resolver = context.contentResolver
        val now = System.currentTimeMillis()
        val uri = StorageUtils.insertPhoto(resolver, "image/jpeg", now, StorageUtils.targetVolume(context)) ?: error("MediaStore insert failed")
        try {
            resolver.openOutputStream(uri)?.use { it.write(jpeg) } ?: error("cannot open $uri")
            resolver.openFileDescriptor(uri, "rw")?.use { fd ->
                val exif = ExifInterface(fd.fileDescriptor)
                val stamp = java.text.SimpleDateFormat("yyyy:MM:dd HH:mm:ss", java.util.Locale.US).format(java.util.Date(now))
                exif.setAttribute(ExifInterface.TAG_MAKE, android.os.Build.MANUFACTURER)
                exif.setAttribute(ExifInterface.TAG_MODEL, android.os.Build.MODEL)
                exif.setAttribute(ExifInterface.TAG_SOFTWARE, "Aperture + Arco multi-frame (${plan.frames} frames)")
                exif.setAttribute(ExifInterface.TAG_DATETIME, stamp)
                exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, stamp)
                exif.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
                exif.setAttribute(ExifInterface.TAG_IMAGE_WIDTH, w.toString())
                exif.setAttribute(ExifInterface.TAG_IMAGE_LENGTH, h.toString())
                exif.setAttribute(ExifInterface.TAG_ISO_SPEED_RATINGS, plan.iso.toString())
                exif.setAttribute(ExifInterface.TAG_EXPOSURE_TIME, String.format(java.util.Locale.US, "%.6f", plan.exposureNs / 1e9))
                location?.let { exif.setGpsInfo(it) }
                exif.saveAttributes()
            }
            StorageUtils.publishPhoto(resolver, uri)
            return uri
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
    }

    companion object {
        private const val TAG = "ArcoBurst"
        private const val SETTLE_MS = 500L

        /** Whether the phone's GPU runs the merge (OpenGL ES 3.1 compute shaders). */
        fun gpuSupported(context: Context): Boolean {
            val v = context.getSystemService(ActivityManager::class.java).deviceConfigurationInfo.reqGlEsVersion
            return v >= 0x30001
        }
    }
}
