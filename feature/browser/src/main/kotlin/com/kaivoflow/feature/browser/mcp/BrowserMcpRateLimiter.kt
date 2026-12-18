package com.kaivoflow.feature.browser.mcp

import java.util.concurrent.ConcurrentHashMap

/**
 * Sliding-window failure limiter matching the AI MCP Bridge pattern.
 * After [maxFailures] failed attempts within [windowMs], the caller key is locked out for [lockoutMs].
 * Successful attempts do not count; valid credentials always bypass lockout.
 */
class FailureRateLimiter(
    private val maxFailures: Int = 10,
    private val windowMs: Long = 10 * 60 * 1000L,
    private val lockoutMs: Long = 15 * 60 * 1000L,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val failures = ConcurrentHashMap<String, MutableList<Long>>()
    private val lockedUntil = ConcurrentHashMap<String, Long>()

    @Synchronized
    fun retryAfterMs(key: String): Long {
        val until = lockedUntil[key] ?: return 0L
        val remaining = until - clock()
        if (remaining <= 0L) {
            lockedUntil.remove(key)
            return 0L
        }
        return remaining
    }

    @Synchronized
    fun recordFailure(key: String) {
        val now = clock()
        val recent = failures[key]?.filter { now - it < windowMs }?.toMutableList() ?: mutableListOf()
        recent.add(now)
        if (recent.size >= maxFailures) {
            lockedUntil[key] = now + lockoutMs
            failures.remove(key)
        } else {
            failures[key] = recent
        }
        if (failures.size > MAX_TRACKED_KEYS) gc(now)
    }

    @Synchronized
    fun recordSuccess(key: String) {
        failures.remove(key)
    }

    @Synchronized
    fun clear() {
        failures.clear()
        lockedUntil.clear()
    }

    private fun gc(now: Long) {
        failures.entries.removeIf { (_, list) -> list.all { now - it >= windowMs } }
        lockedUntil.entries.removeIf { (_, until) -> until <= now }
    }

    companion object {
        private const val MAX_TRACKED_KEYS = 2048

        private val LOOPBACK_ADDRS = setOf("127.0.0.1", "::1", "::ffff:127.0.0.1", "localhost")

        /**
         * Best-effort client identity for rate limiting behind FRP / reverse proxies.
         * Reads X-Forwarded-For from right-to-left (proxy-appended hops) so callers cannot spoof left-most entries.
         */
        fun clientKey(headers: Map<String, String>, remoteAddress: String = "127.0.0.1"): String {
            val remote = remoteAddress.trim()
            if (remote.isNotEmpty() && remote !in LOOPBACK_ADDRS) return remote

            headers["cf-connecting-ip"]?.split(',')?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
            headers["x-real-ip"]?.split(',')?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() && it !in LOOPBACK_ADDRS }?.let { return it }
            headers["x-forwarded-for"]?.let { rawXff ->
                val hops = rawXff.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                for (i in hops.indices.reversed()) {
                    if (hops[i] !in LOOPBACK_ADDRS) return hops[i]
                }
            }
            return remote.ifEmpty { "unknown" }
        }
    }
}
