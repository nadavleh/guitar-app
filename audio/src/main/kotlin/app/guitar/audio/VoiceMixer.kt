package app.guitar.audio

import java.util.concurrent.ConcurrentLinkedQueue

/** One active voice in the mixer: a pull [source] plus per-voice controls. In M1
 *  only [gain] and [delayFrames] were used; M2 adds [envelope] (attack declick +
 *  release-based stop/steal). [pan] arrives in M3: -1 = hard left, 0 = center,
 *  1 = hard right (constant-power via [Panner.gains]). */
class MixVoice(
    val source: VoiceSource,
    var gain: Float = 1f,
    delayFrames: Int = 0,
    val envelope: AmpEnvelope = AmpEnvelope(48000, attackMs = 0.0, releaseMs = 0.0),
    pan: Double = 0.0,
    var reverbSend: Float = 0f,
    /** Self-choke group: adding a new voice with the same key schedules this
     *  voice's release at the new one's start (see [VoiceMixer.addAndCap]). */
    val chokeKey: String? = null,
    /** Bus label for [VoiceMixer.releaseGroup] — "which voices are these?" — with
     *  NO behaviour of its own on add. Distinct from [chokeKey] on purpose: a chord
     *  is many voices that must all sound together, so they cannot self-choke each
     *  other; the caller damps the whole group explicitly when the next chord lands. */
    val group: String? = null,
) {
    /** Constant-power L/R gains for [pan], cached so the audio thread doesn't
     *  allocate a Pair per voice per block. Recomputed whenever [pan] is set. */
    var panGainL: Float = 0f
        private set
    var panGainR: Float = 0f
        private set

    var pan: Double = pan
        set(value) { field = value; updatePanGains() }

    init { updatePanGains() }

    private fun updatePanGains() {
        val (l, r) = Panner.gains(pan)
        panGainL = l
        panGainR = r
    }

    /** Frames still to wait before this voice starts sounding (mixer clock). */
    var remainingDelay: Int = delayFrames.coerceAtLeast(0)

    /** Frames until this voice is released (choked by a newer same-key voice);
     *  -1 = no scheduled choke. Counted down block-by-block in [VoiceMixer.mixBlock]. */
    var releaseIn: Int = -1
    /** Peak |post-gain sample| of the most recent block this voice contributed to,
     *  for quietest-voice stealing. Initialized high so a freshly-added voice (not
     *  yet mixed) is the last [VoiceMixer.capVoices] steal target. */
    var lastPeak: Float = Float.MAX_VALUE

    /** Insertion order, stamped by the mixer (the voice list itself is unordered). */
    internal var seq: Long = 0L
}

/** Headless real-time mixer: sums active voices into stereo L/R blocks. No Android
 *  API — unit-testable on the JVM. Each voice is split into L/R via constant-power
 *  [Panner.gains] on [MixVoice.pan]; center pan (0.0) still yields L == R. The master
 *  bus runs reverb return -> EQ -> speaker bass boost -> look-ahead limiter.
 *
 *  THREADING (single consumer, lock-free): every public mutator ([add], [addAndCap],
 *  [releaseAll], [releaseGroup], [setEq], [clearReverb], ...) only enqueues a command on
 *  a [ConcurrentLinkedQueue]; the commands are applied at the top of [mixBlock] (or
 *  [isIdle]) on the output thread, which alone owns the voice list and the DSP state.
 *  So a caller can never block the audio thread, and the audio thread never takes a
 *  lock. A voice handed to the mixer must not be mutated by the caller afterwards.
 *  [mixBlock] / [isIdle] / [activeCount] / [isRingingOut] belong to one thread. */
