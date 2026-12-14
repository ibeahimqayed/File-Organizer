package fileorganizer.app.utils

/** One instance for all tools in the app. Times are monotonic, in milliseconds. */
internal class InterstitialPolicy {
    private var successes = 0
    private var lastFinishedAtMs: Long? = null
    var isShowing = false
        private set

    /** Called once per acknowledged success, never from an ad load callback. */
    fun tryShowAfterSuccess(nowMs: Long, adReady: Boolean): Boolean {
        if (isShowing) return false

        successes = minOf(successes + 1, REQUIRED_SUCCESSES)
        if (!adReady || successes < REQUIRED_SUCCESSES) return false

        val lastFinished = lastFinishedAtMs
        if (lastFinished != null && nowMs - lastFinished < COOLDOWN_MS) return false

        // Reserve this opportunity before calling the SDK, even if showing fails.
        successes = 0
        isShowing = true
        return true
    }

    fun onFinished(nowMs: Long) {
        if (!isShowing) return
        isShowing = false
        lastFinishedAtMs = nowMs
    }

    companion object {
        private const val REQUIRED_SUCCESSES = 2
        private const val COOLDOWN_MS = 120_000L
        private const val MAX_AD_AGE_MS = 3_600_000L

        fun isFresh(loadedAtMs: Long, nowMs: Long): Boolean =
            nowMs - loadedAtMs in 0L until MAX_AD_AGE_MS
    }
}
