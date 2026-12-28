package com.consecity.stickerssonido.i18n

import android.app.Activity
import android.content.Context
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import com.consecity.stickerssonido.R

data class LanguageOption(
    val tag: String,
    val shortCode: String,
    val nativeName: String
)

/** Administra el idioma de la aplicación en los idiomas principales, con español por defecto. */
object AppLocaleManager {

    private const val PREFS_NAME = "app_locale_prefs"
    private const val KEY_LANG_TAG = "lang_tag"
    const val DEFAULT_TAG = "es"

    @Volatile
    private var pendingLocaleSwitch: Boolean = false

    fun consumeLocaleSwitchPending(): Boolean {
        val wasPending = pendingLocaleSwitch
        pendingLocaleSwitch = false
        return wasPending
    }

    val LANGUAGES: List<LanguageOption> = listOf(
        LanguageOption("es", "ES", "Español"),
        LanguageOption("en", "EN", "English"),
        LanguageOption("pt", "PT", "Português"),
        LanguageOption("fr", "FR", "Français"),
        LanguageOption("de", "DE", "Deutsch"),
        LanguageOption("it", "IT", "Italiano"),
        LanguageOption("ja", "JA", "日本語"),
        LanguageOption("ko", "KO", "한국어"),
        LanguageOption("zh-CN", "ZH", "中文 (简体)")
    )

    fun savedTag(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val stored = prefs.getString(KEY_LANG_TAG, null)
        return LANGUAGES.firstOrNull { it.tag.equals(stored, ignoreCase = true) }?.tag ?: DEFAULT_TAG
    }

    fun currentOption(context: Context): LanguageOption {
        val tag = savedTag(context)
        return LANGUAGES.firstOrNull { it.tag == tag } ?: LANGUAGES.first()
    }

    fun applySavedLocale(context: Context) {
        val tag = savedTag(context)
        val targetLocales = LocaleListCompat.forLanguageTags(tag)
        if (AppCompatDelegate.getApplicationLocales() != targetLocales) {
            AppCompatDelegate.setApplicationLocales(targetLocales)
        }
    }

    fun setLanguage(activity: Activity, tag: String) {
        val resolved = LANGUAGES.firstOrNull { it.tag.equals(tag, ignoreCase = true) }?.tag ?: DEFAULT_TAG
        activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LANG_TAG, resolved)
            .apply()
        val locales = LocaleListCompat.forLanguageTags(resolved)
        if (AppCompatDelegate.getApplicationLocales() != locales) {
            pendingLocaleSwitch = true
            AppCompatDelegate.setApplicationLocales(locales)
        }
    }

    fun showLanguageDialog(activity: Activity) {
        val cur = currentOption(activity)
        val curIndex = LANGUAGES.indexOfFirst { it.tag == cur.tag }.coerceAtLeast(0)
        val labels = LANGUAGES.map { "${it.shortCode} · ${it.nativeName}" }.toTypedArray()

        AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.lang_dialog_title))
            .setSingleChoiceItems(labels, curIndex) { dialog, which ->
                val chosen = LANGUAGES[which]
                dialog.dismiss()
                if (chosen.tag != cur.tag) {
                    setLanguage(activity, chosen.tag)
                }
            }
            .setNegativeButton(activity.getString(R.string.btn_cancel), null)
            .show()
    }
}
