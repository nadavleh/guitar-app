package app.guitar.theory

/**
 * A named cavaquinho functional chord sequence (samba/choro), from Betto Correa's
 * "Sequências de acordes para cavaquinho". Defined ONCE in C via an
 * [EarTraining.NamedProgression] (AdvChord = semitone-above-tonic + quality + roman)
 * and transposed to any key by [EarTraining.NamedProgression.resolve]. The 7-key
 * modules in the source are all the same functional template transposed, so we store
 * one definition per distinct sequence.
 */
data class CavaqSequence(
    val id: String,
    val namePt: String,
    val nameEn: String,
    val prog: EarTraining.NamedProgression,
    /** Key the screen switches to when this sequence is picked (null = keep the current key). */
    val defaultKey: PitchClass? = null,
    /** Fixed grips per bar (frets, low → high string, DGBD cavaquinho) as written for
     *  [defaultKey] — a song taught with its source's exact shapes. Null = voice-led. */
    val grips: List<List<Int>?>? = null,
    /** Slash bass per bar, semitones above the tonic (null = no slash). */
    val bass: List<Int?>? = null,
    /** The song sheet the sequence comes from (chords over lyric lines), if any. */
    val sheet: CavaqSheet? = null,
) {
    /** Chord names per bar in [key], slash basses included ("Am/E"). */
    fun labels(key: PitchClass): List<String> = prog.resolve(key).mapIndexed { i, rc ->
        val b = bass?.getOrNull(i) ?: return@mapIndexed rc.symbol
        rc.symbol + "/" + NoteSpeller.spell(PitchClass.of(key.value + b))
    }

    /** [grips] moved to [key] by the smaller of the two shifts (up by the key change, or an
     *  octave less) that stays on the neck (0..[maxFret]); null per bar when neither fits
     *  (that bar is voice-led). */
    fun gripsIn(key: PitchClass, maxFret: Int): List<List<Int>?>? {
        val g = grips ?: return null
        val home = defaultKey ?: return g
        val delta = ((key.value - home.value) % 12 + 12) % 12
        val shifts = listOf(delta, delta - 12).sortedBy { kotlin.math.abs(it) }
        return g.map { grip ->
            grip?.let { fr ->
                shifts.firstOrNull { d -> fr.min() + d >= 0 && fr.max() + d <= maxFret }?.let { d -> fr.map { it + d } }
            }
        }
    }
}

/**
 * A song sheet as its source lays it out: rows of chords at text columns, each over a lyric
 * line. Holds NO lyric text (the repo is public): [SheetRow.lyric] is the index of the
 * lyric line in text the owner pastes on the device ([CavaqSheets.lyricLines]).
 */
data class CavaqSheet(
    val title: String,
    val artist: String,
    val url: String,
    val rows: List<SheetRow>,
)

/** One sheet row: (text column, bar index into the sequence) per chord, over lyric line
 *  [lyric] (null = a chords-only row). */
data class SheetRow(val chords: List<Pair<Int, Int>>, val lyric: Int?)

object CavaqSheets {
    private val CHORD_TOKEN = Regex("^[A-G][#b]?(m|maj|min|dim|aug|sus|add|M)*[0-9°ø()#b+\\-]*(/[A-G][#b]?)?$")

    /**
     * The lyric lines of pasted song-sheet text, in order: blank lines, [section] labels,
     * tab lines and chord-only lines are dropped, so pasting a whole cifra (chords and
     * lyrics) or the lyrics alone gives the same list.
     */
    fun lyricLines(text: String): List<String> = text.replace("\r", "").split("\n")
        .map { it.trimEnd() }
        .filter { line ->
            // A cifra puts section labels in front of chords: "[Intro] Dm  Bm7(5-)".
            val t = line.trim().replace(Regex("^\\[[^\\]]*\\]\\s*"), "")
            val tokens = t.split(Regex("\\s+")).filter { it.isNotEmpty() && it != "|" }
            t.isNotEmpty() &&
                !(t.contains("--") && t.contains("|")) &&
                !tokens.all { CHORD_TOKEN.matches(it) }
        }

