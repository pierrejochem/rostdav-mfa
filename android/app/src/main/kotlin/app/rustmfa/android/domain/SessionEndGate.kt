package app.rustmfa.android.domain

/**
 * Decides when the app restarts after the server removed this phone. While the Approve screen is
 * open the restart waits, so the user reads "This phone was removed on the server." and taps Done
 * instead of seeing the screen vanish. Used from the main thread only.
 */
class SessionEndGate {
    enum class Action { RestartNow, Hold }

    private var openCount = 0
    private var ended = false

    /** True from [onSessionEnded] returning Hold until [approveClosed] signalled the restart. */
    val hasEnded: Boolean get() = ended

    fun approveOpened() { openCount++ }

    /**
     * Returns `true` when the last open Approve screen closed after the session ended and the app
     * must restart now. A close caused by a configuration change keeps the end for the screen that
     * the recreated activity opens next.
     */
    fun approveClosed(configChange: Boolean = false): Boolean {
        if (openCount > 0) openCount--
        if (openCount > 0 || !ended || configChange) return false
        ended = false
        return true
    }

    fun onSessionEnded(): Action {
        if (openCount == 0) {
            ended = false
            return Action.RestartNow
        }
        ended = true
        return Action.Hold
    }
}
