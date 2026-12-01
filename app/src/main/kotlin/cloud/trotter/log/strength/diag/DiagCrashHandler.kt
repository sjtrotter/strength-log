package cloud.trotter.log.strength.diag

internal class DiagCrashHandler(
    private val log: FileDiagLog,
    private val previous: Thread.UncaughtExceptionHandler?,
) : Thread.UncaughtExceptionHandler {
    override fun uncaughtException(thread: Thread, error: Throwable) {
        try {
            runCatching { log.crash(thread, error) }
        } finally {
            previous?.uncaughtException(thread, error)
        }
    }
}