    /** Bar index → the sheet row holding it (the first one), for following the loop. */
    fun rowOfBar(sheet: CavaqSheet, bar: Int): Int? =
        sheet.rows.indexOfFirst { r -> r.chords.any { it.second == bar } }.takeIf { it >= 0 }
}

object CavaqSequences {
    private fun ac(semitone: Int, quality: String, roman: String) =
        EarTraining.AdvChord(semitone, quality, roman)

    private fun seq(
        id: String, pt: String, en: String,
        mode: TrainingMode = TrainingMode.Major,
        vararg chords: EarTraining.AdvChord,
    ) = CavaqSequence(id, pt, en, EarTraining.NamedProgression(pt, en, mode, chords.toList()))

    private fun CavaqSequence.inKey(pc: PitchClass) = copy(defaultKey = pc)

    /** One bar of a song taught with fixed grips: the chord, its grip ("3233", or
     *  space-separated past fret 9) and an optional slash bass (semitones above the tonic). */
    private class Pin(val chord: EarTraining.AdvChord, val grip: List<Int>, val bass: Int?)
    private fun pin(semitone: Int, quality: String, roman: String, grip: String, bass: Int? = null) =
        Pin(ac(semitone, quality, roman),
            if (' ' in grip) grip.split(' ').map { it.toInt() } else grip.map { it.digitToInt() }, bass)

    private fun song(id: String, pt: String, en: String, mode: TrainingMode, key: PitchClass,
                     sheet: CavaqSheet?, vararg bars: Pin) =
        CavaqSequence(id, pt, en, EarTraining.NamedProgression(pt, en, mode, bars.map { it.chord }),
            defaultKey = key, grips = bars.map { it.grip }, bass = bars.map { it.bass }, sheet = sheet)

    // ---- Trem das Onze (Adoniran Barbosa), in A minor, with Cifra Club's cavaquinho grips
    // (cifraclub.com.br/adoniran-barbosa/trem-das-onze/?instrument=cavaco). Its "°" chords
    // are diminished sevenths. Some slash labels name a bass the cavaquinho grip does not
    // put lowest; the label and grip are kept exactly as the source gives them.
    private val tDm = pin(5, "m", "iv", "3233")
    private val tBm7b5 = pin(2, "m7b5", "iiø", "3200")
    private val tAmE = pin(0, "m", "i", "2212", bass = 7)
    private val tAm = pin(0, "m", "i", "2212")
    private val tAmG = pin(0, "m", "i", "5557", bass = 10)
    private val tAmC = pin(0, "m", "i", "10 9 10 10", bass = 3)
    private val tFsDim = pin(9, "dim7", "#vi°7", "4214")
    private val tF7 = pin(8, "7", "bVI7", "3211")
    private val tE7 = pin(7, "7", "V7", "2100")
    private val tE7B = pin(7, "7", "V7", "2436", bass = 2)
    private val tE7D = pin(7, "7", "V7", "9756", bass = 5)
    private val tE7Gs = pin(7, "7", "V7", "6759", bass = 11)
    private val tE = pin(7, "", "V", "2102")
    private val tA7 = pin(0, "7", "I7", "2022")
    private val tACs = pin(0, "", "I", "7657", bass = 4)
    private val tDsDim = pin(6, "dim7", "#iv°7", "1214")
    private val tADim = pin(0, "dim7", "i°7", "4214")

    private const val TREM_URL = "https://www.cifraclub.com.br/adoniran-barbosa/trem-das-onze/?instrument=cavaco"
    private fun row(lyric: Int?, vararg chords: Pair<Int, Int>) = SheetRow(chords.toList(), lyric)

