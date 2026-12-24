package dev.listjonas.glut.engine

import android.app.Application
import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import dev.listjonas.glut.data.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** Sound and vibration while an alarm is active. */
class Alerts(private val app: Application, private val store: SettingsStore, engine: Engine, scope: CoroutineScope) {
    private var tone: ToneGenerator? = null

    init {
        scope.launch {
            combine(engine.live, engine.burning) { l, b -> b || (l != null && (l.alarmHigh || l.alarmLow)) }.distinctUntilChanged().collectLatest { active ->
                if (!active) { tone?.release(); tone = null; return@collectLatest }
                while (true) {
                    val a = store.value.alarms
                    if (a.sound) runCatching {
                        (tone ?: ToneGenerator(AudioManager.STREAM_ALARM, 80).also { tone = it }).startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 400)
                    }
                    if (a.vibrate) runCatching { vibrator()?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 180, 120, 180), -1)) }
                    delay(1600)
                }
            }
        }
    }

    private fun vibrator(): Vibrator? =
        if (Build.VERSION.SDK_INT >= 31) (app.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
        else @Suppress("DEPRECATION") (app.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator)
}
