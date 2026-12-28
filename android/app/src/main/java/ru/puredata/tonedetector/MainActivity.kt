package ru.puredata.tonedetector

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

/**
 * Главный экран: частота, анализ, счётчики и последние строки журнала.
 * Слайдеры открываются кнопкой «Настройка», журнал — кнопкой «Лог срабатываний».
 */
class MainActivity : AppCompatActivity() {

    private lateinit var freqText: TextView
    private lateinit var analysisText: TextView
    private lateinit var enableButton: ImageButton
    private lateinit var mainPanel: View
    private lateinit var settingsPanel: ScrollView
    private lateinit var logPanel: ScrollView

    private val sliderViews = mutableMapOf<String, Pair<SeekBar, TextView>>()
    private val counterViews = mutableMapOf<String, TextView>()
    private val counterRows = mutableMapOf<String, View>()
    private val counterLabels = mutableMapOf<String, TextView>()
    private val bandTitles = mutableMapOf<String, TextView>()
    private val lastCounters = mutableMapOf<String, Int>()

    companion object {
        private var activeActivity: java.lang.ref.WeakReference<MainActivity>? = null

        /**
         * Закрывает экран приложения и удаляет его задачу из списка недавних.
         */
        fun closeApp(context: android.content.Context) {
            val activity = activeActivity?.get()
            if (activity != null && !activity.isDestroyed) {
                activity.finishAndRemoveTask()
            } else {
                val manager = context.getSystemService(android.app.ActivityManager::class.java)
                manager.appTasks.forEach { task -> task.finishAndRemoveTask() }
            }
        }
    }
    private var lastFreqText = "Частота: — Гц"
    private var showingSettings = false
    private var showingLog = false
    private var suppressUi = false

    private val floatListener = PdBridge.FloatListener { source, value ->
        runOnUiThread { onPdFloat(source, value) }
    }
    private val statusListener = PdBridge.StatusListener {
        runOnUiThread { refreshAnalysisUi() }
    }
    private val logListener = {
        runOnUiThread {
            renderLastLogLines()
            if (showingLog) {
                renderLog()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        activeActivity = java.lang.ref.WeakReference(this)
        TriggerLog.init(this)
        bindScreen()

        PdBridge.addFloatListener(floatListener)
        PdBridge.addStatusListener(statusListener)
        TriggerLog.addListener(logListener)

        requestNeededPermissions()
    }

    override fun onDestroy() {
        if (activeActivity?.get() === this) {
            activeActivity = null
        }
        PdBridge.removeFloatListener(floatListener)
        PdBridge.removeStatusListener(statusListener)
        TriggerLog.removeListener(logListener)
        if (isFinishing) {
            stopService(Intent(this, PdEngineService::class.java))
        }
        super.onDestroy()
    }

    /**
     * Меняет только раскладку. Движок, анализ, счётчики и журнал не сбрасываются.
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bindScreen()
    }

    /**
     * Собирает текущую портретную или альбомную раскладку и возвращает сохранённые значения.
     */
    private fun bindScreen() {

        setContentView(R.layout.activity_main)
        freqText = findViewById(R.id.freqText)
        analysisText = findViewById(R.id.analysisText)
        enableButton = findViewById(R.id.btnEnable)
        mainPanel = findViewById(R.id.mainPanel)
        settingsPanel = findViewById(R.id.settingsPanel)
        logPanel = findViewById(R.id.logPanel)

        sliderViews.clear()
        counterViews.clear()
        counterRows.clear()
        counterLabels.clear()
        bandTitles.clear()
        buildCounters()
        buildSliders()
        bindPassthroughControls()
        bindControls()
        freqText.text = lastFreqText
        refreshAnalysisUi()
        renderLastLogLines()
        showPanel(showingSettings, showingLog)
        if (showingLog) {
            renderLog()
        }
    }

    /**
     * Показывает на главном экране панель счётчиков как на ControlPanel.pd.
     */
    private fun buildCounters() {

        val container = findViewById<LinearLayout>(R.id.countersContainer)
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        PdChannels.counterPanelBands.forEach { band ->
            val labels = LinearLayout(this)
            labels.orientation = LinearLayout.HORIZONTAL
            labels.setPadding(0, if (landscape) 4 else 10, 0, 2)
            val values = LinearLayout(this)
            values.orientation = LinearLayout.HORIZONTAL
            values.setPadding(0, 0, 0, if (landscape) 2 else 4)

            band.counterNames.forEach { name ->
                val label = TextView(this)
                label.text = "r ${band.displayIdentifier(name, PdBridge.bandFrequency(band))}"
                counterLabels[name] = label
                label.textSize = if (landscape) 10f else 11f
                label.typeface = Typeface.MONOSPACE
                label.gravity = Gravity.CENTER
                label.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)

                val value = TextView(this)
                value.text = (lastCounters[name] ?: 0).toString()
                value.textSize = if (landscape) 14f else 16f
                value.typeface = Typeface.MONOSPACE
                value.gravity = Gravity.CENTER
                value.setBackgroundResource(R.drawable.counter_box)
                val valueParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                valueParams.setMargins(2, 0, 2, 0)
                value.layoutParams = valueParams

                labels.addView(label)
                values.addView(value)
                counterViews[name] = value
            }

            val row = LinearLayout(this)
            row.orientation = LinearLayout.VERTICAL
            row.addView(labels)
            row.addView(values)
            row.visibility = if (BandEnable.isEnabled(this, band.freqLabel)) View.VISIBLE else View.GONE
            container.addView(row)
            counterRows[band.freqLabel] = row
        }
    }

    /**
     * Строит слайдеры частоты и порогов на экране настройки.
     */
    private fun buildSliders() {

        val container = findViewById<LinearLayout>(R.id.bandsContainer)
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (landscape) {
            PdChannels.bands.chunked(2).forEachIndexed { index, pair ->
                if (index > 0) {
                    container.addView(bandSeparator())
                }
                val row = LinearLayout(this)
                row.orientation = LinearLayout.HORIZONTAL
                pair.forEach { band ->
                    val column = LinearLayout(this)
                    column.orientation = LinearLayout.VERTICAL
                    column.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    column.setPadding(8, 0, 8, 0)
                    addBandSliders(column, band)
                    row.addView(column)
                }
                container.addView(row)
            }
        } else {
            PdChannels.bands.forEachIndexed { index, band ->
                if (index > 0) {
                    container.addView(bandSeparator())
                }
                addBandSliders(container, band)
            }
        }
    }

    /**
     * Рисует горизонтальную линию между секциями полос.
     */
    private fun bandSeparator(): View {

        val line = View(this)
        line.setBackgroundColor(0xFFB0B0B0.toInt())
        val params = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 2)
        params.setMargins(0, 12, 0, 4)
        line.layoutParams = params
        return line
    }

