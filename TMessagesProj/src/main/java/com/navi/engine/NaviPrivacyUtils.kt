package com.navi.engine

import android.content.Context
import androidx.exifinterface.media.ExifInterface
import java.io.File

object NaviPrivacyUtils {
    private val SENSITIVE_EXIF_TAGS = arrayOf(
        ExifInterface.TAG_GPS_LATITUDE,
        ExifInterface.TAG_GPS_LATITUDE_REF,
        ExifInterface.TAG_GPS_LONGITUDE,
        ExifInterface.TAG_GPS_LONGITUDE_REF,
        ExifInterface.TAG_GPS_ALTITUDE,
        ExifInterface.TAG_GPS_ALTITUDE_REF,
        ExifInterface.TAG_GPS_TIMESTAMP,
        ExifInterface.TAG_GPS_DATESTAMP,
        ExifInterface.TAG_MAKE,
        ExifInterface.TAG_MODEL,
        ExifInterface.TAG_SOFTWARE,
        ExifInterface.TAG_DATETIME,
        ExifInterface.TAG_DATETIME_ORIGINAL,
        ExifInterface.TAG_DATETIME_DIGITIZED,
        ExifInterface.TAG_ARTIST,
        ExifInterface.TAG_USER_COMMENT
    )

    @JvmStatic
    fun stripExifIfEnabled(context: Context, filePath: String?): Boolean {
        if (filePath.isNullOrBlank() || !NaviConfig.isStripExifEnabled(context)) return false
        val file = File(filePath)
        if (!file.exists() || !file.canWrite()) return false
        return try {
            val exif = ExifInterface(filePath)
            for (tag in SENSITIVE_EXIF_TAGS) {
                exif.setAttribute(tag, null)
            }
            exif.saveAttributes()
            true
        } catch (_: Exception) {
            false
        }
    }

    @JvmStatic
    fun panicWipe(context: Context) {
        NaviDatabase.getInstance(context).panicWipe()
    }
}