    /** The intro, as Cifra writes it: two chord lines (the second time it ends on E7). */
    private val TREM_INTRO_SHEET = CavaqSheet("Trem das Onze", "Adoniran Barbosa", TREM_URL, listOf(
        row(null, 9 to 0, 13 to 1, 22 to 2, 28 to 3, 32 to 4, 38 to 5),
        row(null, 9 to 6, 13 to 7, 17 to 8, 23 to 9, 27 to 10),
    ))

    /** The first verse: Cifra's chord columns over its lyric lines (indices into the
     *  pasted lyric text — 28 lines, four sung before the first chord change). */
    private val TREM_VERSE_SHEET = CavaqSheet("Trem das Onze", "Adoniran Barbosa", TREM_URL, listOf(
        row(0), row(1), row(2), row(3),
        row(4, 14 to 0),
        row(5, 27 to 1, 33 to 2),
        row(6),
        row(7, 15 to 3, 19 to 4),
        row(8, 2 to 5, 6 to 6, 15 to 7),
        row(9, 21 to 8),
        row(10, 11 to 9, 24 to 10),
        row(11, 2 to 11, 18 to 12),
        row(12, 6 to 13),
        row(13),
        row(14, 8 to 14),
        row(15, 15 to 15, 19 to 16),
        row(16, 2 to 17, 6 to 18, 15 to 19),
        row(17, 21 to 20),
        row(18, 11 to 21),
        row(19, 2 to 22, 9 to 23, 18 to 24),
        row(20),
        row(21, 7 to 25, 19 to 26),
        row(22, 13 to 27),
        row(23, 8 to 28),
        row(24, 5 to 29, 21 to 30),
        row(25, 2 to 31, 6 to 32, 15 to 33, 21 to 34, 25 to 35),
        row(26, 2 to 36, 8 to 37, 14 to 38, 20 to 39, 28 to 40),
        row(27, 14 to 41),
    ))

