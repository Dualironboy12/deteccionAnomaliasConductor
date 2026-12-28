package com.drivermonitor.mvp.alerts

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.drivermonitor.core.model.DrivingEvent
import com.drivermonitor.core.model.EventType

/**
 * Non-blocking audible + haptic cabin alert manager for the pilot.
 * Uses short tones without locking UI or interrupting navigation.
 */
class CabinAlertManager(private val context: Context) {
    private val toneGenerator: ToneGenerator? = try {
        ToneGenerator(AudioManager.STREAM_NOTIFICATION, 85)
    } catch (_: Exception) {
        null
    }

    var debugSoundForAllEvents: Boolean = true

    fun onEvent(event: DrivingEvent) {
        when (event.type) {
            EventType.DROWSINESS_EYE_CLOSURE -> {
                toneGenerator?.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 450)
                vibrate(350L)
            }
            EventType.POSSIBLE_IMPACT_EXPERIMENTAL -> {
                if (debugSoundForAllEvents) {
                    toneGenerator?.startTone(ToneGenerator.TONE_PROP_BEEP2, 300)
                }
                vibrate(250L)
            }
            EventType.DROWSINESS_YAWN,
            EventType.DROWSINESS_HEAD_NOD,
            EventType.HARSH_BRAKING,
            EventType.HARSH_SWERVE,
            EventType.UNCLASSIFIED_ABRUPT_MOTION -> {
                if (debugSoundForAllEvents) {
                    toneGenerator?.startTone(ToneGenerator.TONE_PROP_BEEP, 180)
                }
                vibrate(120L)
            }
        }
    }

    fun playTestAlert() {
        toneGenerator?.startTone(ToneGenerator.TONE_PROP_ACK, 250)
        vibrate(150L)
    }

    private fun vibrate(durationMs: Long) {
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            vibrator.vibrate(VibrationEffect.createOneShot(durationMs, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Exception) {
        }
    }

    fun release() {
        try {
            toneGenerator?.release()
        } catch (_: Exception) {
        }
    }
}
