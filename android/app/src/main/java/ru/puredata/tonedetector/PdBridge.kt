package ru.puredata.tonedetector

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import org.puredata.android.io.AudioParameters
import org.puredata.android.io.PdAudio
import org.puredata.core.PdBase
import org.puredata.core.PdListener
import org.puredata.core.utils.PdDispatcher
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Мост UI ↔ libpd. Экраны не вызывают PdBase напрямую.
 */
object PdBridge {

    private const val TAG = "PdBridge"
    private const val INITIAL_RAMP_LEVEL = 0.2f

    fun interface FloatListener {
        fun onFloat(source: String, value: Float)
    }

    fun interface BangListener {
        fun onBang(source: String)
    }

    fun interface StatusListener {
        fun onStatus(text: String)
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val floatListeners = CopyOnWriteArrayList<FloatListener>()
    private val bangListeners = CopyOnWriteArrayList<BangListener>()
    private val statusListeners = CopyOnWriteArrayList<StatusListener>()

    @Volatile
    var engineStarted: Boolean = false
        private set

    @Volatile
    var analysisEnabled: Boolean = false
        private set

    @Volatile
    var audioRunning: Boolean = false
        private set

    private var appContext: Context? = null
    private var lastLoggedFreqHz: Int = Int.MIN_VALUE

    @Volatile
    private var lastTriggerBand: String? = null

    @Volatile
    private var lastTriggerKind: String? = null

    @Volatile
    private var lastRampLevel: Float = INITIAL_RAMP_LEVEL

    @Volatile
    private var micPassthroughSeconds: Int = MicPassthrough.DEFAULT_SECONDS

    @Volatile
    private var micPassthroughEnabled: Boolean = true

    @Volatile
    private var micPassthroughUntilElapsed: Long = 0L

    private val closeMicPassthrough = Runnable {
        closeMicPassthroughGate()
    }

    @Volatile
    var fiddleCreated: Boolean? = null
        private set

    @Volatile
    var lastStatus: String = "Движок не запущен"
        private set

    private var patchHandle: Int = 0
    private var dispatcher: PdDispatcher? = null
    private val printLog = StringBuilder()
    private val clockSync = object : Runnable {
        override fun run() {
            if (!engineStarted) {
                return
            }
            sendSystemTime()
            mainHandler.postDelayed(this, 60_000)
        }
    }

    /**
     * Подписка UI на float-сообщения Pd.
     */
    fun addFloatListener(listener: FloatListener) {
        floatListeners.add(listener)
    }

    /**
     * Отписка UI от float-сообщений Pd.
     */
    fun removeFloatListener(listener: FloatListener) {
        floatListeners.remove(listener)
    }

    /**
     * Подписка UI на bang (SF/SL).
     */
    fun addBangListener(listener: BangListener) {
        bangListeners.add(listener)
    }

    /**
     * Отписка UI от bang.
     */
    fun removeBangListener(listener: BangListener) {
        bangListeners.remove(listener)
    }

    /**
     * Подписка UI на текстовый статус движка.
     */
    fun addStatusListener(listener: StatusListener) {
        statusListeners.add(listener)
        listener.onStatus(lastStatus)
    }

    /**
     * Отписка UI от статуса.
     */
    fun removeStatusListener(listener: StatusListener) {
        statusListeners.remove(listener)
    }

    /**
     * Распаковывает патчи и WAV, открывает движок, шлёт пресет A и Param. Аудиовход стартует только вместе с анализом.
     */
    @Synchronized
    fun start(context: Context) {

        if (engineStarted) {
            return
        }

        val app = context.applicationContext
        appContext = app
        TriggerLog.init(app)
        micPassthroughSeconds = MicPassthrough.loadSeconds(app)
        micPassthroughEnabled = MicPassthrough.isEnabled(app)
        publishStatus("Распаковка патчей и WAV…")
        val pdDir = unpackAssets(app)
        rewriteWavPaths(pdDir)

        AudioParameters.init(app)
        val audioManager = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val sampleRate = audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull()
            ?: AudioParameters.suggestSampleRate().takeIf { it > 0 }
            ?: 44100
        val frames = audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)?.toIntOrNull() ?: 256
        val ticks = maxOf(1, frames / PdBase.blockSize())

        printLog.setLength(0)
        fiddleCreated = null
        setupReceiver()

        try {
            PdAudio.initAudio(sampleRate, 1, 2, ticks, true)
        } catch (first: IOException) {
            Log.w(TAG, "Вход 1 канал не открылся, пробуем suggested", first)
            val inCh = maxOf(1, AudioParameters.suggestInputChannels())
            PdAudio.initAudio(sampleRate, inCh, 2, ticks, true)
        }

        addNativeSearchPath(app)
        PdBase.addToSearchPath(pdDir.absolutePath)

        val patchFile = File(pdDir, "Untitled-6.pd")
        patchHandle = PdBase.openPatch(patchFile)
        if (patchHandle == 0) {
            throw IOException("Не удалось открыть ${patchFile.absolutePath}")
        }

        PdChannels.displayNames.forEach { name ->
            PdBase.subscribe(name)
        }
        PdBase.subscribe(PdChannels.VOL_RAMP)
        PdBase.subscribe("print")

        engineStarted = true

        sendPresetA()
        sendBang(PdChannels.PARAM)
        sendBang(PdChannels.CLOCK_ON)
        sendSystemTime()
        sendBandEnables()
        sendFloat(PdChannels.METRO, if (analysisEnabled) 1f else 0f)
        if (analysisEnabled) {
            startAnalysisAudio()
        } else {
            Log.i(TAG, "Анализ частоты выключен: аудиовход не запущен")
        }
        mainHandler.removeCallbacks(clockSync)
        mainHandler.postDelayed(clockSync, 60_000)

        mainHandler.postDelayed({
            evaluateFiddleFromPrint()
        }, 400)

        publishStatus(
            "Движок запущен, ${sampleRate} Гц, буфер ${frames}, каталог ${pdDir.absolutePath}"
        )
    }