    /** The sequences, in learning order. */
    val ALL: List<CavaqSequence> = listOf(
        // Quadradinho — the staple I VI7 ii V7 turnaround (C A7 Dm G7).
        seq("quadradinho_maj", "Quadradinho", "Quadradinho", TrainingMode.Major,
            ac(0, "", "I"), ac(9, "7", "VI7"), ac(2, "m", "ii"), ac(7, "7", "V7")),
        // Sou Mais o Samba (Candeia), key of C. Two renditions of each part:
        //  • Tríades — plain triads; only the dominant-function chords (V7, and VI7 = V/ii)
        //    carry the 7th, the way roots samba cavaquinho plays it.
        //  • Com Sexta — the same, with the 6th added on the tonic only (C6): the colloquial
        //    samba tonic colour. ii stays a plain triad (Dm6 would blur the ii→V7 pull).
        // Part A — ii V7 I VI7 ii V7 I V7 (Dm G7 C A7 Dm G7 C G7).
        seq("sou_mais_o_samba_a", "Sou Mais o Samba A (Tríades)", "Sou Mais o Samba A (Triads)", TrainingMode.Major,
            ac(2, "m", "ii"), ac(7, "7", "V7"), ac(0, "", "I"), ac(9, "7", "VI7"),
            ac(2, "m", "ii"), ac(7, "7", "V7"), ac(0, "", "I"), ac(7, "7", "V7")).inKey(PitchClass.C),
        // Part B — I ii V7 I (C Dm G7 C).
        seq("sou_mais_o_samba_b", "Sou Mais o Samba B (Tríades)", "Sou Mais o Samba B (Triads)", TrainingMode.Major,
            ac(0, "", "I"), ac(2, "m", "ii"), ac(7, "7", "V7"), ac(0, "", "I")).inKey(PitchClass.C),
        // Part A with sixths — Dm G7 C6 A7 Dm G7 C6 G7.
        seq("sou_mais_o_samba_a_6", "Sou Mais o Samba A (Com Sexta)", "Sou Mais o Samba A (Added 6th)", TrainingMode.Major,
            ac(2, "m", "ii"), ac(7, "7", "V7"), ac(0, "6", "I6"), ac(9, "7", "VI7"),
            ac(2, "m", "ii"), ac(7, "7", "V7"), ac(0, "6", "I6"), ac(7, "7", "V7")).inKey(PitchClass.C),
        // Part B with sixths — C6 Dm G7 C6.
        seq("sou_mais_o_samba_b_6", "Sou Mais o Samba B (Com Sexta)", "Sou Mais o Samba B (Added 6th)", TrainingMode.Major,
            ac(0, "6", "I6"), ac(2, "m", "ii"), ac(7, "7", "V7"), ac(0, "6", "I6")).inKey(PitchClass.C),
        // Basic minor — i I7 iv V7 (Cm C7 Fm G7).
        seq("basic_min", "Sequência Menor (Básico)", "Basic Minor", TrainingMode.Minor,
            ac(0, "m", "i"), ac(0, "7", "I7"), ac(5, "m", "iv"), ac(7, "7", "V7")),
        // Médio — extended major turnaround.
        seq("medio_maj", "Sequência Médio (Maior)", "Extended Major (Médio)", TrainingMode.Major,
            ac(0, "", "I"), ac(9, "7", "VI7"), ac(2, "m", "ii"), ac(7, "7", "V7"),
            ac(7, "m", "v"), ac(0, "7", "I7"), ac(5, "", "IV"), ac(5, "m", "iv"),
            ac(4, "m", "iii"), ac(9, "7", "VI7"), ac(2, "m", "ii"), ac(7, "7", "V7"), ac(0, "", "I")),
        // Médio — extended minor sequence (Cm C7 Fm Bb7 Eb Ab Dm7b5 G7 Cm):
        // i I7 iv bVII7 bIII bVI iiø V7 i — the minor circle-of-fifths cadence.
        seq("medio_min", "Sequência Médio (Menor)", "Extended Minor (Médio)", TrainingMode.Minor,
            ac(0, "m", "i"), ac(0, "7", "I7"), ac(5, "m", "iv"), ac(10, "7", "bVII7"),
            ac(3, "", "bIII"), ac(8, "", "bVI"), ac(2, "m7b5", "iiø"), ac(7, "7", "V7"), ac(0, "m", "i")),
        // Campo harmônico — the diatonic field, for scale/mode study.
        seq("campo_maj", "Campo Harmônico Maior", "Harmonic Field (Major)", TrainingMode.Major,
            ac(0, "", "I"), ac(2, "m", "ii"), ac(4, "m", "iii"), ac(5, "", "IV"),
            ac(7, "", "V"), ac(9, "m", "vi"), ac(11, "dim", "vii°")),
        // Trem das Onze — intro (the song's signature turnaround), then the first verse.
        song("trem_das_onze_intro", "Trem das Onze — Introdução", "Trem das Onze — Intro",
            TrainingMode.Minor, PitchClass.A, TREM_INTRO_SHEET,
            tDm, tBm7b5, tAmE, tAm, tAmG, tFsDim, tF7, tE7, tE7B, tAm, tA7),
        song("trem_das_onze_verse", "Trem das Onze — Primeira Parte", "Trem das Onze — Verse",
            TrainingMode.Minor, PitchClass.A, TREM_VERSE_SHEET,
            tAm, tAmC, tAm, tE7, tA7, tDm, tBm7b5, tAm, tF7, tE7, tE7D, tE7Gs, tAm,
            tE, tAmC, tE7, tA7, tDm, tBm7b5, tAm, tF7, tE7, tE7D, tE7Gs, tAm,
            tACs, tA7, tDm, tDsDim, tADim, tE7,
            tDm, tBm7b5, tAmE, tAm, tAmG, tFsDim, tF7, tE7, tE7B, tAm, tE7),
    )

    fun byId(id: String): CavaqSequence? = ALL.firstOrNull { it.id == id }
}
