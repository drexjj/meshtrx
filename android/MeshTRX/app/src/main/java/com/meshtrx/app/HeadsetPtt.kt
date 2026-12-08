package com.meshtrx.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.ToneGenerator
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent

/**
 * A Bluetooth headset button as PTT.
 *
 * A headset can't "hold": on a press it sends a short event, not
 * a "pressed / released" pair. So the button toggles: press — transmission
 * starts, press again — it ends; the 10 s limit stops the transmission by itself, as always.
 *
 * Talk into the headset, not into the phone in your pocket: during a transmission the sound
 * goes through the headset's voice channel (SCO). It's 8 kHz anyway — exactly as much
 * as Codec2 takes, so there's no quality loss.
 */
class HeadsetPtt(private val context: Context, private val onToggle: () -> Unit) {

    companion object {
        private const val TAG = "HeadsetPtt"
        private const val SCO_WAIT_MS = 2000L
        // What headsets and selfie buttons send on a press
        private val KEYS = setOf(
            KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE
        )
    }

    private val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val handler = Handler(Looper.getMainLooper())
    private var session: MediaSession? = null
    private var scoOn = false
    private var scoReceiver: BroadcastReceiver? = null
    private var savedMode = AudioManager.MODE_NORMAL

    val isEnabled: Boolean get() = session != null

    /** Catch the button. Android gives it to the session that last played sound —
     *  so the session is marked "playing": voice reception in MeshTRX runs all the time anyway. */
    fun enable() {
        if (session != null) return
        session = MediaSession(context, "MeshTRX PTT").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onMediaButtonEvent(intent: Intent): Boolean {
                    @Suppress("DEPRECATION")
                    val ev = (if (Build.VERSION.SDK_INT >= 33)
                        intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
                    else intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)) ?: return false
                    if (ev.keyCode !in KEYS) return false
                    if (ev.action == KeyEvent.ACTION_DOWN && ev.repeatCount == 0) {
                        Log.d(TAG, "headset button: ${KeyEvent.keyCodeToString(ev.keyCode)}")
                        onToggle()
                    }
                    return true
                }
            })
            setPlaybackState(PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE)
                .setState(PlaybackState.STATE_PLAYING, 0, 1f)
                .build())
            isActive = true
        }
        Log.d(TAG, "headset button enabled")
    }

    fun disable() {
        stopSco()
        session?.release()
        session = null
    }

    /** A short "transmission started" signal: the screen is off, otherwise you can't tell whether it worked. */
    fun beep() {
        try {
            val tg = ToneGenerator(AudioManager.STREAM_MUSIC, 60)
            tg.startTone(ToneGenerator.TONE_PROP_BEEP, 120)
            handler.postDelayed({ tg.release() }, 300)
        } catch (e: Exception) {
            Log.w(TAG, "beep did not play: ${e.message}")
        }
    }

    /** The headset microphone, if it's connected; null — record from the phone. */
    fun scoInput(): AudioDeviceInfo? =
        am.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }

    /** Enable the headset's voice channel and then call [then]. No headset,
     *  or it didn't answer within 2 s — [then] is called anyway: we talk into the phone. */
    fun startSco(then: () -> Unit) {
        if (scoOn || scoInput() == null) { then(); return }
        savedMode = am.mode
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        scoOn = true
        if (Build.VERSION.SDK_INT >= 31) {
            val dev = am.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
            if (dev != null && am.setCommunicationDevice(dev)) { then(); return }
        }
        var done = false
        val finish = { if (!done) { done = true; then() } }
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                if (i.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -1) == AudioManager.SCO_AUDIO_STATE_CONNECTED) finish()
            }
        }
        scoReceiver = r
        context.registerReceiver(r, IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED))
        @Suppress("DEPRECATION")
        run { am.startBluetoothSco(); am.isBluetoothScoOn = true }
        handler.postDelayed({ finish() }, SCO_WAIT_MS)
    }

    fun stopSco() {
        if (!scoOn) return
        scoOn = false
        scoReceiver?.let { try { context.unregisterReceiver(it) } catch (_: Exception) {} }
        scoReceiver = null
        if (Build.VERSION.SDK_INT >= 31) am.clearCommunicationDevice()
        @Suppress("DEPRECATION")
        run { am.isBluetoothScoOn = false; am.stopBluetoothSco() }
        am.mode = savedMode
    }
}
