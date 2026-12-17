package com.otidotid.alke.helio

import android.os.SystemClock
import com.otidotid.alke.ble.LiveState
import com.otidotid.alke.ble.WhoopBleClient
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import org.openstrap.protocol.ChannelSession
import org.openstrap.protocol.services.Endpoints
import org.openstrap.protocol.services.MotorVibrate

/** A connection alone (and LiveState.worn's true default) isn't evidence of wear. */
internal object StrapHaptics {
    enum class Target { WHOOP, HELIO }
    private class Motor(val session: ChannelSession, val scope: CoroutineScope) {
        val busy = AtomicBoolean()
    }
    @Volatile private var motor: Motor? = null
    @Volatile private var offBody = false
    val ready = MutableStateFlow(false)

    @Synchronized fun attach(session: ChannelSession, scope: CoroutineScope) {
        if (!session.services.has(Endpoints.MOTOR_VIBRATE)) return
        motor = Motor(session, scope)
        ready.value = true
    }

    @Synchronized fun detach(session: ChannelSession?) {
        if (motor?.session !== session) return
        motor = null
        ready.value = false
    }

    fun contact(absent: Boolean) { offBody = absent }

    fun select(whoop: LiveState, helio: LiveState, motorReady: Boolean, workout: Boolean, now: Long): Target? {
        val w = whoop.bonded && !whoop.autoWearPowerSaving &&
            HelioWearablePolicy.freshBpm(whoop, now) != null
        val h = motorReady && HelioWearablePolicy.freshBpm(helio, now) != null
        return when {
            h && (workout || !w) -> Target.HELIO
            w -> Target.WHOOP
            else -> null
        }
    }

    fun target(whoop: LiveState, workout: Boolean = false): Target? =
        select(whoop, HelioLab.liveState.value, ready.value && !offBody, workout, SystemClock.elapsedRealtime())

    // One finite playback per cue. Never use continuous Find Device or save a scene.
    fun pattern(loops: Int): List<Int> =
        List(loops.coerceIn(0, 5) * 2) { if (it % 2 == 0) 160 else 100 }

    fun buzz(ble: WhoopBleClient, loops: Int, workout: Boolean = false, manual: Boolean = false) {
        if (loops <= 0) return
        when (target(ble.state.value, workout)) {
            Target.WHOOP -> if (manual) ble.buzzStrapOnce() else ble.buzz(loops)
            Target.HELIO -> {
                val link = motor ?: return
                if (!link.scope.isActive || !link.busy.compareAndSet(false, true)) return
                val issued = SystemClock.elapsedRealtime()
                link.scope.launch {
                    try {
                        if (link !== motor || SystemClock.elapsedRealtime() - issued > 500 ||
                            target(ble.state.value, workout) != Target.HELIO) return@launch
                        val reply = link.session.request(Endpoints.MOTOR_VIBRATE,
                            MotorVibrate.play(pattern(loops)), 1500L) {
                            it.firstOrNull()?.toInt() == MotorVibrate.SET + 1
                        }
                        if (!MotorVibrate.isOk(reply)) ble.externalLog("Helio motor rejected cue")
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        ble.externalLog("Helio motor cue failed: " + e.javaClass.simpleName)
                    } finally {
                        link.busy.set(false)
                    }
                }
            }
            null -> Unit
        }
    }
}
