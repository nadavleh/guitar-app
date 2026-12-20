package app.guitar.audio

/**
 * Produce the next block of interleaved stereo PCM for the output thread: the mixed
 * voices, or silence when nothing is sounding.
 *
 * Always fills `frames * 2` shorts of [chunk], so the output thread can keep feeding the
 * AudioTrack while idle — see the keep-warm note in AudioTrackEngine's output loop.
 * When idle it emits zeros directly instead of running the reverb / EQ / limiter chain
 * over silence, so staying warm costs almost no CPU.
 *
 * Returns true when the block carries audio (i.e. voices were mixed).
 *
 * Free function with no Android dependency so the pacing contract stays JVM-testable.
 */
internal fun nextOutputBlock(
    mixer: VoiceMixer,
    l: FloatArray,
    r: FloatArray,
    chunk: ShortArray,
    frames: Int,
    /** Count the silence block on the mixer's frame clock (false while the stream is
     *  parked: then no block reaches the device and the clock follows the wall clock). */
    advanceIdleClock: Boolean = true,
): Boolean {
    if (mixer.isIdle()) {
        java.util.Arrays.fill(chunk, 0, frames * 2, 0)
        if (advanceIdleClock) mixer.advanceIdle(frames)
        return false
    }
    mixer.mixBlock(l, r, frames)
    for (i in 0 until frames) {
        chunk[2 * i] = floatToPcm16(l[i])
        chunk[2 * i + 1] = floatToPcm16(r[i])
    }
    return true
}

/** One float sample (nominal -1..1) to 16-bit PCM, ROUNDED to the nearest step:
 *  truncating toward zero (the old `toInt()`) adds a small signal-correlated
 *  distortion on quiet tails. Clamped; NaN maps to 0 (Math.round never throws). */
internal fun floatToPcm16(x: Float): Short =
    Math.round(x * 32767f).coerceIn(-32768, 32767).toShort()