    /**
     * Останавливает аудио, закрывает патч и снимает приёмник.
     */
    @Synchronized
    fun stop() {

        if (!engineStarted && patchHandle == 0) {
            PdAudio.release()
            return
        }

        cancelMicPassthrough()
        try {
            PdAudio.stopAudio()
        } catch (e: Exception) {
            Log.w(TAG, "stopAudio", e)
        }
        if (patchHandle != 0) {
            PdBase.closePatch(patchHandle)
            patchHandle = 0
        }
        PdChannels.displayNames.forEach { name ->
            PdBase.unsubscribe(name)
        }
        PdBase.unsubscribe(PdChannels.VOL_RAMP)
        PdBase.unsubscribe("print")
        dispatcher?.release()
        dispatcher = null
        PdBase.setReceiver(null)
        mainHandler.removeCallbacks(clockSync)
        PdAudio.release()
        engineStarted = false
        analysisEnabled = false
        audioRunning = false
        lastTriggerBand = null
        lastTriggerKind = null
        lastRampLevel = INITIAL_RAMP_LEVEL
        publishStatus("Движок остановлен")
    }

    /**
     * Включает или выключает анализ частоты и метрономы полос.
     * Пока выключено, аудиовход остановлен и fiddle~ не считает высоту.
     */
    @Synchronized
    fun setAnalysisEnabled(enabled: Boolean) {

        analysisEnabled = enabled
        lastLoggedFreqHz = Int.MIN_VALUE
        if (!engineStarted) {
            return
        }
        sendFloat(PdChannels.METRO, if (enabled) 1f else 0f)
        if (enabled) {
            startAnalysisAudio()
            applyEngineControls()
        } else {
            cancelMicPassthrough()
            stopAnalysisAudio()
        }
    }

