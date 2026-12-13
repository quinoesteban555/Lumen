package dev.odinportal.lumen.home.launch

import android.content.Context
import dev.odinportal.lumen.privileged.PrivilegedGateway
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * While a game Lumen started or Lumen itself is in front, Lumen does the device's "Prevent pressing Home accidentally" itself: the device's
 * own version hides the first Home press from every app, so Home held never reached Lumen in one press (only press, then
 * hold). With root (PServer) Lumen turns the device's off as the game comes to the front and back on as it leaves; meanwhile
 * a lone Home tap is swallowed by Lumen ([GameKeys]), twice goes to Lumen, held opens Quick settings.
 *
 * Only a protection the player has on is taken over, and it is written down before it is turned off, so a crash in
 * between is put right at the next start ([restore]). Without root nothing changes. Main-thread callers; writes in order.
 */
class HomeButtonGuard(
    private val scope: CoroutineScope,
    private val gateway: PrivilegedGateway,
    private val store: Store,
) {
    /** Whether Lumen turned the device's protection off and has to put it back. */
    interface Store {
        var turnedOff: Boolean
    }

    /** Lumen does the protection now: a lone Home tap is Lumen's to swallow. */
    @Volatile
    var active: Boolean = false
        private set

    private val mutex = Mutex()

    /** What the last [gameInFront] asked for. */
    @Volatile
    private var wanted = false

    fun gameInFront(inFront: Boolean) {
        wanted = inFront
        scope.launch { mutex.withLock { if (inFront) takeOver() else giveBack() } }
    }

    /**
     * Root has connected: what was asked before it could be done is done now. A protection an earlier run turned off (and
     * never put back) goes back on, unless Lumen or its game is in front and keeps it off.
     */
    fun restore() {
        scope.launch { mutex.withLock { if (wanted) takeOver() else giveBack() } }
    }

    private suspend fun takeOver() {
        val protection = gateway.odinHomeProtection()
        if (store.turnedOff) {
            // taken over before and not given back (root wasn't ready): turned off again if it is back on
            active = protection == false || gateway.setHomeButtonProtection(false) == false
            return
        }
        // off already (the player's choice) or unknown (no root): nothing to take over
        if (protection != true) return
        store.turnedOff = true
        if (gateway.setHomeButtonProtection(false) == false) active = true else store.turnedOff = false
    }

    private suspend fun giveBack() {
        active = false
        if (!store.turnedOff) return
        if (gateway.setHomeButtonProtection(true) == true) store.turnedOff = false
    }

    class Prefs(context: Context) : Store {
        private val prefs = context.getSharedPreferences("lumen_home_guard", Context.MODE_PRIVATE)
        override var turnedOff: Boolean
            get() = prefs.getBoolean(KEY, false)
            set(value) {
                prefs.edit().putBoolean(KEY, value).commit()
            }

        private companion object {
            const val KEY = "odin_protection_turned_off"
        }
    }
}
