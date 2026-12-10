package app.guitar.app

import app.guitar.audio.AudioEngine
import app.guitar.theory.SequencerClock
import app.guitar.theory.StepSequencer
import app.guitar.theory.StepSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** One drum/click hit for the engine: a cached one-shot buffer, its gain and self-choke key. */
class SeqHit(val samples: FloatArray, val gain: Float, val chokeKey: String? = null)

/**
 * [SequencerClock] on the audio engine's own frame counter (review C4): onsets go to
 * [AudioEngine.playSamplesAtFrame] as absolute frames, so neither the scheduler thread's
 * wake-up nor the mixer's drain time moves a hit. [sleepUntil] only paces the loop.
 */
class EngineSequencerClock(private val audio: AudioEngine) : SequencerClock<SeqHit> {
    override fun nowFrames(): Long = audio.nowFrames()
    override fun scheduleAt(frame: Long, event: SeqHit) =
        audio.playSamplesAtFrame(event.samples, event.gain, frame, event.chokeKey)
    override suspend fun sleepUntil(frame: Long) = sleepUntilFrame(audio, frame)
}

private suspend fun sleepUntilFrame(audio: AudioEngine, frame: Long) {
    val ms = (frame - audio.nowFrames()) * 1000L / audio.sampleRate
    delay(ms.coerceAtLeast(1L))
}

/** A scheduled engine call (review C5): the chord loops' event type. [fire] receives the
 *  ABSOLUTE frame the event belongs to and hands it to a frame-accurate engine method
 *  ([AudioEngine.playChordAt], [AudioEngine.chokeChordsAt], [AudioEngine.playSamplesAtFrame]).
 *  Runs on the sequencer thread ([Dispatchers.Default]): audio calls only, no UI state —
 *  playhead updates belong in the cue, which runs on Main. */
fun interface SeqAction { fun fire(frame: Long) }

/** [SequencerClock] whose events are [SeqAction]s, on the engine's frame counter. */
class ActionSequencerClock(private val audio: AudioEngine) : SequencerClock<SeqAction> {
    override fun nowFrames(): Long = audio.nowFrames()
    override fun scheduleAt(frame: Long, event: SeqAction) = event.fire(frame)
    override suspend fun sleepUntil(frame: Long) = sleepUntilFrame(audio, frame)
}

/**
 * Run [source] on a [StepSequencer] OFF the main thread (review C2): the scheduling loop
 * lives on [Dispatchers.Default], so a recomposition or GC pause on Main can no longer
 * make hits late; only the playhead cues are posted to Main (fire-and-forget children of
 * the returned job, so a stop cancels any cue still in flight). Compose snapshot state the
 * source reads (pattern, tempo, mutes) is safe to read from this thread.
 *
 * [onFinished] runs on Main when the source ends the sequence by itself.
 */
fun <C> CoroutineScope.launchSequencer(
    audio: AudioEngine,
    source: StepSource<SeqHit, C>,
    startLeadSec: Double = SEQ_START_LEAD_SEC,
    playing: () -> Boolean,
    onCue: (C) -> Unit,
    onFinished: () -> Unit = {},
): Job = launchSequencerOn(EngineSequencerClock(audio), audio.sampleRate, source, startLeadSec, playing, onCue, onFinished)

/** [launchSequencer] for scheduled engine calls (the chord loops, review C5). */
fun <C> CoroutineScope.launchActionSequencer(
    audio: AudioEngine,
    source: StepSource<SeqAction, C>,
    startLeadSec: Double = SEQ_START_LEAD_SEC,
    playing: () -> Boolean,
    onCue: (C) -> Unit,
    onFinished: () -> Unit = {},
): Job = launchSequencerOn(ActionSequencerClock(audio), audio.sampleRate, source, startLeadSec, playing, onCue, onFinished)

/** The shared driver loop, for any event type / clock. */
fun <E, C> CoroutineScope.launchSequencerOn(
    clock: SequencerClock<E>,
    sampleRate: Int,
    source: StepSource<E, C>,
    startLeadSec: Double,
    playing: () -> Boolean,
    onCue: (C) -> Unit,
    onFinished: () -> Unit,
): Job = launch(Dispatchers.Default) {
    val seq = StepSequencer(source, sampleRate)
    seq.start(clock.nowFrames() + (startLeadSec * sampleRate).toLong())
    val due = ArrayList<C>()
    val maxSleep = (StepSequencer.MAX_SLEEP_SEC * sampleRate).toLong()
    while (isActive && playing()) {
        val wake = seq.pump(clock) { due.add(it) }
        if (due.isNotEmpty()) {
            val batch = ArrayList(due)
            due.clear()
            launch(Dispatchers.Main) { if (playing()) batch.forEach(onCue) }
        }
        if (seq.finished && wake == Long.MAX_VALUE) {
            launch(Dispatchers.Main) { onFinished() }
            break
        }
        val now = clock.nowFrames()
        clock.sleepUntil(minOf(wake, now + maxSleep).coerceAtLeast(now + 1))
    }
}

/** Lead before step 0 so the first hit is scheduled, not already late. */
const val SEQ_START_LEAD_SEC = 0.02
