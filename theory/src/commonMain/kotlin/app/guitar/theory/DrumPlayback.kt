package app.guitar.theory

/**
 * Pure scheduling rules of the drum looper and the block player, lifted out of their
 * state classes' step sources (review G1) so the timing and the block's opening / return
 * rules are unit-testable without an audio engine.
 *
 * Mirror: chorect-web/src/theory/drumPlayback.ts (`drumPlayback*` / `block*` functions).
 */
object DrumPlayback {

    /** The swing a looper track plays with: the global swing overrides when nonzero. */
    fun effectiveTrackSwing(globalSwing: Int, trackSwing: Int): Int = if (globalSwing > 0) globalSwing else trackSwing

    /**
     * Prefix sums (ms) of how far a track's swung slots run from the master clock's: entry
     * k is the onset shift of slot k (≤ 0 = the track anticipates). The track term uses the
     * TRACK's swing + model, the master term the global ones. Length slots + 1.
     */
    fun trackOnsetDeltaPrefix(
        meter: PercussionMeter, bpm: Int, slots: Int,
        trackSwing: Int, trackModel: SwingModel, swing: Int, model: SwingModel,
    ): DoubleArray {
        val prefix = DoubleArray(slots + 1)
        for (k in 0 until slots) {
            prefix[k + 1] = prefix[k] + (PercussionTiming.swungSlotMsExact(k, bpm, trackSwing, meter, trackModel) -
                PercussionTiming.swungSlotMsExact(k, bpm, swing, meter, model))
        }
        return prefix
    }

    /** What block [track] plays at ABSOLUTE column [colIndex] of a [cols]-column loop: its
     *  OPENING at column 0 (if set), its cells afterwards; nothing before the start. */
    fun blockPhraseAt(track: BlockTrack, colIndex: Int, cols: Int): PercussionBuiltins.PresetTrack? = when {
        colIndex < 0 -> null
        colIndex == 0 && track.opening != null -> track.opening
        else -> track.cells[colIndex % cols]
    }

    /** The 16-slot template [track] plays at absolute column [colIndex]: the return rule
     *  reads what actually sounded in the column before. */
    fun blockLaneTemplate(track: BlockTrack, colIndex: Int, cols: Int): List<Int?>? =
        materializedTemplate(blockPhraseAt(track, colIndex, cols), blockPhraseAt(track, colIndex - 1, cols))

    /** A block hit's offset (ms) from its straight 16th: the phrase's own swung onset from
     *  the column start minus the straight slot's. */
    fun blockHitOffsetMs(slot: Int, bpm: Int, swing: Int, meter: PercussionMeter): Double =
        PercussionTiming.swungOnsetMsExact(slot, bpm, swing, meter) -
            PercussionTiming.swungOnsetMsExact(0, bpm, swing, meter) -
            slot * PercussionTiming.slotMsExact(bpm, meter.division)

    /** The voice index of a stored cell value. */
    fun cellVoice(raw: Int): Int = raw % PERCUSSION_ACCENT

    /** Gain of a stored cell value at [master]: accents ~1.4×, dynamics 100/75/50/25 %. */
    fun cellGain(raw: Int, master: Float): Float {
        val accented = (raw / PERCUSSION_ACCENT) % 10 == 1
        val dyn = raw / PERCUSSION_DYN
        return master * (if (accented) 1.4f else 1f) * PERCUSSION_DYN_FACTORS[dyn]
    }
}

/**
 * The cavaquinho progression looper's voicing: candidate grips per chord and the
 * voice-led path over the whole loop (lifted out of the app's CavaqProgState, review G1).
 *
 * Mirror: chorect-web/src/theory/drumPlayback.ts (`cavaqProg*` functions).
 */
object CavaqProgVoicing {
    private val gen = ChordShapeGenerator()

    private fun minFret(sh: ChordShape) = sh.frets.filterNotNull().minOrNull() ?: 0

    /** All candidate grips of a chord: on a 4-string tuning the comprehensive pool
     *  (complete + rootless + no-5th shell), otherwise the CAGED generator. */
    fun voicings(root: PitchClass, q: ChordQuality, tuning: Tuning, maxFret: Int): List<ChordShape> =
        if (tuning.stringCount == 4) cavaquinhoVoicingPool(root, q, tuning, maxFret = maxFret)
        else gen.shapesFor(root, q, tuning, frets = maxFret)

    /** The first chord's grips, low → high on the neck, without open-string copies. */
    fun firstShapes(resolved: List<ResolvedChord>, tuning: Tuning, maxFret: Int): List<ChordShape> {
        val first = resolved.firstOrNull() ?: return emptyList()
        val (root, q) = ChordLibrary.parse(first.symbol) ?: return emptyList()
        return CavaqForms.dropOpenStringCopies(voicings(root, q, tuning, maxFret).sortedBy { minFret(it) })
    }

    /** Positions the sequence offers (>= 1). */
    fun positionCount(resolved: List<ResolvedChord>, tuning: Tuning, maxFret: Int): Int =
        firstShapes(resolved, tuning, maxFret).size.coerceAtLeast(1)

    /** A sequence's fixed grips in [key] as shapes (null per bar = voice-led), or null when
     *  it has none or [tuning] is not the DGBD cavaquinho they are written for. */
    fun pinned(seq: CavaqSequence, key: PitchClass, tuning: Tuning, maxFret: Int): List<ChordShape?>? {
        if (tuning != Tunings.cavaqDgbd) return null
        val grips = seq.gripsIn(key, maxFret) ?: return null
        return seq.prog.resolve(key).mapIndexed { i, rc ->
            val g = grips.getOrNull(i) ?: return@mapIndexed null
            val (root, q) = ChordLibrary.parse(rc.symbol) ?: return@mapIndexed null
            ChordShape(rc.symbol, root, q, g, tuning, templateName = "song")
        }
    }

    /** The loop solved at once (Viterbi): bar 0 at [positionIndex], the wrap-around
     *  charged, a returning chord keeping its grip. Null for an unplayable chord. A bar
     *  with a [pinned] grip plays exactly that grip. */
    fun shapes(
        resolved: List<ResolvedChord>, tuning: Tuning, positionIndex: Int, maxFret: Int,
        pinned: List<ChordShape?>? = null,
    ): List<ChordShape?> {
        val starts = pinned?.getOrNull(0)?.let { listOf(it) } ?: firstShapes(resolved, tuning, maxFret)
        val cands: List<List<ChordShape>> = resolved.mapIndexed { i, rc ->
            val p = ChordLibrary.parse(rc.symbol)
            val pin = pinned?.getOrNull(i)
            when {
                pin != null -> listOf(pin)
                p == null -> emptyList()
                i == 0 -> starts
                else -> voicings(p.first, p.second, tuning, maxFret)
            }
        }
        val fixed = if (starts.isNotEmpty()) positionIndex.coerceIn(0, starts.size - 1) else null
        val pick = VoiceLeading.bestPath(
            cands, loop = true,
            fixedFirst = fixed.takeIf { cands.firstOrNull()?.isNotEmpty() == true },
            keys = resolved.map { it.symbol },
        )
        return pick.mapIndexed { i, k -> k?.let { cands[i][it] } }
    }
}
