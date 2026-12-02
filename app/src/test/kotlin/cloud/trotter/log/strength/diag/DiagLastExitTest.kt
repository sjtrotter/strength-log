package cloud.trotter.log.strength.diag

import java.io.StringReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagLastExitTest {
    @Test fun exitsAreNewerThanTheStoredTimestampAndOldestFirst() {
        data class Exit(val timestamp: Long, val reason: Int)
        val records = listOf(Exit(500, 1), Exit(200, 2), Exit(400, 3), Exit(300, 4), Exit(100, 5))
        val fresh = newExitRecords(records, 200) { it.timestamp }
        assertEquals(listOf(300L, 400L, 500L), fresh.map { it.timestamp })
        assertTrue(newExitRecords(records, fresh.last().timestamp) { it.timestamp }.isEmpty())
        assertTrue(newExitRecords(emptyList<Exit>(), 0) { it.timestamp }.isEmpty())
    }

    @Test fun traceIncludesOnlyMainThreadFrames() {
        val frames = requireNotNull(javaClass.getResourceAsStream("/diag/anr.txt")).reader().use(::mainThreadFrames)
        assertEquals(listOf("at java.lang.Object.wait(Native method)", "at example.Main.block(Main.kt:42)",
            "at example.Main.run(Main.kt:50)"), frames)
        assertFalse(frames.any { "Worker" in it })
        assertTrue(mainThreadFrames(StringReader("\"worker\"\n  at Worker.run(Worker.kt:1)\n")).isEmpty())
    }

    @Test fun nativeFramesRetainSymbolsAndAddressesWithoutLibraryPaths() {
        val trace = "\"main\"\n  native: #00 pc 00001234 /sentinel/private/lib.so (example::wait()+28) (BuildId: abcd)\n" +
            "  at example.Main.run(Main.kt:42)\n\n"
        val frames = mainThreadFrames(StringReader(trace))
        assertEquals(listOf("native:#00:pc=00001234:example::wait()+28", "at example.Main.run(Main.kt:42)"), frames)
        assertFalse(frames.any { "sentinel" in it || "/" in it })
    }

    @Test fun mainThreadTraceIsCappedAtFortyFramesAndFourKiB() {
        val frames = (1..100).joinToString("\n", prefix = "\"main\"\n") { "  at Main.run(Main.kt:$it)" }
        assertEquals(40, mainThreadFrames(StringReader(frames)).size)
        val wide = (1..100).joinToString("\n", prefix = "\"main\"\n") { "  at Main.${"x".repeat(300)}(Main.kt:$it)" }
        val kept = mainThreadFrames(StringReader(wide))
        assertTrue(kept.isNotEmpty())
        assertTrue(kept.size < 40)
        assertTrue(kept.sumOf { it.toByteArray(Charsets.UTF_8).size + 1 } <= 4096)
    }
}
