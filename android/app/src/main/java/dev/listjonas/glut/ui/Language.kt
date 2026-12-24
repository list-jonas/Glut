package dev.listjonas.glut.ui

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/** Language of the app: "" = system, "de", "en". Android 13+ keeps it in the system settings. */
object Language {
    private const val PREFS = "language"
    private var changed = false

    fun get(c: Context): String =
        if (Build.VERSION.SDK_INT >= 33) c.getSystemService(LocaleManager::class.java).applicationLocales.let { if (it.isEmpty) "" else it[0].language }
        else c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("tag", "").orEmpty()

    fun set(a: Activity, tag: String) {
        if (Build.VERSION.SDK_INT >= 33) {
            a.getSystemService(LocaleManager::class.java).applicationLocales = if (tag.isEmpty()) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(tag)
        } else {
            a.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("tag", tag).apply()
            a.recreate()
        }
    }

    /** For activities below Android 13. */
    fun wrap(base: Context): Context {
        if (Build.VERSION.SDK_INT >= 33) return base
        val tag = get(base)
        if (tag.isEmpty()) {
            // Back to the system's language: numbers follow the default locale.
            if (changed) { LocaleList.setDefault(Resources.getSystem().configuration.locales); changed = false }
            return base
        }
        val l = Locale.forLanguageTag(tag)
        Locale.setDefault(l)
        changed = true
        return base.createConfigurationContext(// Only the language: everything else has to keep following the system.
            Configuration().apply { fontScale = 0f; setLocales(LocaleList(l)) })
    }
}
