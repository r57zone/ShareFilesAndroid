package com.r57zone.sharefiles

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/** Wendet die in der App gewählte Sprache an ("auto" = Systemsprache). */
object LocaleHelper {

    /** Reihenfolge wie in R.array.language_entries. */
    val codes = listOf(
        AppSettings.LANG_AUTO, "en", "ru", "zh-CN", "zh-TW", "es", "pt-BR",
        "fr", "de", "ja", "ar", "it", "ko", "tr"
    )

    fun wrap(base: Context): Context {
        val lang = AppSettings(base).language
        if (lang == AppSettings.LANG_AUTO) return base
        val locale = Locale.forLanguageTag(lang)
        Locale.setDefault(locale)
        val conf = Configuration(base.resources.configuration)
        conf.setLocale(locale)
        return base.createConfigurationContext(conf)
    }
}
