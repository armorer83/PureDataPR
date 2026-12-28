package ru.puredata.tonedetector

import android.content.Context

/**
 * Включение анализа отдельных частотных полос.
 * По умолчанию все полосы включены, как до появления флажков.
 */
object BandEnable {

    private const val PREFS = "band_enable"

    /**
     * Читает сохранённый флажок полосы. Если записи нет, полоса включена.
     */
    fun isEnabled(context: Context, freqLabel: String): Boolean {

        return context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(freqLabel, true)
    }

    /**
     * Сохраняет, нужно ли анализировать полосу.
     */
    fun setEnabled(context: Context, freqLabel: String, enabled: Boolean) {

        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(freqLabel, enabled)
            .apply()
    }
}
