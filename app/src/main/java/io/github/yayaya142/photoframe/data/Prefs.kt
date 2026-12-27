package io.github.yayaya142.photoframe.data

import android.content.Context
import android.content.SharedPreferences
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

enum class SourceType {
    NONE, GOOGLE, DEVICE_ALBUM, FOLDER, PICKED, ACCOUNT, NETWORK;
    /** Photos that live elsewhere and are downloaded and kept up to date by the app. */
    val synced get() = this == GOOGLE || this == ACCOUNT || this == NETWORK
}
enum class FitMode { PAIR, BLUR, FILL }
enum class Transition { FADE, SLIDE, ZOOM, BLACK, RANDOM, NONE }
enum class NightMode { OFF, DIM, CLOCK, BLACK }
enum class ClockSize { SMALL, MEDIUM, LARGE }
enum class ClockFont { THIN, CLASSIC, BOLD }
enum class ClockPlace { BOTTOM_START, BOTTOM_END, TOP_START, TOP_END, CENTER }

/** What is written over the photos, and how. */
data class Look(
    val clock: Boolean = false, val date: Boolean = false, val photoDate: Boolean = false, val place: Boolean = false,
    val font: ClockFont = ClockFont.THIN, val size: ClockSize = ClockSize.MEDIUM, val corner: ClockPlace = ClockPlace.BOTTOM_START,
)

/** Where the photos come from. [value] is a link, an album id or a folder address. */
data class Source(val type: SourceType, val value: String, val title: String) {
    /** Identifies the source in the database without storing the private link there. */
    val key: String get() = type.name + ":" + sha1(value)
}

/** Every setting of the app. Survives reboots and updates. */
class Prefs(context: Context) {
    val raw: SharedPreferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var sourceType by enum(SourceType.NONE)
    private var sourceValue by string("")
    private var sourceTitle by string("")
    var source: Source?
        get() = if (sourceType == SourceType.NONE) null else Source(sourceType, sourceValue, sourceTitle)
        set(v) {
            // One commit: a crash in between must not leave half a source behind.
            raw.edit()
                .putString("sourceType", (v?.type ?: SourceType.NONE).name)
                .putString("sourceValue", v?.value.orEmpty())
                .putString("sourceTitle", v?.title.orEmpty())
                .commit()
        }

    var intervalSec by int(15)
    var transition by enum(Transition.FADE)
    var motion by bool(true)
    var fit by enum(FitMode.PAIR)

    var showClock by bool(true)
    var showDate by bool(true)
    var showPhotoDate by bool(true)
    var showPlace by bool(true)
    var clockFont by enum(ClockFont.THIN)
    var clockSize by enum(ClockSize.MEDIUM)
    var clockPlace by enum(ClockPlace.BOTTOM_START)

    val look get() = Look(showClock, showDate, showPhotoDate, showPlace, clockFont, clockSize, clockPlace)

    var cacheMb by int(2048)

    var nightMode by enum(NightMode.OFF)
    var nightStartMin by int(23 * 60)
    var nightEndMin by int(7 * 60)
    var startOnBoot by bool(false)

    var lastSyncOk by long(0)
    var lastSyncTry by long(0)
    /** Name of a [io.github.yayaya142.photoframe.sync.SyncError], "" when the last sync was fine. */
    var lastSyncError by string("")
    /** Fingerprint of a suspiciously large removal that waits for a second confirmation. */
    var pendingRemoval by string("")
    var lastUpdateCheck by long(0)
    var updateVersion by string("")
    var hintShown by bool(false)

    private fun bool(d: Boolean) = pref({ raw.getBoolean(it, d) }, { k, v -> raw.edit().putBoolean(k, v).apply() })
    private fun int(d: Int) = pref({ raw.getInt(it, d) }, { k, v -> raw.edit().putInt(k, v).apply() })
    private fun long(d: Long) = pref({ raw.getLong(it, d) }, { k, v -> raw.edit().putLong(k, v).apply() })
    private fun string(d: String) = pref({ raw.getString(it, d) ?: d }, { k, v -> raw.edit().putString(k, v).apply() })
    private inline fun <reified T : Enum<T>> enum(d: T) = pref(
        // An unknown name (after a downgrade, for example) falls back to the default.
        { k -> raw.getString(k, null)?.let { n -> enumValues<T>().firstOrNull { it.name == n } } ?: d },
        { k, v -> raw.edit().putString(k, v.name).apply() },
    )

    private fun <T> pref(get: (String) -> T, set: (String, T) -> Unit) = object : ReadWriteProperty<Any?, T> {
        override fun getValue(thisRef: Any?, property: KProperty<*>) = get(property.name)
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: T) = set(property.name, value)
    }
}

fun sha1(text: String): String = java.security.MessageDigest.getInstance("SHA-1")
    .digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
