package ru.puredata.tonedetector

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Одно срабатывание тихого или громкого оповещения.
 */
data class TriggerEvent(
    val timeMillis: Long,
    val alert: String,
    val band: String?,
    val volume: Float?
)

/**
 * Журнал срабатываний SF/SL. Хранится в SharedPreferences и переживает смерть процесса.
 */
object TriggerLog {

    private const val PREFS = "trigger_log"
    private const val KEY = "events"
    private const val LIMIT = 200

    private val events = mutableListOf<TriggerEvent>()
    private val listeners = mutableListOf<() -> Unit>()
    private var prefsReady = false
    private lateinit var appContext: Context

    /**
     * Загружает сохранённый журнал приложения.
     */
    @Synchronized
    fun init(context: Context) {

        if (prefsReady) {
            return
        }
        appContext = context.applicationContext
        val raw = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "").orEmpty()
        events.clear()
        raw.lineSequence().filter { it.isNotBlank() }.forEach { line ->
            val parts = line.split('\t')
            if (parts.size >= 2) {
                val time = parts[0].toLongOrNull() ?: return@forEach
                val band = parts.getOrNull(2)?.takeIf { it.isNotBlank() }
                val volume = parts.getOrNull(3)?.toFloatOrNull()
                events.add(TriggerEvent(time, parts[1], band, volume))
            }
        }
        prefsReady = true
        val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean("analyzed_frequency_labels", false)) {
            val legacy = PdChannels.bands.first { it.freqLabel == "196" }
            val oldBand = "${legacy.freqLabel} Гц"
            val newBand = "${legacy.sliders.first().presetA} Гц"
            events.indices.forEach { index ->
                if (events[index].band == oldBand) {
                    events[index] = events[index].copy(band = newBand)
                }
            }
            persist()
            prefs.edit().putBoolean("analyzed_frequency_labels", true).apply()
        }
    }

    /**
     * Добавляет срабатывание и сохраняет журнал.
     */
    @Synchronized
    fun add(alert: String, band: String?, volume: Float) {

        events.add(0, TriggerEvent(System.currentTimeMillis(), alert, band, volume))
        while (events.size > LIMIT) {
            events.removeAt(events.lastIndex)
        }
        persist()
        listeners.toList().forEach { it.invoke() }
    }

    /**
     * Удаляет все сохранённые срабатывания и обновляет экран журнала.
     */
    @Synchronized
    fun clear() {

        events.clear()
        persist()
        listeners.toList().forEach { it.invoke() }
    }

    /**
     * Возвращает копию журнала, новые записи сверху.
     */
    @Synchronized
    fun snapshot(): List<TriggerEvent> {
        return events.toList()
    }

    /**
     * Подписка экрана журнала на новые записи.
     */
    @Synchronized
    fun addListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    /**
     * Снимает подписку экрана журнала.
     */
    @Synchronized
    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    /**
     * Форматирует одну запись для экрана журнала.
     */
    fun format(event: TriggerEvent): String {

        val time = SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.getDefault()).format(Date(event.timeMillis))
        val alert = if (event.alert == PdChannels.SF) {
            "короткое"
        } else {
            "длинное"
        }
        val band = formatBand(event.band)
        val volume = event.volume?.let { "  ${formatVolume(it)}" }.orEmpty()
        return "$time  $alert  $band$volume"
    }

    /**
     * Убирает слово «полоса» из сохранённой подписи частоты.
     */
    private fun formatBand(band: String?): String {

        val text = band?.replace("полоса", "")?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
        return text.ifBlank { "не указана" }
    }

    /**
     * Показывает уровень рампы как 0.2, 0.4, 0.6, 0.8 или 1.
     */
    fun formatVolume(value: Float): String {

        val steps = listOf(0.2f, 0.4f, 0.6f, 0.8f, 1.0f)
        val snapped = steps.minBy { kotlin.math.abs(it - value) }
        return if (snapped >= 0.99f) {
            "1"
        } else {
            String.format(Locale.US, "%.1f", snapped)
        }
    }

    /**
     * Пишет журнал в SharedPreferences.
     */
    private fun persist() {

        if (!prefsReady) {
            return
        }
        val raw = events.joinToString("\n") { event ->
            "${event.timeMillis}\t${event.alert}\t${event.band.orEmpty()}\t${event.volume ?: ""}"
        }
        appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, raw).apply()
    }
}
