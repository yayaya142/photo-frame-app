package io.github.yayaya142.photoframe.ui

import android.content.Context
import android.content.res.Configuration
import io.github.yayaya142.photoframe.data.Prefs
import java.util.Locale

/** The language chosen in the settings, on every Android version. */
object Lang {
    fun wrap(base: Context): Context {
        val tag = Prefs(base).language
        if (tag.isEmpty()) return base
        val locale = Locale.forLanguageTag(tag)
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        config.setLayoutDirection(locale)
        return base.createConfigurationContext(config)
    }

    fun of(context: Context): Locale = context.resources.configuration.locales[0]
}
