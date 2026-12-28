package ru.puredata.tonedetector

import android.content.Context

/**
 * Длительность пропуска микрофона на выход после оповещения.
 * Значение хранится в секундах и применяется к следующему пропуску.
 */
object MicPassthrough {

    const val DEFAULT_SECONDS = 60
    const val MIN_SECONDS = 1
    const val MAX_SECONDS = 300

    private const val PREFS = "mic_passthrough"
    private const val KEY = "duration_sec"
    private const val KEY_ENABLED = "enabled"

    /**
     * Читает сохранённую длительность или возвращает одну минуту.
     */
    fun loadSeconds(context: Context): Int {

        val stored = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(KEY, DEFAULT_SECONDS)
        return stored.coerceIn(MIN_SECONDS, MAX_SECONDS)
    }

    /**
     * Сохраняет длительность для следующего пропуска микрофона.
     */
    fun saveSeconds(context: Context, seconds: Int) {

        val value = seconds.coerceIn(MIN_SECONDS, MAX_SECONDS)
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY, value)
            .apply()
    }

    /**
     * Читает, разрешён ли пропуск микрофона после оповещения. По умолчанию включён.
     */
    fun isEnabled(context: Context): Boolean {

        return context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, true)
    }

    /**
     * Сохраняет, нужно ли после оповещения пускать микрофон на выход.
     */
    fun setEnabled(context: Context, enabled: Boolean) {

        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, enabled)
            .apply()
    }
}
