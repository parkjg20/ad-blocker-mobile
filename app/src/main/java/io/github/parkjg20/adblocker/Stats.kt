package io.github.parkjg20.adblocker

import java.util.concurrent.atomic.AtomicLong

/** Counters the service writes and the screen reads; both live in one process. */
object Stats {
    private const val RECENT_LIMIT = 50

    val total = AtomicLong()
    val blocked = AtomicLong()
    @Volatile var listSize = 0
    private val recent = ArrayDeque<String>()

    fun addBlocked(name: String) {
        blocked.incrementAndGet()
        synchronized(recent) {
            recent.remove(name)
            recent.addFirst(name)
            if (recent.size > RECENT_LIMIT) recent.removeLast()
        }
    }

    fun recentBlocked(): List<String> = synchronized(recent) { recent.toList() }
}
