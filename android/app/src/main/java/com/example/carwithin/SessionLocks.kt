package com.example.carwithin

/** A single acquire/release pair (for example a wake lock or a Wi-Fi lock). */
internal interface LockHandle {
    fun acquire()
    fun release()
}

/**
 * Balanced holder for the locks a projection session needs.
 *
 * The reference app keeps the device awake and Wi-Fi at full performance while it is connected,
 * otherwise the phone can sleep and the Wi-Fi Direct link is torn down a few seconds after the
 * user stops touching the screen.
 */
internal class SessionLocks(
    private val screen: LockHandle,
    private val wifi: LockHandle,
) {
    private var held = false

    @Synchronized
    fun acquire() {
        if (held) return
        screen.acquire()
        wifi.acquire()
        held = true
    }

    @Synchronized
    fun release() {
        if (!held) return
        held = false
        wifi.release()
        screen.release()
    }

    @Synchronized
    fun isHeld(): Boolean = held
}
