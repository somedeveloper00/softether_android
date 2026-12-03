package org.softether.android

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import java.util.Locale
import org.softether.android.directory.Relay

internal enum class AppLanguage(val tag: String, val selfName: String) {
    SYSTEM("", ""),
    ENGLISH("en", "English"),
    JAPANESE("ja", "日本語"),
    PERSIAN("fa", "فارسی"),
    RUSSIAN("ru", "Русский"),
    CHINESE_SIMPLIFIED("zh-Hans", "简体中文"),
    CHINESE_TRADITIONAL("zh-Hant", "繁體中文");

    fun save(context: Context) {
        context.getSharedPreferences("appearance", Context.MODE_PRIVATE)
            .edit().putString("language", tag).apply()
    }

    companion object {
        fun selected(context: Context): AppLanguage {
            val tag = context.getSharedPreferences("appearance", Context.MODE_PRIVATE)
                .getString("language", "")
            return entries.firstOrNull { it.tag == tag } ?: SYSTEM
        }

        fun localized(context: Context): Context {
            val choice = selected(context)
            if (choice == SYSTEM) return context
            val locale = Locale.forLanguageTag(choice.tag)
            val configuration = Configuration(context.resources.configuration)
            configuration.setLocales(LocaleList(locale))
            configuration.setLayoutDirection(locale)
            return context.createConfigurationContext(configuration)
        }
    }
}

private val countryCodesByName by lazy {
    Locale.getISOCountries().associateBy { Locale("", it).getDisplayCountry(Locale.ENGLISH) } +
        mapOf("Korea Republic of" to "KR", "Russian Federation" to "RU", "Viet Nam" to "VN",
            "Iran (ISLAMIC Republic Of)" to "IR", "Taiwan" to "TW")
}

internal fun Relay.flagCode(): String? = (countryCode ?: countryCodesByName[country])
    ?.takeIf { it.length == 2 && it.all { character -> character in 'A'..'Z' } }

internal fun Relay.displayCountry(locale: Locale): String {
    if (locale.language == "en") return country
    val code = flagCode() ?: return country
    val translated = Locale("", code).getDisplayCountry(locale)
    return translated.takeUnless { it.isBlank() || it == code } ?: country
}
