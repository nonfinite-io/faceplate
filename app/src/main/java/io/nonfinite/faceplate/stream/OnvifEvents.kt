package io.nonfinite.faceplate.stream

import java.security.SecureRandom
import java.util.ArrayDeque
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * What the tablet's detectors saw, held for recorders that ask for it the ONVIF way ("pull point": the recorder
 * subscribes, then keeps asking "anything new?" and is answered as soon as there is).
 *
 * The detectors report single moments; a recorder wants a state it can record along: movement or a sound switches
 * the state on, and it goes off again once nothing was seen for a while.
 */
class OnvifEvents(
    private val now: () -> Long = System::currentTimeMillis,
    private val motionHoldMs: Long = MOTION_HOLD_MS,
    private val soundHoldMs: Long = SOUND_HOLD_MS,
    private val random: SecureRandom = SecureRandom(),
) {
    enum class Kind { MOTION, SOUND }

    /** One change of state. [initial] marks what a new subscription is told first: how things stand right now. */
    class Event(val kind: Kind, val active: Boolean, val timeMs: Long, val initial: Boolean)

    private class Subscription(var expiresMs: Long) {
        val queue = ArrayDeque<Event>()
    }

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private val subscriptions = HashMap<String, Subscription>()
    private var motionUntilMs = 0L
    private var soundUntilMs = 0L
    private var motion = false
    private var sound = false
    private var ticker: ScheduledExecutorService? = null

    /** Starts the clock that ends a state when nothing more was seen, and forgets recorders that stopped asking. */
    fun start(): Unit = lock.withLock {
        if (ticker != null) return
        ticker = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "onvif-events").apply { isDaemon = true } }.also {
            it.scheduleWithFixedDelay({ runCatching { tick() } }, TICK_MS, TICK_MS, TimeUnit.MILLISECONDS)
        }
    }

    fun stop(): Unit = lock.withLock {
        ticker?.shutdownNow()
        ticker = null
        subscriptions.clear()
        motion = false
        sound = false
        changed.signalAll()
    }

    /** The camera saw movement just now. */
    fun motion(): Unit = lock.withLock {
        motionUntilMs = now() + motionHoldMs
        if (!motion) {
            motion = true
            publish(Kind.MOTION, true)
        }
    }

    /** The microphone heard a sound that stands out just now. */
    fun sound(): Unit = lock.withLock {
        soundUntilMs = now() + soundHoldMs
        if (!sound) {
            sound = true
            publish(Kind.SOUND, true)
        }
    }

    /** Ends states that ran out and drops subscriptions nobody renewed. Called by the clock; public for tests. */
    fun tick(): Unit = lock.withLock {
        val t = now()
        if (motion && t >= motionUntilMs) {
            motion = false
            publish(Kind.MOTION, false)
        }
        if (sound && t >= soundUntilMs) {
            sound = false
            publish(Kind.SOUND, false)
        }
        subscriptions.entries.removeAll { it.value.expiresMs < t }
    }

    private fun publish(kind: Kind, active: Boolean) {
        val event = Event(kind, active, now(), false)
        for (s in subscriptions.values) {
            if (s.queue.size >= MAX_QUEUE) s.queue.poll()
            s.queue.add(event)
        }
        changed.signalAll()
    }

    val subscriptionCount: Int get() = lock.withLock { subscriptions.size }

    /** A new subscription's id, or null when there are too many already. It starts with how things stand. */
    fun subscribe(lifetimeMs: Long): String? = lock.withLock {
        tick()
        if (subscriptions.size >= MAX_SUBSCRIPTIONS) return null
        val id = StreamAuth.hex(ByteArray(8).also { random.nextBytes(it) })
        val s = Subscription(now() + lifetime(lifetimeMs))
        initial(s)
        subscriptions[id] = s
        id
    }

    private fun initial(s: Subscription) {
        val t = now()
        s.queue.clear()
        s.queue.add(Event(Kind.MOTION, motion, t, true))
        s.queue.add(Event(Kind.SOUND, sound, t, true))
    }

    /** When the subscription ends, or null when there is none with this id (any more). */
    fun expires(id: String): Long? = lock.withLock { subscriptions[id]?.expiresMs }

    /**
     * Up to [limit] changes for the subscription, waiting up to [timeoutMs] for the first one. Null when the
     * subscription doesn't exist (any more). Asking keeps the subscription alive.
     */
    fun pull(id: String, timeoutMs: Long, limit: Int): List<Event>? = lock.withLock {
        val s = subscriptions[id] ?: return null
        val wait = timeoutMs.coerceIn(0, MAX_WAIT_MS)
        s.expiresMs = maxOf(s.expiresMs, now() + wait + PULL_GRACE_MS)
        var leftNs = TimeUnit.MILLISECONDS.toNanos(wait)
        while (s.queue.isEmpty() && leftNs > 0 && subscriptions[id] === s) leftNs = changed.awaitNanos(leftNs)
        if (subscriptions[id] !== s) return null
        val out = ArrayList<Event>()
        while (out.size < limit.coerceIn(1, MAX_QUEUE) && s.queue.isNotEmpty()) out.add(s.queue.poll()!!)
        out
    }

    fun renew(id: String, lifetimeMs: Long): Long? = lock.withLock {
        val s = subscriptions[id] ?: return null
        s.expiresMs = now() + lifetime(lifetimeMs)
        s.expiresMs
    }

    fun unsubscribe(id: String): Boolean = lock.withLock {
        val removed = subscriptions.remove(id) != null
        changed.signalAll()
        removed
    }

    /** The recorder asks to be told how things stand once more. */
    fun synchronize(id: String): Boolean = lock.withLock {
        val s = subscriptions[id] ?: return false
        initial(s)
        changed.signalAll()
        true
    }

    private fun lifetime(ms: Long) = ms.coerceIn(MIN_LIFETIME_MS, MAX_LIFETIME_MS)

    companion object {
        /** Movement is reported for every changed frame; this long without one and the movement is over. */
        const val MOTION_HOLD_MS = 10_000L
        const val SOUND_HOLD_MS = 5_000L
        const val MAX_SUBSCRIPTIONS = 8
        const val DEFAULT_LIFETIME_MS = 60_000L
        private const val MIN_LIFETIME_MS = 10_000L
        private const val MAX_LIFETIME_MS = 3_600_000L
        /** Longest one "anything new?" is kept waiting; recorders just ask again. */
        const val MAX_WAIT_MS = 60_000L
        private const val PULL_GRACE_MS = 30_000L
        private const val MAX_QUEUE = 64
        private const val TICK_MS = 500L

        /** An XML duration such as PT60S or PT1M30S in milliseconds, or null when it isn't one. */
        fun duration(text: String?): Long? {
            val m = Regex("P(?:(\\d+)D)?(?:T(?:(\\d+)H)?(?:(\\d+)M)?(?:(\\d+)(?:\\.\\d+)?S)?)?").matchEntire(text?.trim().orEmpty()) ?: return null
            if (m.groupValues.drop(1).all { it.isEmpty() }) return null
            fun part(i: Int) = m.groupValues[i].take(9).toLongOrNull() ?: 0L
            return ((part(1) * 24 + part(2)) * 60 + part(3)) * 60_000L + part(4) * 1000L
        }
    }
}
