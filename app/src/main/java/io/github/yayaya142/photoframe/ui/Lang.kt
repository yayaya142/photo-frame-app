package io.github.yayaya142.photoframe.ui

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/** The app is in English on every tablet, whatever language the tablet itself uses. */
object Lang {
    fun wrap(base: Context): Context {
        val config = Configuration(base.resources.configuration)
        config.setLocale(of(base))
        config.setLayoutDirection(Locale.US)
        return base.createConfigurationContext(config)
    }

    /** British, Australian and other English tablets keep their own way of writing dates. */
    fun of(context: Context): Locale =
        context.resources.configuration.locales[0].takeIf { it.language == "en" } ?: Locale.US
}