    /**
     * Запускает аудиовход и выход для анализа высоты и воспроизведения.
     */
    private fun startAnalysisAudio() {

        val app = appContext ?: return
        if (audioRunning) {
            return
        }
        PdAudio.startAudio(app)
        audioRunning = true
        applyEngineControls()
        Log.i(TAG, "Анализ частоты включён: аудиовход запущен")
    }

    /**
     * Останавливает аудиовход, чтобы анализ высоты не шёл.
     */
    private fun stopAnalysisAudio() {

        if (!audioRunning) {
            Log.i(TAG, "Анализ частоты выключен: аудиовход уже остановлен")
            return
        }
        try {
            PdAudio.stopAudio()
        } catch (e: Exception) {
            Log.w(TAG, "stopAudio", e)
        }
        audioRunning = false
        cancelMicPassthrough()
        Log.i(TAG, "Анализ частоты выключен: аудиовход остановлен")
    }

    /**
     * Пауза/возобновление звука по Audio Focus без выгрузки патча.
     */
    fun setAudioPaused(paused: Boolean, context: Context) {

        if (!engineStarted || !analysisEnabled) {
            return
        }
        if (paused) {
            PdAudio.stopAudio()
            audioRunning = false
        } else {
            PdAudio.startAudio(context.applicationContext)
            audioRunning = true
            applyEngineControls()
        }
    }

    /**
     * Повторно шлёт пресет, Param, время и M после старта аудио: до первого startAudio шины полос остаются нулевыми.
     */
    private fun applyEngineControls() {

        if (!engineStarted) {
            return
        }
        sendPresetA()
        sendBang(PdChannels.PARAM)
        sendBang(PdChannels.CLOCK_ON)
        sendSystemTime()
        sendBandEnables()
        sendFloat(PdChannels.METRO, if (analysisEnabled) 1f else 0f)
        applyMicPassGate()
    }

    /**
     * Включает или выключает метрономы одной полосы и сохраняет выбор.
     */
    fun setBandEnabled(freqLabel: String, enabled: Boolean) {

        appContext?.let { BandEnable.setEnabled(it, freqLabel, enabled) }
        sendFloat(PdChannels.bandEnableReceive(freqLabel), if (enabled) 1f else 0f)
        sendFloat(PdChannels.METRO, if (analysisEnabled) 1f else 0f)
    }

    /**
     * Обнуляет счётчики одной полосы в патче и на шинах отображения.
     */
    fun resetBandCounters(freqLabel: String) {

        sendBang(PdChannels.bandResetReceive(freqLabel))
    }

    /**
     * Рассылает сохранённые флажки полос в патч.
     */
    private fun sendBandEnables() {

        val app = appContext ?: return
        PdChannels.bands.forEach { band ->
            val enabled = BandEnable.isEnabled(app, band.freqLabel)
            sendFloat(PdChannels.bandEnableReceive(band.freqLabel), if (enabled) 1f else 0f)
        }
    }

    /**
     * Возвращает длительность пропуска микрофона, которая уйдёт в следующее оповещение.
     */
    fun getMicPassthroughSeconds(): Int {
        return micPassthroughSeconds
    }

    /**
     * Сохраняет длительность пропуска. Текущий пропуск не трогает, значение берётся при следующем оповещении.
     */
    fun setMicPassthroughSeconds(seconds: Int) {

        val value = seconds.coerceIn(MicPassthrough.MIN_SECONDS, MicPassthrough.MAX_SECONDS)
        micPassthroughSeconds = value
        appContext?.let { MicPassthrough.saveSeconds(it, value) }
    }

    /**
     * Включает или выключает пропуск микрофона. Выключение сразу закрывает текущий пропуск.
     */
    fun setMicPassthroughEnabled(enabled: Boolean) {

        micPassthroughEnabled = enabled
        appContext?.let { MicPassthrough.setEnabled(it, enabled) }
        if (!enabled) {
            cancelMicPassthrough()
        }
    }

