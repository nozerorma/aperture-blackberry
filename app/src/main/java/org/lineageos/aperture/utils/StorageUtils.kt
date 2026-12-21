/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.aperture.utils

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.location.Location
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.MediaStore
import androidx.preference.PreferenceManager
import androidx.camera.core.ImageCapture
import androidx.camera.video.MediaStoreOutputOptions
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Locale

object StorageUtils {
    private const val FILENAME_FORMAT = "yyyy-MM-dd-HH-mm-ss-SSS"
    private val STORAGE_DESTINATION = "${Environment.DIRECTORY_DCIM}/Camera"
    const val SAVE_TO_SD_CARD_KEY = "save_to_sd_card"

    /**
     * MediaStore volume name of a mounted removable SD card, or null when there is none.
     */
    fun sdCardVolumeName(context: Context): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val storageManager = context.getSystemService(StorageManager::class.java) ?: return null
        // MediaStore must also still know the volume, or insert() throws "Volume not found"
        val mediaStoreVolumes = MediaStore.getExternalVolumeNames(context)
        return storageManager.storageVolumes.firstOrNull {
            it.isRemovable && it.state == Environment.MEDIA_MOUNTED &&
                    it.mediaStoreVolumeName in mediaStoreVolumes
        }?.mediaStoreVolumeName
    }

    /** Below this much free space on the card, save to internal storage instead. */
    private const val MIN_SD_CARD_FREE_BYTES = 200L * 1024 * 1024

    /**
     * Volume new photos and videos go to: the SD card when the user picked it and it is mounted,
     * otherwise null (internal storage).
     */
    fun targetVolume(context: Context): String? {
        val wantSdCard = PreferenceManager.getDefaultSharedPreferences(context)
            .getBoolean(SAVE_TO_SD_CARD_KEY, false)
        if (!wantSdCard) return null
        val volume = sdCardVolumeName(context) ?: return null
        val freeBytes = runCatching {
            context.getSystemService(StorageManager::class.java).storageVolumes
                .first { it.mediaStoreVolumeName == volume }.directory
                ?.let { android.os.StatFs(it.path).availableBytes }
        }.getOrNull()
        // Card full (or free space unknown): fall back to internal storage
        return if (freeBytes != null && freeBytes >= MIN_SD_CARD_FREE_BYTES) volume else null
    }

    private fun imagesUri(volume: String?) = volume?.let {
        MediaStore.Images.Media.getContentUri(it)
    } ?: MediaStore.Images.Media.EXTERNAL_CONTENT_URI

    private fun videosUri(volume: String?) = volume?.let {
        MediaStore.Video.Media.getContentUri(it)
    } ?: MediaStore.Video.Media.EXTERNAL_CONTENT_URI

    /**
     * Returns a new ImageCapture.OutputFileOptions to use to store a photo
     */
    fun getPhotoMediaStoreOutputOptions(
        contentResolver: ContentResolver,
        metadata: ImageCapture.Metadata,
        mimeType: String,
        timestamp: Long,
        outputStream: OutputStream? = null,
        volume: String? = null,
    ): ImageCapture.OutputFileOptions {
        val contentValues = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, getTimeString(timestamp))
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, STORAGE_DESTINATION)
            }
            put(MediaStore.Images.Media.DATE_TAKEN, timestamp)
        }

        val outputFileOptions = outputStream?.let {
            ImageCapture.OutputFileOptions.Builder(it)
        } ?: ImageCapture.OutputFileOptions.Builder(
            contentResolver, imagesUri(volume),
            contentValues
        )
        return outputFileOptions
            .setMetadata(metadata)
            .build()
    }

    /**
     * Returns a new OutputFileOptions to use to store a MP4 video
     */
    fun getVideoMediaStoreOutputOptions(
        contentResolver: ContentResolver,
        timestamp: Long,
        location: Location?,
        volume: String? = null,
    ): MediaStoreOutputOptions {
        val contentValues = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, getTimeString(timestamp))
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, STORAGE_DESTINATION)
            }
        }

        return MediaStoreOutputOptions
            .Builder(contentResolver, videosUri(volume))
            .setContentValues(contentValues)
            .setLocation(location)
            .build()
    }

    /**
     * Creates a pending JPEG row in the camera folder, named like the photos CameraX stores. The caller
     * writes the bytes and then calls [publishPhoto].
     */
    fun insertPhoto(
        contentResolver: ContentResolver,
        mimeType: String,
        timestamp: Long,
        volume: String? = null,
    ): android.net.Uri? {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, getTimeString(timestamp))
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, STORAGE_DESTINATION)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            put(MediaStore.Images.Media.DATE_TAKEN, timestamp)
        }
        return contentResolver.insert(imagesUri(volume), values)
    }

    fun publishPhoto(contentResolver: ContentResolver, uri: android.net.Uri) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        }
    }

    private fun getTimeString(timestamp: Long): String {
        return SimpleDateFormat(FILENAME_FORMAT, Locale.US).format(timestamp)
    }
}
