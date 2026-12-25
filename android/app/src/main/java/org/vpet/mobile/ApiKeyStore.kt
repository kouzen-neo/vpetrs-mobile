package org.vpet.mobile

import android.content.Context

/** Keeps the AI API key in its own preferences file, which the backup rules exclude. */
object ApiKeyStore {
    private const val KEY = "ai_key"

    fun get(context: Context): String {
        // Older versions kept the key in the backed-up main preferences.
        val legacy = context.getSharedPreferences("vpet_prefs", Context.MODE_PRIVATE)
        legacy.getString(KEY, null)?.let { old ->
            if (!secrets(context).contains(KEY)) set(context, old)
            legacy.edit().remove(KEY).apply()
        }
        return secrets(context).getString(KEY, "") ?: ""
    }

    fun set(context: Context, value: String) {
        secrets(context).edit().putString(KEY, value).commit()
    }

    private fun secrets(context: Context) =
        context.getSharedPreferences("vpet_secrets", Context.MODE_PRIVATE)
}