    /**
     * Отправляет float в именованный receive патча.
     */
    fun sendFloat(receive: String, value: Float) {

        if (!engineStarted) {
            return
        }
        PdBase.sendFloat(receive, value)
    }

    /**
     * Отправляет bang в именованный receive патча.
     */
    fun sendBang(receive: String) {

        if (!engineStarted) {
            return
        }
        PdBase.sendBang(receive)
    }

    /**
     * Отправляет список час+минута в шину Time.
     */
    fun sendTime(hour: Int, minute: Int) {

        if (!engineStarted) {
            return
        }
        PdBase.sendList(PdChannels.TIME, hour.toFloat(), minute.toFloat())
    }

    /**
     * Ставит часы патча по системному времени устройства.
     */
    fun sendSystemTime() {

        val calendar = java.util.Calendar.getInstance()
        sendTime(calendar.get(java.util.Calendar.HOUR_OF_DAY), calendar.get(java.util.Calendar.MINUTE))
    }

    private val sliderValues = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /**
     * Возвращает выбранное значение ползунка или начальное значение пресета.
     */
    fun sliderValue(spec: SliderSpec): Int {
        return sliderValues[spec.receiveName] ?: spec.presetA
    }

    /**
     * Возвращает анализируемую частоту полосы.
     */
    fun bandFrequency(band: BandSpec): Int {
        return sliderValue(band.sliders.first())
    }

    /**
     * Запоминает выбранное значение ползунка и отправляет его в патч.
     */
    fun setSliderValue(receive: String, value: Int) {
        sliderValues[receive] = value
        sendFloat(receive, value.toFloat())
    }

    /**
     * Рассылает выбранные частоты, допуски и пороги, изначально равные пресету A.
     */
    fun sendPresetA() {

        PdChannels.bands.forEach { band ->
            band.sliders.forEach { slider ->
                sendFloat(slider.receiveName, sliderValue(slider).toFloat())
            }
        }
    }

    /**
     * Добавляет каталог native-библиотек: libpd ищет extra как libfiddle_tilde.so.
     */
    private fun addNativeSearchPath(context: Context) {

        val nativeDir = context.applicationInfo.nativeLibraryDir
        if (!nativeDir.isNullOrEmpty()) {

            PdBase.addToSearchPath(nativeDir)
        }
    }

    /**
     * Копирует assets/pd во внутренний каталог files/pd.
     */
    private fun unpackAssets(context: Context): File {

        val pdDir = File(context.filesDir, "pd")
        if (!pdDir.exists() && !pdDir.mkdirs()) {
            throw IOException("Не удалось создать ${pdDir.absolutePath}")
        }
        val names = listOf(
            "Untitled-6.pd",
            "ControlPanel.pd",
            "single-beep.wav",
            "taymer--bip-bip-bip.wav"
        )
        names.forEach { name ->
            context.assets.open("pd/$name").use { input ->
                File(pdDir, name).outputStream().use { output ->
                    input.copyTo(output)
                }
            }
        }
        return pdDir
    }

    /**
     * Подставляет абсолютные пути WAV в распакованную копию движка.
     */
    private fun rewriteWavPaths(pdDir: File) {

        val patch = File(pdDir, "Untitled-6.pd")
        val quiet = File(pdDir, "single-beep.wav").absolutePath.replace('\\', '/')
        val loud = File(pdDir, "taymer--bip-bip-bip.wav").absolutePath.replace('\\', '/')
        val text = patch.readText(Charsets.UTF_8)
            .replace("open single-beep.wav", "open $quiet")
            .replace("open taymer--bip-bip-bip.wav", "open $loud")
        patch.writeText(text, Charsets.UTF_8)
    }

