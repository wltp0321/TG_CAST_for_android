// SPDX-License-Identifier: AGPL-3.0-or-later
// Display language: Korean or English, chosen in the app (정보/About) or following the phone.
// Every text in the app is written as tr(korean, english); [mode] is Compose state, so changing it
// redraws every screen at once, and texts made outside the UI (notifications, errors, the
// connection record) pick up the language when they are made.
package org.tgcast.android

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale

object Lang {
    enum class Mode { SYSTEM, KO, EN }

    var mode by mutableStateOf(Mode.SYSTEM)
        private set

    /** Korean when chosen, or when following a phone set to Korean. */
    val korean: Boolean
        get() = when (mode) {
            Mode.KO -> true
            Mode.EN -> false
            Mode.SYSTEM -> Locale.getDefault().language == "ko"
        }

    private const val PREFS = "app"
    fun init(c: Context) {
        val v = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("lang", Mode.SYSTEM.name)
        mode = runCatching { Mode.valueOf(v!!) }.getOrDefault(Mode.SYSTEM)
    }

    fun set(c: Context, m: Mode) {
        mode = m
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("lang", m.name).apply()
    }

    /** For tests. */
    internal fun force(m: Mode) { mode = m }
}

/** The text in the current language. */
fun tr(ko: String, en: String): String = if (Lang.korean) ko else en
