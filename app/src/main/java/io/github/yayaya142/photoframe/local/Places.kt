package io.github.yayaya142.photoframe.local

import android.content.Context
import android.location.Geocoder
import io.github.yayaya142.photoframe.data.Photo
import java.io.IOException
import java.util.Locale

/** Turns the coordinates of a device photo into a short name. */
object Places {
    /** Null: try again another time. "": this photo has no place. */
    @Suppress("DEPRECATION") // The replacement needs API 33 and only adds a callback.
    fun find(context: Context, photo: Photo, locale: Locale): String? {
        val at = LocalAlbums.coordinates(context, photo) ?: return ""
        if (!Geocoder.isPresent()) return null
        return try {
            val a = Geocoder(context, locale).getFromLocation(at[0], at[1], 1)?.firstOrNull() ?: return ""
            listOfNotNull(a.locality ?: a.subAdminArea ?: a.adminArea, a.countryName).distinct().joinToString(", ")
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            ""
        }
    }
}
