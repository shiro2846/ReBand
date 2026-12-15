package com.shiro.reband

/** Experimental timing signals only. No summary or sleep stages are inferred. */
internal class LiveSleepDetector {
    enum class Signal { UNKNOWN, AWAKE, QUIET, START, MONITORING, STOP }
    private var lastTime: Long? = null
    private var lastSteps = 0L
    private var quietSince: Long? = null
    private var movingSamples = 0
    var monitoring = false
        private set

    fun phoneActive() {
        quietSince = null
    }

    fun observe(elapsedMs: Long, hour: Int, worn: Boolean?, steps: Long?, interactive: Boolean): Signal {
        val previous = lastTime
        if (previous != null && elapsedMs - previous !in 1..MAX_GAP || worn != true ||
            steps == null || steps < 0 || previous != null && steps < lastSteps) {
            lastTime = null
            quietSince = null
            movingSamples = 0
            monitoring = false
            return Signal.UNKNOWN
        }
        val delta = if (previous == null) 0L else steps - lastSteps
        lastTime = elapsedMs
        lastSteps = steps
        if (monitoring) {
            movingSamples = if (delta >= 10) movingSamples + 1 else 0
            if (movingSamples >= 2) {
                monitoring = false
                movingSamples = 0
                return Signal.STOP
            }
            return Signal.MONITORING
        }
        if (hour in 7..20 || interactive || delta > 0) {
            quietSince = null
            return Signal.AWAKE
        }
        val since = quietSince ?: elapsedMs.also { quietSince = it }
        if (elapsedMs - since < QUIET_TIME) return Signal.QUIET
        quietSince = null
        monitoring = true
        return Signal.START
    }

    companion object {
        const val SAMPLE_MS = 2 * 60_000L
        private const val MAX_GAP = 5 * 60_000L
        private const val QUIET_TIME = 20 * 60_000L
    }
}