    /**
     * Вешает PdDispatcher: float/bang уходят в UI через слушателей, print — для проверки fiddle~ и dac~.
     */
    private fun setupReceiver() {

        val ui = object : PdDispatcher() {
            override fun print(s: String) {
                onPdPrint(s)
            }
        }
        dispatcher = ui
        PdBase.setReceiver(ui)
        val listener = object : PdListener.Adapter() {
            override fun receiveFloat(source: String, x: Float) {
                rememberRampLevel(source, x)
                logFreqIfNeeded(source, x)
                floatListeners.forEach { it.onFloat(source, x) }
            }

            override fun receiveBang(source: String) {
                if (source == PdChannels.SF || source == PdChannels.SL) {
                    Log.i(TAG, "BANG $source")
                }
                bangListeners.forEach { it.onBang(source) }
            }

            override fun receiveList(source: String, args: Array<out Any>) {
                if (args.isNotEmpty() && args[0] is Float) {
                    val value = args[0] as Float
                    rememberRampLevel(source, value)
                    logFreqIfNeeded(source, value)
                    floatListeners.forEach { it.onFloat(source, value) }
                }
            }
        }
        PdChannels.displayNames.forEach { name ->
            ui.addListener(name, listener)
        }
        ui.addListener(PdChannels.VOL_RAMP, listener)
        ui.addListener("print", object : PdListener.Adapter() {
            override fun receiveList(source: String, args: Array<out Any>) {
                rememberPrintTrigger(args)
                Log.i(TAG, "print $source ${args.joinToString(" ")}")
            }

            override fun receiveMessage(source: String, symbol: String, args: Array<out Any>) {
                rememberPrintTrigger(arrayOf(symbol, *args))
                Log.i(TAG, "print $source $symbol ${args.joinToString(" ")}")
            }
        })
    }

    /**
     * Запоминает полосу и тип из сообщения print, которое патч шлёт вместе с SF/SL.
     */
    private fun rememberPrintTrigger(args: Array<out Any>) {

        val text = args.joinToString(" ")
        val kind = when {
            text.contains("fast") -> "fast"
            text.contains("long") -> "long"
            else -> return
        }
        lastTriggerKind = kind
        lastTriggerBand = bandFromPrint(args, text)
    }

    /**
     * Достаёт полосу из поля частоты сообщения print.
     */
    private fun bandFromPrint(args: Array<out Any>, text: String): String? {

        val numbers = args.mapNotNull {
            when (it) {
                is Float -> it
                is Double -> it.toFloat()
                is String -> it.toFloatOrNull()
                else -> null
            }
        }
        val hz = Regex("""(\d+(?:\.\d+)?)\s*Hz""").find(text)?.groupValues?.get(1)?.toFloatOrNull()
            ?: numbers.firstOrNull { value ->
                PdChannels.bands.any { spec ->
                    spec.freqLabel == value.toInt().toString() || spec.sliders.first().presetA == value.toInt()
                }
            }
            ?: numbers.firstOrNull { it in 20f..1000f }
            ?: return null
        return "${hz.toInt()} Гц"
    }

    /**
     * Пишет в журнал строку print патча: в ней уже есть тип fast/long и частота полосы.
     */
    private fun recordTriggerFromPrint(line: String) {

        val alert = when {
            line.contains("fast") -> PdChannels.SF
            line.contains("long") -> PdChannels.SL
            else -> return
        }
        recordTrigger(alert)
    }

    /**
     * Запоминает уровень рампы, который патч только что отдал на усиление оповещения.
     */
    private fun rememberRampLevel(source: String, value: Float) {

        if (source != PdChannels.VOL_RAMP) {
            return
        }
        lastRampLevel = value
    }

    /**
     * Пишет срабатывание в журнал сессии.
     */
    private fun recordTrigger(alert: String) {

        TriggerLog.add(alert, lastTriggerBand, lastRampLevel)
        lastTriggerKind = null
        lastTriggerBand = null
        startMicPassthrough()
    }

