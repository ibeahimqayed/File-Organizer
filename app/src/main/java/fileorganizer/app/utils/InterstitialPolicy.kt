package fileorganizer.app.utils

/** Shared across tools. Elapsed time survives process death, but resets on a device reboot. */
internal class InterstitialPolicy(
    saved: History = History(),
    boot: Int = 0,
    restoredAtMs: Long = 0L
) {
    data class History(
        val successes: Int = 0,
        val boot: Int = 0,
        val lastAdMs: Long = -1L,
        val interrupted: Boolean = false
    )

    var history = History(
        successes = if (saved.interrupted) 0 else saved.successes.coerceIn(0, REQUIRED_SUCCESSES),
        boot = boot,
        lastAdMs = when {
            // A previous process may have died before receiving the dismissal callback.
            saved.interrupted -> restoredAtMs
            saved.lastAdMs == -1L -> -1L
            boot < 0 || saved.boot < 0 -> restoredAtMs
            // After a reboot the new uptime is a lower bound on time since dismissal.
            boot != saved.boot -> 0L
            saved.lastAdMs !in 0L..restoredAtMs -> restoredAtMs
            else -> saved.lastAdMs
        }
    )
        private set

    val isShowing: Boolean get() = history.interrupted

    /** Count a verified operation even if the user leaves before pressing OK. */
    fun recordSuccess() {
        if (!isShowing && history.successes < REQUIRED_SUCCESSES) {
            history = history.copy(successes = history.successes + 1)
        }
    }

    /** Only a new explicit confirmation may display an ad. Restoring state never displays one. */
    fun tryShowAfterSuccess(nowMs: Long, adReady: Boolean): Boolean {
        if (isShowing || !adReady || history.successes < REQUIRED_SUCCESSES) return false
        if (history.lastAdMs >= 0 && nowMs - history.lastAdMs < COOLDOWN_MS) return false

        history = history.copy(successes = 0, lastAdMs = nowMs, interrupted = true)
        return true
    }

    fun onFinished(nowMs: Long) {
        if (isShowing) history = history.copy(lastAdMs = nowMs, interrupted = false)
    }

    companion object {
        private const val REQUIRED_SUCCESSES = 2
        private const val COOLDOWN_MS = 120_000L
        private const val MAX_AD_AGE_MS = 3_600_000L

        fun isFresh(loadedAtMs: Long, nowMs: Long): Boolean =
            nowMs - loadedAtMs in 0L until MAX_AD_AGE_MS
    }
}
