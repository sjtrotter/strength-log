package cloud.trotter.log.strength.playtest

import androidx.compose.ui.test.IdlingResource
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.test.espresso.IdlingPolicies
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** One monotonic, real-time budget for an action and settling, or for a capture. */
internal class StepDeadline(
    private val timeoutMs: Long,
    index: Int? = null,
    private val operation: String = index?.let { "Step $it" } ?: "Launch",
    private val nanoTime: () -> Long = System::nanoTime,
) : IdlingResource {
    private val started = nanoTime()
    private var waitBudgetMs = Long.MAX_VALUE
    private var completedCallTimeout: PlaytestError? = null
    private val remainingNanos: Long get() = timeoutMs * 1_000_000 - (nanoTime() - started)
    val expired: Boolean get() = remainingNanos <= 0

    // Compose also polls this during nested waits inside gestures and lazy scrolling.
    override val isIdleNow: Boolean get() {
        checkTime()
        return true
    }

    fun checkTime() {
        if (expired) throw timeout()
    }

    fun timeout(cause: Throwable? = null): PlaytestError = PlaytestError(
        "timeout", "$operation exceeded its ${timeoutMs}ms real-time deadline",
        cause = cause,
    )

    fun <T> withWatchdog(onTimeout: (PlaytestError) -> Unit, block: () -> T): T {
        // Nested watchdogs share the callback: hold its lock through reporting and halt.
        val lock = onTimeout
        var finished = false
        val watchdog = Executors.newSingleThreadScheduledExecutor { task ->
            Thread(task, "playtest-watchdog").apply { isDaemon = true }
        }
        watchdog.schedule({
            synchronized(lock) {
                if (!finished) {
                    try {
                        onTimeout(timeout())
                    } finally {
                        Runtime.getRuntime().halt(1)
                    }
                }
            }
        }, TimeUnit.NANOSECONDS.toMillis(remainingNanos.coerceAtLeast(0)) + HANG_GRACE_MS, TimeUnit.MILLISECONDS)
        try {
            return block()
        } finally {
            synchronized(lock) { finished = true }
            watchdog.shutdownNow()
        }
    }

    fun <T> run(compose: ComposeTestRule, block: () -> T): T {
        val master = IdlingPolicies.getMasterIdlingPolicy()
        val resource = IdlingPolicies.getDynamicIdlingResourceErrorPolicy()
        val runner = Thread.currentThread()
        val lock = Any()
        var finished = false
        var interrupted = false
        val watchdog = Executors.newSingleThreadScheduledExecutor { task ->
            Thread(task, "playtest-deadline").apply { isDaemon = true }
        }
        // Compose's root latch and ActivityScenario's lifecycle waits do not use Espresso's policy.
        val alarm = watchdog.schedule({
            synchronized(lock) {
                if (!finished) {
                    interrupted = true
                    runner.interrupt()
                }
            }
        }, remainingNanos.coerceAtLeast(0), TimeUnit.NANOSECONDS)
        var registered = false
        try {
            compose.registerIdlingResource(this)
            registered = true
            return call(block)
        } finally {
            synchronized(lock) {
                finished = true
                alarm.cancel(false)
                if (interrupted) Thread.interrupted()
            }
            watchdog.shutdownNow()
            try {
                if (registered) compose.unregisterIdlingResource(this)
            } finally {
                IdlingPolicies.setMasterPolicyTimeout(master.idleTimeout, master.idleTimeoutUnit)
                IdlingPolicies.setIdlingResourceTimeout(resource.idleTimeout, resource.idleTimeoutUnit)
            }
        }
    }

    fun <T> call(block: () -> T): T {
        checkTime()
        // Robolectric's Compose idling strategy reads Espresso's master policy.
        // Refresh both policies before each call, rather than giving each fetch a new budget.
        val millis = remainingNanos / 1_000_000
        waitBudgetMs = millis
        if (millis < 1) throw timeout()
        IdlingPolicies.setMasterPolicyTimeout(millis, TimeUnit.MILLISECONDS)
        IdlingPolicies.setIdlingResourceTimeout(millis, TimeUnit.MILLISECONDS)
        val result = try {
            block()
        } catch (error: Throwable) {
            // Classified failures retain their kind, details, and original cause through nested calls.
            if (error is PlaytestError) throw error
            if (error.isWaitTimeout() || expired) throw timeout(error)
            throw error
        }
        // Only a successful return earns this marker: other cause-less timeouts can come
        // from checkTime(), an exhausted pre-call budget, or an interrupted storage wait.
        if (expired) throw timeout().also { completedCallTimeout = it }
        return result
    }

    fun <T> selecting(failure: () -> PlaytestError?, block: () -> T): T = try {
        block()
    } catch (error: PlaytestError) {
        // Allow for Espresso's whole milliseconds and Compose's currentTimeMillis expiry check.
        // A completed operation exhausted the search budget regardless of how much it was given.
        // Keep the stall cutoff for failed waits and pre-call deadline checks.
        if (error.kind == "timeout" && remainingNanos < 5_000_000 &&
            (error === completedCallTimeout || waitBudgetMs < SELECTION_STALL_MS)) {
            failure()?.let {
                it.addSuppressed(error)
                throw it
            }
        }
        throw error
    }

    fun <T> io(block: suspend () -> T): T = call {
        waitForStorage((remainingNanos / 1_000_000).coerceAtLeast(1), timeout = { timeout() }, block = block)
    }

    fun pause(compose: ComposeTestRule): Boolean {
        if (expired) return false
        call { compose.mainClock.advanceTimeByFrame() }
        call { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle() }
        val nanos = remainingNanos.coerceAtMost(TimeUnit.MILLISECONDS.toNanos(10))
        try {
            if (nanos > 0) TimeUnit.NANOSECONDS.sleep(nanos)
        } catch (error: InterruptedException) {
            if (!expired) throw error
            return false
        }
        return !expired
    }
}

internal fun Throwable.isWaitTimeout(): Boolean = generateSequence(this) { it.cause }.any {
    it is java.util.concurrent.TimeoutException || it is kotlinx.coroutines.TimeoutCancellationException ||
        it is androidx.test.espresso.AppNotIdleException || it is androidx.test.espresso.IdlingResourceTimeoutException ||
        it is androidx.compose.ui.test.ComposeTimeoutException ||
        it is androidx.compose.ui.test.junit4.android.ComposeNotIdleException
}

/** The watchdog only catches a step that cannot return. A slow but progressing slice of an
 *  advance can overrun the deadline by seconds, so the grace is generous. */
private const val HANG_GRACE_MS = 30_000L

// A wait given at least a second without idling is a stall, even during selection.
private const val SELECTION_STALL_MS = 1_000L
