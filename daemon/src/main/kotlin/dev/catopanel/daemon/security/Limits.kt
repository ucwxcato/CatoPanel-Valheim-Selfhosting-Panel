package dev.catopanel.daemon.security

import kotlinx.coroutines.delay

/** Time, replaceable in tests. */
class Clock(val now: () -> Long = System::currentTimeMillis, val sleep: suspend (Long) -> Unit = { delay(it) })

/** Allows [limit] calls per key in each window. Memory only: a restart clears it. */
class RateLimiter(private val limit: Int, private val windowMs: Long, private val clock: Clock) {
    private class Window(val start: Long, var count: Int)
    private val windows = LinkedHashMap<String, Window>()

    /** Null when allowed, otherwise the seconds until the next try. */
    @Synchronized
    fun hit(key: String): Long? {
        val now = clock.now()
        var window = windows[key]
        if (window == null || now - window.start >= windowMs) {
            windows.remove(key)
            // Bounded, so many addresses cannot fill the memory. The oldest windows go first.
            if (windows.size >= MAX_KEYS) windows.keys.take(MAX_KEYS / 10).forEach(windows::remove)
            window = Window(now, 0).also { windows[key] = it }
        }
        if (window.count >= limit) return (window.start + windowMs - now + 999) / 1000
        window.count++
        return null
    }

    /** Takes back one [hit], for limits that count only what went wrong. */
    @Synchronized
    fun forgive(key: String) { windows[key]?.let { if (it.count > 0) it.count-- } }

    private companion object { const val MAX_KEYS = 10_000 }
}

/** Slows down guessing at one account from many addresses. Never locks the owner out: a try is only slower. */
class FailureDelay(private val clock: Clock) {
    private class Failures(val count: Int, val last: Long)
    private val failures = LinkedHashMap<String, Failures>()

    suspend fun wait(account: String) {
        val count = synchronized(this) { failures[account]?.takeIf { clock.now() - it.last < FORGET_MS }?.count ?: 0 }
        if (count >= FREE_TRIES) clock.sleep(minOf(1000L shl minOf(count - FREE_TRIES, 4), 10_000L))
    }

    @Synchronized
    fun failed(account: String) {
        val now = clock.now()
        val count = failures.remove(account)?.takeIf { now - it.last < FORGET_MS }?.count ?: 0
        if (failures.size >= 10_000) failures.keys.take(1_000).forEach(failures::remove)
        failures[account] = Failures(count + 1, now)
    }

    @Synchronized
    fun succeeded(account: String) { failures.remove(account) }

    private companion object {
        const val FREE_TRIES = 3
        const val FORGET_MS = 15 * 60_000L
    }
}
