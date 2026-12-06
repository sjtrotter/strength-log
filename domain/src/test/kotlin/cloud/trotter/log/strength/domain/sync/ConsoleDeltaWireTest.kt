package cloud.trotter.log.strength.domain.sync

import cloud.trotter.log.strength.domain.model.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.test.*

class ConsoleDeltaWireTest {
    private val spec = WatchCardioSetSpec("WORK", "TIME", 1500)
    private val set = WatchCardioSetResult(spec, "FINISHED", 1620, 2700, "ESTIMATED", 2500, 1500, "ESTIMATED")
    private val delta = ConsoleDelta(stamp = 1_621_000, planId = 42, dayId = "A",
        block = WatchCardioBlock("TREADMILL_RUN", listOf(spec)), startedAt = 1000, completedAt = 1_621_000,
        seconds = 1620, hard = false, label = "Treadmill run", stepsCompleted = 1, sets = listOf(set),
        effort = "GOOD", console = WatchConsoleReadout(numbers = listOf(WatchNumber("SPEED", 6000.0))), finishesDay = true)

    @Test fun `delta and durable queue round trip all frozen values`() {
        assertEquals(delta, SyncCodec.decodeConsole(SyncCodec.encodeConsole(delta)))
        assertEquals(listOf(delta), SyncCodec.decodeConsoleQueue(SyncCodec.encodeConsoleQueue(listOf(delta))))
        assertEquals(emptyList(), SyncCodec.decodeConsoleQueue(""))
        assertEquals(2500, set.toDomain().metresAtEnd)
        assertEquals(1500, set.toDomain().secondsAtEnd)
        assertEquals(ReadingSource.ESTIMATED, set.toDomain().readingSource)
        assertEquals("/strengthlog/console", WearSyncPaths.CONSOLE)
    }

    @Test fun `new set fields decode through the previous result shape and old results default them`() {
        val json = Json { ignoreUnknownKeys = true }
        val old = json.decodeFromString(OldResult.serializer(), json.encodeToString(WatchCardioSetResult.serializer(), set))
        assertEquals(spec, old.spec)
        assertEquals(2700, old.metres)
        val decoded = json.decodeFromString(WatchCardioSetResult.serializer(), json.encodeToString(OldResult.serializer(), old))
        assertNull(decoded.metresAtEnd)
        assertNull(decoded.secondsAtEnd)
        assertNull(decoded.readingSource)
    }

    @Test fun `snapshots with hints and outcomes decode both ways across the previous shape`() {
        val snapshot = WatchSnapshot(revision = 9, suggestedDayId = "A", day = WatchDay("A", "Run", 0, emptyList()), unit = "lb",
            consoleHints = WatchConsoleHints("mi", listOf(WatchPast(8.0, 1500, 2500)), listOf("LEVEL", "SPEED"), 8.0, true),
            consoleOutcomes = listOf(WatchConsoleOutcome(100, "ACCEPTED")))
        assertEquals(snapshot, SyncCodec.decodeSnapshot(SyncCodec.encodeSnapshot(snapshot)))
        val json = Json { ignoreUnknownKeys = true }
        val old = json.decodeFromString(OldSnapshot.serializer(), SyncCodec.encodeSnapshot(snapshot).decodeToString())
        assertEquals(snapshot.day, old.day)
        assertEquals(9L, old.revision)
        val decoded = SyncCodec.decodeSnapshot(json.encodeToString(OldSnapshot.serializer(), old).encodeToByteArray())
        assertNull(decoded.consoleHints)
        assertEquals(emptyList(), decoded.consoleOutcomes)
        assertEquals(1, decoded.schemaVersion)
    }

    @Test fun `readout mapping drops custom and planned and preserves known values`() {
        val console = ConsoleReadout(planned = true, steps = 1200, stepsEstimated = true,
            numbers = mapOf(MachineNumber.LEVEL to 8.0), custom = listOf(CustomNumber("Calories", 100.0)))
        assertEquals(console.copy(planned = false, custom = emptyList()), console.toWatch().toDomain())
    }

    @Serializable private data class OldResult(
        val spec: WatchCardioSetSpec, val status: String, val elapsedSeconds: Int,
        val metres: Int? = null, val distanceSource: String? = null,
    )
    @Serializable private data class OldSnapshot(
        val schemaVersion: Int = 1, val revision: Long, val suggestedDayId: String, val day: WatchDay, val unit: String,
        val cycle: List<WatchCycleDay> = emptyList(), val epoch: Long = 0,
        val cardio: CardioSuggestion? = null, val cardioAckStamp: Long = 0, val planId: Long? = null,
        val planName: String? = null, val cardioBlock: WatchCardioBlock? = null,
        val cardioAckedStamps: List<Long> = emptyList(), val runId: String? = null, val runStartedAt: Long? = null,
        val retiredRoundsDone: Int? = null, val processedEditStamps: List<Long>? = null,
    )
}
