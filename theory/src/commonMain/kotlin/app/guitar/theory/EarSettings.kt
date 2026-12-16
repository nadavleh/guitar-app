package app.guitar.theory

/**
 * Every user-chosen ear-training setting (voicing, chord type, generator, tempo, interval
 * options, toggles) and its saved "key=value" line format — lifted out of the app's
 * `EarTrainingState.exportSettings/importSettings` so the codec is unit-testable (review
 * G1). Questions, scores and other per-run state are deliberately NOT here.
 *
 * [tab] and [source] are the app's own enum NAMES (EarSubMode / ChallengeSource); the app
 * validates them, the codec only carries them.
 *
 * Mirror: chorect-web/src/theory/earSettings.ts.
 */
data class EarSettings(
    /** The on/off settings, keyed by [EarSettingsCodec.BOOL_KEYS]. */
    val bools: Map<String, Boolean>,
    val bpm: Int,
    val carVolume: Float,
    val level: ChordTypeLevel,
    val tab: String,
    val source: String,
    val intervalDirection: IntervalDirection,
    val intervalSource: IntervalSource,
    val intervalMode: TrainingMode,
    val advCategory: String,
    val fixedKey: Int?,
    val flavorAllowed: Set<String>,
    val invAllowed: Set<String>,
    val augDimAllowed: Set<String>,
    val intervalSteps: Set<Int>,
)

/**
 * What a saved settings string restores: every field null when its line is missing or its
 * value is invalid (that setting then keeps its current value). [fixedKeyPresent] tells a
 * missing "fixedKey" line (keep) from one holding no valid key (clear it to random).
 */
data class EarSettingsPatch(
    val bools: Map<String, Boolean>,
    val bpm: Int?,
    val carVolume: Float?,
    val level: ChordTypeLevel?,
    val tab: String?,
    val source: String?,
    val intervalDirection: IntervalDirection?,
    val intervalSource: IntervalSource?,
    val intervalMode: TrainingMode?,
    val advCategory: String?,
    val fixedKeyPresent: Boolean,
    val fixedKey: Int?,
    val flavorAllowed: Set<String>?,
    val invAllowed: Set<String>?,
    val augDimAllowed: Set<String>?,
    val intervalSteps: Set<Int>?,
)

object EarSettingsCodec {
    /** The on/off settings, in their saved (and restore) order. */
    val BOOL_KEYS: List<String> = listOf(
        "shell", "mix", "harmMinor", "incMajor", "incMinor", "fret",
        "boostTonic", "follow", "showAnsMiss", "kbMinor",
        "flMajor", "flMinor", "flFret", "refChords", "carAuto", "carSpeak",
        "tapAudition", "lpCoach", "invFret", "adFret",
        "ivCadence", "ivUnison", "ivBoth", "ivFret", "ivMisses", "ivHarm",
        "ivRandKey", "adv", "circle", "iii", "t6",
    )

    val ADV_CATEGORIES: Set<String> = setOf("advanced", "sus", "advanced2")

    const val BPM_MIN = 40
    const val BPM_MAX = 220

    /** A plain decimal number (optionally with an exponent), as both platforms write one. */
    private val DECIMAL = Regex("^-?\\d+(\\.\\d+)?([eE][-+]?\\d+)?$")

    private fun strSet(v: Set<String>) = v.joinToString("|") { "~$it" }

    /** "key=value" lines; a missing bool reads as off. */
    fun encode(s: EarSettings): String {
        val lines = ArrayList<String>()
        for (k in BOOL_KEYS) lines.add("$k=${if (s.bools[k] == true) "1" else "0"}")
        lines.add("bpm=${s.bpm}")
        lines.add("carVol=${s.carVolume}")
        lines.add("level=${s.level.name}")
        lines.add("tab=${s.tab}")
        lines.add("source=${s.source}")
        lines.add("ivDir=${s.intervalDirection.name}")
        lines.add("ivSource=${s.intervalSource.name}")
        lines.add("ivMode=${s.intervalMode.name}")
        lines.add("advCat=${s.advCategory}")
        lines.add("fixedKey=${s.fixedKey?.toString() ?: ""}")
        lines.add("flAllowed=${strSet(s.flavorAllowed)}")
        lines.add("invAllowed=${strSet(s.invAllowed)}")
        lines.add("adAllowed=${strSet(s.augDimAllowed)}")
        lines.add("ivSteps=${s.intervalSteps.sorted().joinToString(",")}")
        lines.add("ivAll=1")
        return lines.joinToString("\n")
    }

    private fun <E : Enum<E>> enumNamed(name: String?, values: List<E>): E? = values.firstOrNull { it.name == name }

    /** Parse [encode] output. Unknown keys and bad values are dropped, so an older or
     *  newer saved string never breaks launch. Integers are strict ("-?digits"). */
    fun decode(raw: String): EarSettingsPatch {
        val m = raw.split("\n").mapNotNull { l ->
            l.indexOf('=').takeIf { it > 0 }?.let { l.substring(0, it) to l.substring(it + 1) }
        }.toMap()
        fun strSet(k: String): Set<String>? =
            m[k]?.takeIf { it.isNotEmpty() }?.split("|")?.map { it.removePrefix("~") }?.toSet()
        val bools = LinkedHashMap<String, Boolean>()
        for (k in BOOL_KEYS) when (m[k]) { "1" -> bools[k] = true; "0" -> bools[k] = false }
        val mode = enumNamed(m["ivMode"], TrainingMode.entries)
        var steps = m["ivSteps"]?.split(",")?.mapNotNull { Kv.int(it)?.takeIf { v -> v in 0..12 } }
            ?.toSet()?.takeIf { it.isNotEmpty() }
        // Saved before every half step had a box (no "ivAll"): a single scale hid the other
        // scale's steps but kept them selected. They would now be drawn, so drop them.
        if (steps != null && "ivAll" !in m && mode != null && bools["ivBoth"] == false) {
            val scale = IntervalTrainer.scaleSteps(mode, both = false)
            steps = steps.intersect(scale + 0 + IntervalTrainer.TRITONE_STEP).ifEmpty { scale }
        }
        return EarSettingsPatch(
            bools = bools,
            bpm = Kv.int(m["bpm"])?.takeIf { it in BPM_MIN..BPM_MAX },
            carVolume = m["carVol"]?.takeIf { DECIMAL.matches(it) }?.toFloatOrNull()?.takeIf { it in 0f..1f },
            level = enumNamed(m["level"], ChordTypeLevel.entries),
            tab = m["tab"],
            source = m["source"],
            intervalDirection = enumNamed(m["ivDir"], IntervalDirection.entries),
            intervalSource = enumNamed(m["ivSource"], IntervalSource.entries),
            intervalMode = mode,
            advCategory = m["advCat"]?.takeIf { it in ADV_CATEGORIES },
            fixedKeyPresent = "fixedKey" in m,
            fixedKey = Kv.int(m["fixedKey"])?.takeIf { it in 0..11 },
            flavorAllowed = strSet("flAllowed"),
            invAllowed = strSet("invAllowed"),
            augDimAllowed = strSet("adAllowed"),
            intervalSteps = steps,
        )
    }
}
