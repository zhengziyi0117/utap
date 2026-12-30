package dev.utap

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import androidx.core.content.edit
import dev.utap.data.AppI18n
import java.util.Locale

enum class AppLanguage(val tag: String, val nativeName: String) {
    SYSTEM("", ""),
    ZH_CN("zh-CN", "简体中文"),
    ZH_TW("zh-TW", "繁體中文"),
    EN("en", "English"),
    JA("ja", "日本語");

    companion object {
        fun fromTag(tag: String?): AppLanguage {
            val normalized = tag?.trim().orEmpty()
            if (normalized.isEmpty()) return SYSTEM
            return entries.firstOrNull { it.tag.equals(normalized, ignoreCase = true) }
                ?: fromLocale(Locale.forLanguageTag(normalized))
        }

        fun fromLocale(locale: Locale?): AppLanguage {
            if (locale == null || locale.language.isBlank()) return SYSTEM
            return when (AppI18n.resolve(locale)) {
                dev.utap.data.AppLang.ZH_TW -> ZH_TW
                dev.utap.data.AppLang.ZH_CN -> ZH_CN
                dev.utap.data.AppLang.JA -> JA
                dev.utap.data.AppLang.EN -> EN
            }
        }
    }
}

object AppLocaleManager {
    private const val PREFS_NAME = "utap"
    private const val KEY_APP_LANGUAGE = "appLanguage"

    fun currentLanguage(context: Context): AppLanguage {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val locales = context.getSystemService(LocaleManager::class.java)?.applicationLocales
            if (locales != null && !locales.isEmpty) {
                return AppLanguage.fromLocale(locales[0])
            }
            return AppLanguage.SYSTEM
        }
        val tag = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_APP_LANGUAGE, "")
        return AppLanguage.fromTag(tag)
    }

    private fun systemLocales(): LocaleList = Resources.getSystem().configuration.locales

    private fun systemPrimaryLocale(): Locale =
        systemLocales().let { if (!it.isEmpty) it[0] else Locale.getDefault() }

    fun activeLocale(context: Context): Locale {
        val selected = currentLanguage(context)
        if (selected != AppLanguage.SYSTEM) return Locale.forLanguageTag(selected.tag)
        return systemPrimaryLocale()
    }

    fun wrapContext(base: Context): Context {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            AppI18n.sync(activeLocale(base))
            return base
        }
        val tag = runCatching {
            base.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_APP_LANGUAGE, "")
                .orEmpty()
        }.getOrDefault("")
        val selected = AppLanguage.fromTag(tag)
        val targetLocales = if (selected == AppLanguage.SYSTEM) {
            systemLocales()
        } else {
            LocaleList(Locale.forLanguageTag(selected.tag))
        }
        val primary = if (!targetLocales.isEmpty) targetLocales[0] else Locale.getDefault()
        Locale.setDefault(primary)
        AppI18n.sync(primary)
        if (selected == AppLanguage.SYSTEM && base.resources.configuration.locales == targetLocales) {
            return base
        }
        val config = Configuration(base.resources.configuration)
        config.setLocales(targetLocales)
        return base.createConfigurationContext(config)
    }

    fun syncProcessLocale(context: Context) {
        AppI18n.sync(activeLocale(context))
    }

    fun localizedContext(context: Context): Context {
        val selected = currentLanguage(context)
        val targetLocales = if (selected == AppLanguage.SYSTEM) {
            systemLocales()
        } else {
            LocaleList(Locale.forLanguageTag(selected.tag))
        }
        val primary = if (!targetLocales.isEmpty) targetLocales[0] else Locale.getDefault()
        AppI18n.sync(primary)
        if (context.resources.configuration.locales == targetLocales) return context
        val config = Configuration(context.resources.configuration)
        config.setLocales(targetLocales)
        return context.createConfigurationContext(config)
    }

    fun setLanguage(context: Context, language: AppLanguage, activity: Activity? = null) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit {
            putString(KEY_APP_LANGUAGE, language.tag)
        }
        val targetLocale = if (language == AppLanguage.SYSTEM) {
            val sysLocales = Resources.getSystem().configuration.locales
            if (!sysLocales.isEmpty) sysLocales[0] else Locale.getDefault()
        } else {
            Locale.forLanguageTag(language.tag)
        }
        AppI18n.sync(targetLocale)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val localeList = if (language == AppLanguage.SYSTEM) {
                LocaleList.getEmptyLocaleList()
            } else {
                LocaleList.forLanguageTags(language.tag)
            }
            context.getSystemService(LocaleManager::class.java)?.applicationLocales = localeList
        } else {
            Locale.setDefault(targetLocale)
            activity?.recreate()
        }
    }

    fun findActivity(context: Context): Activity? {
        var current: Context? = context
        while (current is ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return null
    }
}
