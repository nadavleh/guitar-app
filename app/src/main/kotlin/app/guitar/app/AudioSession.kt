package app.guitar.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import app.guitar.theory.AudioSessionEvent
import app.guitar.theory.AudioSessionPolicy
import app.guitar.theory.FocusAction

/**
 * Android audio-focus and becoming-noisy plumbing (backend review D1). The decisions
 * live in the pure [AudioSessionPolicy] (theory/, unit-tested, TS twin on the web);
 * this class only translates platform callbacks into [AudioSessionEvent]s.
 *
 * - [update] is called whenever "is any transport playing" changes: focus is requested
 *   (AUDIOFOCUS_GAIN, USAGE_MEDIA / CONTENT_TYPE_MUSIC) on the first start and
 *   abandoned once everything has stopped.
 * - Focus changes and ACTION_AUDIO_BECOMING_NOISY are reported to [onEvent]; the owner
 *   stops all transports when the policy says so.
 *
 * Main thread only (the focus listener is posted to the main looper).
 */
class AudioSession(
    context: Context,
    private val onEvent: (AudioSessionEvent) -> Unit,
) {
    private val appContext = context.applicationContext
    private val am = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val handler = Handler(Looper.getMainLooper())

    private var holdsFocus = false
    private var receiverRegistered = false

    private val focusRequest: AudioFocusRequest =
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            // We stop on loss rather than pause/resume, and let the system duck us for
            // short prompts (CAN_DUCK is a no-op in the policy).
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener({ change -> onFocusChange(change) }, handler)
            .build()

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                onEvent(AudioSessionEvent.BecomingNoisy)
            }
        }
    }

    /** Start listening for headphones being pulled. */
    fun start() {
        if (receiverRegistered) return
        ContextCompat.registerReceiver(
            appContext, noisyReceiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_EXPORTED,   // a system broadcast
        )
        receiverRegistered = true
    }

    /** Stop listening and give focus back. */
    fun stop() {
        if (receiverRegistered) {
            runCatching { appContext.unregisterReceiver(noisyReceiver) }
            receiverRegistered = false
        }
        if (holdsFocus) {
            am.abandonAudioFocusRequest(focusRequest)
            holdsFocus = false
        }
    }

    /** Hold focus exactly while [anyPlaying]. A refused request (e.g. during a phone
     *  call) is treated as an immediate focus loss, so the transport stops again. */
    fun update(anyPlaying: Boolean) {
        when (AudioSessionPolicy.focusAction(anyPlaying, holdsFocus)) {
            FocusAction.Request -> {
                val r = am.requestAudioFocus(focusRequest)
                holdsFocus = r == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                if (!holdsFocus) onEvent(AudioSessionEvent.FocusLossTransient)
            }
            FocusAction.Abandon -> {
                am.abandonAudioFocusRequest(focusRequest)
                holdsFocus = false
            }
            FocusAction.None -> Unit
        }
    }

    private fun onFocusChange(change: Int) {
        val event = when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> AudioSessionEvent.FocusLoss
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> AudioSessionEvent.FocusLossTransient
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> AudioSessionEvent.FocusLossTransientCanDuck
            AudioManager.AUDIOFOCUS_GAIN -> AudioSessionEvent.FocusGain
            else -> return
        }
        // A permanent loss means the system already took focus away from us.
        if (event == AudioSessionEvent.FocusLoss) holdsFocus = false
        onEvent(event)
    }
}