    /**
     * Открывает пропуск микрофона на выход и запускает таймер заново от этого оповещения.
     */
    private fun startMicPassthrough() {

        if (!engineStarted || !analysisEnabled || !audioRunning || !micPassthroughEnabled) {
            return
        }
        val seconds = micPassthroughSeconds
        micPassthroughUntilElapsed = SystemClock.elapsedRealtime() + seconds * 1000L
        mainHandler.removeCallbacks(closeMicPassthrough)
        mainHandler.postDelayed(closeMicPassthrough, seconds * 1000L)
        sendFloat(PdChannels.MIC_PASS, 1f)
        Log.i(TAG, "Пропуск микрофона включён на $seconds с")
    }

    /**
     * Закрывает пропуск, когда истекла длительность текущего оповещения.
     */
    private fun closeMicPassthroughGate() {

        micPassthroughUntilElapsed = 0L
        sendFloat(PdChannels.MIC_PASS, 0f)
        Log.i(TAG, "Пропуск микрофона выключен")
    }

    /**
     * Снимает таймер пропуска и закрывает канал микрофона на выход.
     */
    private fun cancelMicPassthrough() {

        mainHandler.removeCallbacks(closeMicPassthrough)
        if (micPassthroughUntilElapsed != 0L) {
            closeMicPassthroughGate()
        } else if (engineStarted) {
            sendFloat(PdChannels.MIC_PASS, 0f)
        }
    }

    /**
     * Восстанавливает вентиль пропуска после повторного старта аудио.
     */
    private fun applyMicPassGate() {

        val remaining = micPassthroughUntilElapsed - SystemClock.elapsedRealtime()
        if (micPassthroughEnabled && analysisEnabled && audioRunning && remaining > 0L) {
            sendFloat(PdChannels.MIC_PASS, 1f)
        } else {
            sendFloat(PdChannels.MIC_PASS, 0f)
        }
    }

    /**
     * Вызывается из сервиса/моста, когда Pd печатает строку.
     */
    fun onPdPrint(line: String) {

        synchronized(printLog) {
            printLog.append(line).append('\n')
        }
        Log.i(TAG, "Pd: $line")
        rememberPrintTrigger(arrayOf(line))
        recordTriggerFromPrint(line)
        val lower = line.lowercase()
        if (lower.contains("couldn't create")) {
            if (lower.contains("fiddle")) {
                fiddleCreated = false
                publishStatus("fiddle~ не создан в pd-core: $line")
            }
            if (lower.contains("dac~") || lower.contains("output~")) {
                publishStatus("Объект выхода не создан: $line")
            }
        }
    }

    /**
     * Пишет в лог смену целой частоты, чтобы прогон показывал, идёт ли анализ.
     */
    private fun logFreqIfNeeded(source: String, x: Float) {

        if (source != PdChannels.FREQ) {
            return
        }
        val hz = x.toInt()
        if (hz == lastLoggedFreqHz) {
            return
        }
        lastLoggedFreqHz = hz
        Log.i(TAG, "FREQ $x analysis=$analysisEnabled audio=$audioRunning")
    }

    /**
     * После открытия патча оценивает, создался ли fiddle~.
     */
    private fun evaluateFiddleFromPrint() {

        val log = synchronized(printLog) { printLog.toString().lowercase() }
        if (log.contains("couldn't create") && log.contains("fiddle")) {
            fiddleCreated = false
            publishStatus("fiddle~ не создан штатным pd-core. Замена питч-трекера не ставилась.")
        } else if (fiddleCreated != false) {
            fiddleCreated = true
        }
    }

    /**
     * Обновляет статус и рассылает его подписчикам на главном потоке.
     */
    private fun publishStatus(text: String) {

        lastStatus = text
        mainHandler.post {
            statusListeners.forEach { it.onStatus(text) }
        }
    }
}
