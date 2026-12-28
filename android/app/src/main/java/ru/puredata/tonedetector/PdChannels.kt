package ru.puredata.tonedetector

/**
 * Описание слайдера, который UI шлёт в именованную шину Pd.
 */
data class SliderSpec(
    val receiveName: String,
    val label: String,
    val min: Int,
    val max: Int,
    val presetA: Int,
    val presetB: Int?,
    val integerValue: Boolean
)

/**
 * Одна частотная полоса: слайдеры порогов и имена счётчиков с движка.
 */
data class BandSpec(
    val freqLabel: String,
    val sliders: List<SliderSpec>,
    val counterNames: List<String>
) {
    /**
     * Возвращает подпись счётчика или порога с анализируемой частотой.
     * freqLabel остаётся постоянным ключом внутренних каналов и настроек.
     */
    fun displayIdentifier(name: String, frequency: Int): String {
        return name.replaceFirst(freqLabel, frequency.toString())
    }
}

/**
 * Карта каналов ControlPanel.pd / Untitled-6.pd для нативного UI.
 */
object PdChannels {

    const val FREQ = "fid4096_1_20_0_mtof"
    const val HOUR = "Hour"
    const val MINUTE = "Minute"
    const val SF = "SF"
    const val SL = "SL"
    const val METRO = "M"
    const val TIME = "Time"
    const val PARAM = "Param"
    const val CLOCK_ON = "ClockOn"
    const val VOL_RAMP = "VolRamp"
    const val MIC_PASS = "MicPass"

    /**
     * Имя шины Pd, которая включает метрономы одной полосы.
     */
    fun bandEnableReceive(freqLabel: String): String {
        return "Band$freqLabel"
    }

    /**
     * Имя шины Pd, которая обнуляет счётчики одной полосы.
     */
    fun bandResetReceive(freqLabel: String): String {
        return "Reset$freqLabel"
    }

    val displayNames: List<String> = listOf(
        "196_f_1", "196_f_2", "196_l_1", "196_l_2",
        "364_f_1", "364_f_2", "364_l_1", "364_l_2",
        "630_f_1", "630_f_2", "630_l_1", "630_l_2",
        "139_f_1", "139_f_2", "139_l_1", "139_l_2",
        "178_f_1", "178_f_2", "178_l_1", "178_l_2",
        HOUR, MINUTE, FREQ, SF, SL
    )

    val bands: List<BandSpec> = listOf(
        band("196", 20, 300, 192, 10, 10, 2700),
        band("364", 300, 400, 364, 10, 10, 2700),
        band("630", 600, 650, 630, 10, 10, 2700),
        band("139", 20, 1000, 139, 10, 12, 2700),
        band("178", 20, 1000, 178, 11, 10, 2700)
    )

    /**
     * Порядок строк панели счётчиков как на исходной ControlPanel.pd.
     */
    val counterPanelBands: List<BandSpec> = listOf("139", "178", "196", "364", "630").map { key ->
        bands.first { it.freqLabel == key }
    }

    /**
     * Собирает описание одной полосы с диапазонами слайдеров как у vsl панели.
     */
    private fun band(
        key: String,
        frMin: Int,
        frMax: Int,
        frA: Int,
        tlA: Int,
        c1A: Int,
        d2A: Int
    ): BandSpec {

        val d2B = if (key == "630" || key == "139") 5500 else 4000
        val index = when (key) {
            "196" -> 1
            "364" -> 2
            "630" -> 3
            "139" -> 4
            else -> 5
        }
        val sliders = listOf(
            SliderSpec("Fr$index", "Частота Fr$index, Гц", frMin, frMax, frA, null, true),
            SliderSpec("Tl$index", "Допуск Tl$index, Гц", 0, 50, tlA, 6, true),
            SliderSpec("F${key}_c_1", "Тихо: число F${key}_c_1", 0, 20, c1A, 10, true),
            SliderSpec("F${key}_d_1", "Тихо: длительность F${key}_d_1", 0, 2000, 1000, 1750, true),
            SliderSpec("F${key}_c_2", "Громко: число F${key}_c_2", 0, 70, 37, 37, true),
            SliderSpec("F${key}_d_2", "Громко: длительность F${key}_d_2", 0, 10000, d2A, d2B, true)
        )
        val counters = listOf("${key}_f_1", "${key}_f_2", "${key}_l_1", "${key}_l_2")
        return BandSpec(key, sliders, counters)
    }
}