class VoiceMixer(
    val sampleRate: Int,
    limiterLookaheadMs: Double = SoftLimiter.DEFAULT_LOOKAHEAD_MS,
) {
    private val voices = ArrayList<MixVoice>()
    private val commands = ConcurrentLinkedQueue<Command>()
    private val scratch = FloatArray(4096)
    private val limiter = SoftLimiter(sampleRate, lookaheadMs = limiterLookaheadMs)
    private val freeverb = Freeverb(sampleRate)
    private val eq = ThreeBandEq(sampleRate)
    private val speakerBoost = SpeakerBassBoost(sampleRate)
    private var sendL = FloatArray(4096)
    private var sendR = FloatArray(4096)
    private var addSeq = 0L

    /**
     * Monotonic count of output frames this mixer has produced (mixed blocks AND the idle
     * silence blocks the output thread writes, see [advanceIdle]) — the audio clock that
     * sequencers schedule against with [addAtFrame] (review C4). Written by the output
     * thread only; readable from any thread.
     */
    @Volatile var framesMixed: Long = 0L
        private set

    /** Output thread: count an idle (silence) block the mixer did not render. */
    fun advanceIdle(count: Int) { if (count > 0) framesMixed += count }

    /** Output thread, while the stream is parked: carry the clock forward to [frame]
     *  (estimated from the wall clock) so it keeps running in real time. Never goes back. */
    fun syncIdleClock(frame: Long) { if (frame > framesMixed) framesMixed = frame }

    /** Output delay (frames) added by the limiter's look-ahead. */
    val latencyFrames: Int get() = limiter.latencyFrames

    // Reverb return gain, ducked to 0 (~10 ms) around a [clearReverb] so the cut never clicks.
    private var returnGain = 1f
    private var duck = Duck.NONE
    private val duckStep = 1f / (sampleRate * REVERB_DUCK_MS / 1000f).coerceAtLeast(1f)

    private enum class Duck { NONE, DOWN, HELD, UP }
    /** Frame a [clearReverbAtFrame] targets (-1 = none pending) and the duck's length. */
    private var pendingCutAt = -1L
    private val duckFrames = (sampleRate * REVERB_DUCK_MS / 1000.0).toLong()

    private sealed class Command {
        class Add(val voice: MixVoice, val cap: Int) : Command()
        class AddAll(val voices: List<MixVoice>, val cap: Int) : Command()
        class AddAt(val voice: MixVoice, val frame: Long, val cap: Int) : Command()
        class AddAllAt(val voices: List<MixVoice>, val frame: Long, val cap: Int) : Command()
        class ReleaseGroupAt(val group: String, val frame: Long) : Command()
        class CutReverbAt(val frame: Long) : Command()
        class Cap(val max: Int) : Command()
        object Clear : Command()
        object ReleaseAll : Command()
        class ReleaseGroup(val group: String) : Command()
        class Eq(val bass: Float, val mid: Float, val treble: Float) : Command()
        class SpeakerBoost(val on: Boolean) : Command()
        object CutReverb : Command()
    }

    /** Voices the mixing thread currently owns (commands not yet drained are not counted). */
    val activeCount: Int get() = voices.size

    /** True once every voice has finished AND the reverb send bus has decayed below
     *  its ringing-out threshold AND the limiter's delay line is empty — the output loop
     *  may then stop mixing without truncating a reverb tail. */
    fun isRingingOut(): Boolean = voices.isEmpty() && freeverb.isRingingOut() && limiter.isFlushed

    /** Output-thread check before skipping a block: applies pending commands first, so a
     *  voice enqueued a moment ago is never mistaken for silence. */
    fun isIdle(): Boolean {
        drainCommands()
        return duck == Duck.NONE && isRingingOut()
    }

    fun add(v: MixVoice) { commands.add(Command.Add(v, Int.MAX_VALUE)) }
    fun clear() { commands.add(Command.Clear) }

    /** Release every active voice (fade-out) instead of hard-cutting. Voices
     *  self-remove from [mixBlock] once their envelope reaches silence. */
    fun releaseAll() { commands.add(Command.ReleaseAll) }

    /** Release (fade out) every voice tagged [group], leaving every other voice alone.
     *  The chord bus uses this so a new chord damps the previous one without touching
     *  the drums or the metronome — a sampled voicing ignores `sustainMillis` and would
     *  otherwise ring straight through the next chord of a progression. */
    fun releaseGroup(group: String) { commands.add(Command.ReleaseGroup(group)) }

    fun setEq(bassDb: Float, midDb: Float, trebleDb: Float) { commands.add(Command.Eq(bassDb, midDb, trebleDb)) }
    /** Phone-speaker bass compensation (see [SpeakerBassBoost]); the app flips it on route changes. */
    fun setSpeakerBassBoost(on: Boolean) { commands.add(Command.SpeakerBoost(on)) }

    /** Flush the reverb tail so a previous chord's ambience doesn't ring over the next:
     *  the return is ramped to 0 over [REVERB_DUCK_MS], the reverb state cleared while
     *  silent, and the return ramped back — no click from cutting a ringing tail. */
    fun clearReverb() { commands.add(Command.CutReverb) }

    /** Enforce the voice cap (see [applyCap]). */
    fun capVoices(max: Int) { commands.add(Command.Cap(max)) }

    /** Add a voice and trim to the cap, applied together on the output thread.
     *  A voice with a [MixVoice.chokeKey] schedules the release of the previous
     *  same-key voice at its own start (a pandeiro hand damps the old stroke
     *  when the new one lands) — hits per key arrive in time order. */
    fun addAndCap(v: MixVoice, max: Int) { commands.add(Command.Add(v, max)) }

    /** Add several voices as ONE command, then trim to the cap. They are inserted in the same
     *  drain, i.e. before the same block, so their [MixVoice.remainingDelay]s share one origin:
     *  a strum's onsets land exactly `delayFrames` apart (A4) — separate [addAndCap] calls could
     *  straddle a block boundary and shift the later notes by a whole block. */
    fun addAllAndCap(vs: List<MixVoice>, max: Int) {
        if (vs.isNotEmpty()) commands.add(Command.AddAll(vs, max))
    }

    /** Add [v] so it starts sounding at ABSOLUTE output frame [frame] on [framesMixed]'s
     *  clock (sample-accurate, independent of when the command is drained). A frame
     *  already in the past starts at once. Then trim to the cap. */
    fun addAtFrame(v: MixVoice, frame: Long, max: Int) { commands.add(Command.AddAt(v, frame, max)) }

    /** [addAllAndCap] at an ABSOLUTE output frame (review C5): every voice keeps its own
     *  relative onset ([MixVoice.remainingDelay], e.g. a strum offset) and its own scheduled
     *  release ([MixVoice.releaseIn], a gate), both shifted so that offset 0 = [frame]. A frame
     *  already past starts at once. Used by chord loops to put a whole strum on the audio clock. */
    fun addAllAtFrame(vs: List<MixVoice>, frame: Long, max: Int) {
        if (vs.isNotEmpty()) commands.add(Command.AddAllAt(vs, frame, max))
    }

    /** [releaseGroup] at an ABSOLUTE output frame: every [group] voice present when the
     *  command is drained is released when the clock reaches [frame] (block-granular, like
     *  every scheduled choke); voices added afterwards (the next chord) are untouched. */
    fun releaseGroupAtFrame(group: String, frame: Long) { commands.add(Command.ReleaseGroupAt(group, frame)) }

    /** [clearReverb] timed so the reverb return is fully ducked by [frame] — a chord loop
     *  cuts the previous chord's tail right at the next chord's onset, not when the
     *  scheduler happened to queue it. */
    fun clearReverbAtFrame(frame: Long) { commands.add(Command.CutReverbAt(frame)) }

    private fun insert(v: MixVoice) {
        if (v.chokeKey != null) {
            // The most recently added voice with this key (the list is unordered —
            // removal swaps — so pick by sequence number).
            var prev: MixVoice? = null
            for (i in voices.indices) {
                val o = voices[i]
                if (o.chokeKey == v.chokeKey && (prev == null || o.seq > prev.seq)) prev = o
            }
            prev?.releaseIn = v.remainingDelay
        }
        v.seq = addSeq++
        voices.add(v)
    }

    private fun drainCommands() {
        while (true) {
            when (val c = commands.poll() ?: return) {
                is Command.Add -> {
                    insert(c.voice)
                    if (c.cap != Int.MAX_VALUE) applyCap(c.cap)
                }
                is Command.AddAll -> {
                    for (i in c.voices.indices) insert(c.voices[i])
                    if (c.cap != Int.MAX_VALUE) applyCap(c.cap)
                }
                is Command.AddAt -> {
                    c.voice.remainingDelay = (c.frame - framesMixed).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
                    insert(c.voice)
                    if (c.cap != Int.MAX_VALUE) applyCap(c.cap)
                }
                is Command.AddAllAt -> {
                    val base = (c.frame - framesMixed).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
                    for (i in c.voices.indices) {
                        val v = c.voices[i]
                        v.remainingDelay = (v.remainingDelay.toLong() + base).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                        if (v.releaseIn >= 0) v.releaseIn = (v.releaseIn.toLong() + base).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                        insert(v)
                    }
                    if (c.cap != Int.MAX_VALUE) applyCap(c.cap)
                }
                is Command.ReleaseGroupAt -> {
                    val d = c.frame - framesMixed
                    for (i in voices.indices) {
                        val v = voices[i]
                        if (v.group != c.group) continue
                        if (d <= 0L) { v.envelope.release(); continue }
                        val di = d.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                        if (v.releaseIn < 0 || di < v.releaseIn) v.releaseIn = di
                    }
                }
                is Command.CutReverbAt -> pendingCutAt = c.frame
                is Command.Cap -> applyCap(c.max)
                Command.Clear -> voices.clear()
                Command.ReleaseAll -> for (i in voices.indices) voices[i].envelope.release()
                is Command.ReleaseGroup -> for (i in voices.indices) {
                    val v = voices[i]
                    if (v.group == c.group) v.envelope.release()
                }
                is Command.Eq -> eq.setGainsDb(c.bass, c.mid, c.treble)
                is Command.SpeakerBoost -> speakerBoost.enabled = c.on
                Command.CutReverb -> if (duck != Duck.HELD) duck = Duck.DOWN
            }
        }
    }

    /** Voice stealing. Only AUDIBLE voices count toward [max]: a voice still waiting on its
     *  scheduling delay (a pre-queued drum hit) or already fading out costs a few
     *  multiplies, not a voice slot. While over the cap, release the quietest audible
     *  voice (a fresh, not-yet-mixed voice reads as loudest and is taken last). */
    private fun applyCap(max: Int) {
        var audible = 0
        for (i in voices.indices) if (countsTowardCap(voices[i])) audible++
        while (audible > max) {
            var quietest: MixVoice? = null
            for (i in voices.indices) {
                val v = voices[i]
                if (countsTowardCap(v) && (quietest == null || v.lastPeak < quietest.lastPeak)) quietest = v
            }
            if (quietest == null) break
            quietest.envelope.release()
            audible--
        }
    }

    private fun countsTowardCap(v: MixVoice): Boolean = v.remainingDelay == 0 && !v.envelope.isReleasing

    /** Mix [count] frames. outL/outR must be >= count. Call from the output thread only. */
    fun mixBlock(outL: FloatArray, outR: FloatArray, count: Int) {
        drainCommands()
        // A scheduled reverb cut: start the duck so the return is silent by the target frame.
        if (pendingCutAt >= 0L && framesMixed + count >= pendingCutAt - duckFrames) {
            pendingCutAt = -1L
            if (duck != Duck.HELD) duck = Duck.DOWN
        }
        if (sendL.size < count) { sendL = FloatArray(count); sendR = FloatArray(count) }
        outL.fill(0f, 0, count); outR.fill(0f, 0, count); sendL.fill(0f, 0, count); sendR.fill(0f, 0, count)
        var idx = 0
        while (idx < voices.size) {
            val v = voices[idx]
            // Scheduled choke: release once the countdown reaches this block
            // (block-granular — well under the 20 ms release fade itself).
            if (v.releaseIn >= 0) {
                v.releaseIn -= count
                if (v.releaseIn < 0) v.envelope.release()
            }
            var i = 0
            // Consume any scheduling delay first.
            if (v.remainingDelay > 0) {
                val d = minOf(v.remainingDelay, count)
                v.remainingDelay -= d
                i = d
            }
            var produced = false
            var peak = 0f
            val gL = v.panGainL
            val gR = v.panGainR
            val gain = v.gain
            val send = v.reverbSend
            while (i < count) {
                val want = minOf(count - i, scratch.size)
                val n = v.source.render(scratch, want)
                if (n <= 0) break
                produced = true
                v.envelope.applyInPlace(scratch, n)     // scratch now enveloped
                for (j in 0 until n) {
                    val s = scratch[j] * gain
                    val a = kotlin.math.abs(s); if (a > peak) peak = a
                    val l = s * gL
                    val r = s * gR
                    outL[i + j] += l
                    outR[i + j] += r
                    sendL[i + j] += l * send
                    sendR[i + j] += r * send
                }
                i += n
                if (n < want) break
            }
            if (produced) v.lastPeak = peak
            if (v.envelope.isSilent || (v.source.isFinished && v.remainingDelay == 0)) {
                // Swap-remove: O(1), no iterator allocation; order does not matter (see seq).
                val last = voices.size - 1
                voices[idx] = voices[last]
                voices.removeAt(last)
            } else {
                idx++
            }
        }
        freeverb.process(sendL, sendR, count)       // the send bus now holds the wet signal only
        mixReverbReturn(outL, outR, count)
        eq.process(outL, outR, count)
        speakerBoost.process(outL, outR, count)
        limiter.process(outL, outR, count)
        framesMixed += count
    }

    private fun mixReverbReturn(outL: FloatArray, outR: FloatArray, count: Int) {
        if (duck == Duck.NONE) {
            for (i in 0 until count) { outL[i] += sendL[i]; outR[i] += sendR[i] }
            return
        }
        var g = returnGain
        for (i in 0 until count) {
            when (duck) {
                Duck.DOWN -> { g -= duckStep; if (g <= 0f) { g = 0f; duck = Duck.HELD } }
                Duck.UP -> { g += duckStep; if (g >= 1f) { g = 1f; duck = Duck.NONE } }
                else -> {}
            }
            outL[i] += sendL[i] * g; outR[i] += sendR[i] * g
        }
        returnGain = g
        if (duck == Duck.HELD) {
            // Fully ducked: the tail is inaudible, so flushing it now cannot click. The
            // next block's reverb starts clean and the return glides back up.
            freeverb.clear()
            duck = Duck.UP
        }
    }

    companion object {
        /** Voice cap (audible voices only — see [applyCap]). Mixing is cheap; this only
         *  guards against a runaway, not against a busy groove. */
        const val DEFAULT_MAX_VOICES = 48
        /** Reverb-return duck time around [clearReverb]. */
        const val REVERB_DUCK_MS = 10f
    }
}