    /**
     * Добавляет заголовок полосы, флажок анализа и слайдеры в указанный контейнер.
     */
    private fun addBandSliders(container: LinearLayout, band: BandSpec) {

        val header = LinearLayout(this)
        header.orientation = LinearLayout.HORIZONTAL
        header.gravity = Gravity.CENTER_VERTICAL
        header.setPadding(0, 12, 0, 4)

        val title = TextView(this)
        title.text = "полоса ${PdBridge.bandFrequency(band)} Гц"
        bandTitles[band.freqLabel] = title
        title.textSize = 18f
        title.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)

        val check = CheckBox(this)
        check.text = "Анализ"
        check.isChecked = BandEnable.isEnabled(this, band.freqLabel)
        check.setOnCheckedChangeListener { _, isChecked ->
            if (!suppressUi) {
                resetBandCounters(band.freqLabel)
                BandEnable.setEnabled(this, band.freqLabel, isChecked)
                if (PdBridge.engineStarted) {
                    PdBridge.setBandEnabled(band.freqLabel, isChecked)
                }
                refreshCounterRows()
            }
        }

        header.addView(title)
        header.addView(check)
        container.addView(header)

        band.sliders.forEach { spec ->
            val current = PdBridge.sliderValue(spec)
            val label = TextView(this)
            label.text = sliderLabel(band, spec, current)
            container.addView(label)

            val seek = SeekBar(this)
            seek.max = spec.max - spec.min
            seek.progress = current - spec.min
            seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val value = spec.min + progress
                    if (fromUser && !suppressUi) {
                        PdBridge.setSliderValue(spec.receiveName, value)
                    }
                    if (spec == band.sliders.first()) {
                        refreshBandLabels(band)
                    } else {
                        label.text = sliderLabel(band, spec, PdBridge.sliderValue(spec))
                    }
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) {
                }

                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                }
            })
            container.addView(seek)
            sliderViews[spec.receiveName] = seek to label
        }
    }

    /**
     * Формирует подпись ползунка по текущей анализируемой частоте полосы.
     */
    private fun sliderLabel(band: BandSpec, spec: SliderSpec, value: Int): String {
        val name = if (spec.receiveName.startsWith("F")) {
            band.displayIdentifier(spec.label, PdBridge.bandFrequency(band))
        } else {
            spec.label
        }
        return "$name: $value"
    }

    /**
     * Обновляет подписи полосы на главном экране и в настройках.
     */
    private fun refreshBandLabels(band: BandSpec) {
        val frequency = PdBridge.bandFrequency(band)
        bandTitles[band.freqLabel]?.text = "полоса $frequency Гц"
        band.counterNames.forEach { name ->
            counterLabels[name]?.text = "r ${band.displayIdentifier(name, frequency)}"
        }
        band.sliders.forEach { spec ->
            sliderViews[spec.receiveName]?.second?.text = sliderLabel(band, spec, PdBridge.sliderValue(spec))
        }
    }

    /**
     * Добавляет на экран настройки выключатель и длительность пропуска микрофона.
     */
    private fun bindPassthroughControls() {

        val bands = findViewById<LinearLayout>(R.id.bandsContainer)
        val parent = bands.parent as LinearLayout
        val enabled = MicPassthrough.isEnabled(this)
        val toggle = CheckBox(this)
        toggle.text = "Пропуск звука с микрофона после оповещения"
        toggle.textSize = 16f
        toggle.isChecked = enabled
        toggle.setPadding(0, 8, 0, 4)
        toggle.setOnCheckedChangeListener { _, isChecked ->
            if (!suppressUi) {
                MicPassthrough.setEnabled(this, isChecked)
                if (PdBridge.engineStarted) {
                    PdBridge.setMicPassthroughEnabled(isChecked)
                }
            }
        }

        val note = TextView(this)
        note.text = getString(R.string.passthrough_note)
        note.textSize = 14f
        note.setPadding(0, 0, 0, 4)

        val seconds = MicPassthrough.loadSeconds(this)
        val label = TextView(this)
        label.text = "Пропуск звука с микрофона после оповещения, с: $seconds"
        label.textSize = 16f
        label.setPadding(0, 8, 0, 4)

        val seek = SeekBar(this)
        seek.max = MicPassthrough.MAX_SECONDS - MicPassthrough.MIN_SECONDS
        seek.progress = seconds - MicPassthrough.MIN_SECONDS
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val value = MicPassthrough.MIN_SECONDS + progress
                label.text = "Пропуск звука с микрофона после оповещения, с: $value"
                if (fromUser && !suppressUi) {
                    MicPassthrough.saveSeconds(this@MainActivity, value)
                    if (PdBridge.engineStarted) {
                        PdBridge.setMicPassthroughSeconds(value)
                    }
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
            }
        })

        val insertAt = parent.indexOfChild(bands)
        parent.addView(toggle, insertAt)
        parent.addView(note, insertAt + 1)
        parent.addView(label, insertAt + 2)
        parent.addView(seek, insertAt + 3)
    }

    /**
     * Обнуляет счётчики полосы на экране и в патче.
     */
    private fun resetBandCounters(freqLabel: String) {

        val band = PdChannels.bands.first { it.freqLabel == freqLabel }
        band.counterNames.forEach { name ->
            lastCounters[name] = 0
            counterViews[name]?.text = "0"
        }
        if (PdBridge.engineStarted) {
            PdBridge.resetBandCounters(freqLabel)
        }
    }

    /**
     * Прячет строку счётчиков выключенной полосы и показывает строку включённой.
     */
    private fun refreshCounterRows() {

        PdChannels.counterPanelBands.forEach { band ->
            val row = counterRows[band.freqLabel] ?: return@forEach
            row.visibility = if (BandEnable.isEnabled(this, band.freqLabel)) View.VISIBLE else View.GONE
        }
    }

    /**
     * Вешает включение анализа, журнал и кнопку настройки.
     */
    private fun bindControls() {

        enableButton.setOnClickListener {
            toggleAnalysis()
        }
        findViewById<Button>(R.id.btnSettings).setOnClickListener {
            showPanel(settings = true, log = false)
        }
        findViewById<Button>(R.id.btnCloseSettings).setOnClickListener {
            showPanel(settings = false, log = false)
        }
        findViewById<Button>(R.id.btnLog).setOnClickListener {
            renderLog()
            showPanel(settings = false, log = true)
        }
        findViewById<Button>(R.id.btnCloseLog).setOnClickListener {
            showPanel(settings = false, log = false)
        }
        findViewById<Button>(R.id.btnClearLog).setOnClickListener {
            TriggerLog.clear()
        }
    }

    /**
     * Включает метрономы полос и анализ либо выключает их повторным нажатием.
     */
    private fun toggleAnalysis() {

        val enable = !PdBridge.analysisEnabled
        PdBridge.setAnalysisEnabled(enable)
        if (enable) {
            startForegroundEngineService()
        } else {
            lastFreqText = "Частота: — Гц"
            freqText.text = lastFreqText
            hideForegroundEngineNotification()
        }
        refreshAnalysisUi()
    }

    /**
     * Обновляет вид кнопки питания и строку состояния анализа.
     */
    private fun refreshAnalysisUi() {

        if (PdBridge.analysisEnabled) {
            enableButton.setImageResource(R.drawable.ic_power_on)
            enableButton.contentDescription = "Выключение"
            analysisText.text = "Анализ включён"
        } else {
            enableButton.setImageResource(R.drawable.ic_power_off)
            enableButton.contentDescription = "Включение"
            analysisText.text = "Анализ выключен"
        }
    }

    /**
     * Переключает главный экран, настройки и журнал.
     */
    private fun showPanel(settings: Boolean, log: Boolean) {

        showingSettings = settings
        showingLog = log
        mainPanel.visibility = if (!settings && !log) View.VISIBLE else View.GONE
        settingsPanel.visibility = if (settings) View.VISIBLE else View.GONE
        logPanel.visibility = if (log) View.VISIBLE else View.GONE
    }

    /**
     * Показывает на главном экране до трёх последних строк журнала.
     */
    private fun renderLastLogLines() {

        val container = findViewById<LinearLayout>(R.id.lastLogContainer)
        container.removeAllViews()
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        TriggerLog.snapshot().take(3).forEach { event ->
            val row = TextView(this)
            row.text = TriggerLog.format(event)
            row.textSize = if (landscape) 12f else 13f
            row.setPadding(0, 2, 0, 2)
            container.addView(row)
        }
    }

    /**
     * Показывает сохранённые срабатывания SF и SL.
     */
    private fun renderLog() {

        val container = findViewById<LinearLayout>(R.id.logContainer)
        container.removeAllViews()
        val events = TriggerLog.snapshot()
        if (events.isEmpty()) {
            val empty = TextView(this)
            empty.text = "Срабатываний пока нет"
            empty.textSize = 16f
            container.addView(empty)
            return
        }
        events.forEach { event ->
            val row = TextView(this)
            row.text = TriggerLog.format(event)
            row.textSize = 15f
            row.setPadding(0, 8, 0, 8)
            container.addView(row)
        }
    }

    /**
     * Запрашивает RECORD_AUDIO и POST_NOTIFICATIONS, затем стартует сервис.
     */
    private fun requestNeededPermissions() {

        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (needed.isEmpty()) {
            startEngineService()
        } else {
            ActivityCompat.requestPermissions(this, needed.toTypedArray(), 33)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != 33) {
            return
        }
        val micGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (micGranted) {
            startEngineService()
        } else {
            analysisText.text = "Нет RECORD_AUDIO: детектор не запущен."
        }
    }

    /**
     * Запускает службу движка без foreground-уведомления. Анализ остаётся выключенным.
     */
    private fun startEngineService() {

        val intent = Intent(this, PdEngineService::class.java)
        startService(intent)
    }

    /**
     * Поднимает службу в foreground и показывает уведомление на время анализа.
     */
    private fun startForegroundEngineService() {

        val intent = Intent(this, PdEngineService::class.java)
        intent.action = PdEngineService.ACTION_SHOW_FOREGROUND
        ContextCompat.startForegroundService(this, intent)
    }

    /**
     * Снимает foreground-уведомление после выключения анализа.
     */
    private fun hideForegroundEngineNotification() {

        val intent = Intent(this, PdEngineService::class.java)
        intent.action = PdEngineService.ACTION_HIDE_FOREGROUND
        startService(intent)
    }

    /**
     * Обновляет частоту и счётчики полос.
     */
    private fun onPdFloat(source: String, value: Float) {

        when (source) {
            PdChannels.FREQ -> {
                if (!PdBridge.analysisEnabled) {
                    return
                }
                lastFreqText = "Частота: ${"%.1f".format(value)} Гц"
                freqText.text = lastFreqText
            }
            else -> {
                val view = counterViews[source] ?: return
                val band = PdChannels.bands.firstOrNull { source in it.counterNames }
                if (band != null && !BandEnable.isEnabled(this, band.freqLabel)) {
                    return
                }
                lastCounters[source] = value.toInt()
                view.text = value.toInt().toString()
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (logPanel.visibility == View.VISIBLE || settingsPanel.visibility == View.VISIBLE) {
            showPanel(settings = false, log = false)
            return
        }
        super.onBackPressed()
    }
}
