package cloud.trotter.log.strength.wear.ui.console

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffoldDefaults
import cloud.trotter.log.strength.domain.model.MachineNumber
import cloud.trotter.log.strength.wear.theme.Background
import cloud.trotter.log.strength.wear.theme.WearConsoleTheme
import cloud.trotter.log.strength.wear.theme.dayAccent
import cloud.trotter.log.strength.wear.ui.rememberDialCopy
import java.io.File
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** Identical behavior and geometry assertions on the JVM renderer and the CI emulator. */
@OptIn(ExperimentalTestApi::class)
abstract class ConsoleUiContract {
    @get:Rule val compose = createComposeRule()
    protected abstract val faceDp: Int
    protected abstract val fontScale: Float
    protected abstract fun screenshotDirectory(): File
    private var timeBandBottomPx = 0f

    @Before fun requestedWindowSize() {
        // Match the configured round window.
        System.setProperty("robolectric.windowManager.useRequestedSize", "true")
    }

    private fun render(scaffold: Boolean = true, content: @Composable () -> Unit) {
        compose.setContent {
            val density = LocalDensity.current.density
            val config = LocalConfiguration.current
            val sized = remember(config) { android.content.res.Configuration(config).apply { screenWidthDp = faceDp; screenHeightDp = faceDp; this.fontScale = this@ConsoleUiContract.fontScale } }
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale), LocalConfiguration provides sized) {
                WearConsoleTheme(2) {
                    assertEquals(dayAccent(2), MaterialTheme.colorScheme.primary)
                    timeBandBottomPx = with(LocalDensity.current) { ScreenScaffoldDefaults.contentPadding.calculateTopPadding().toPx() }
                    Box(Modifier.requiredSize(faceDp.dp).background(Background).testTag("console-face")) { if (scaffold) AppScaffold { content() } else content() }
                }
            }
        }
        settle()
    }
    private fun settle() {
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
    }
    private fun capture(screen: String) {
        val output = File(screenshotDirectory(), "$screen-${faceDp}dp-font$fontScale.png")
        output.parentFile.mkdirs()
        output.outputStream().use { compose.onNodeWithTag("console-face").captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun circleContains(bounds: Rect) {
        val root = compose.onNodeWithTag("console-face").fetchSemanticsNode().boundsInRoot
        val center = root.center
        val radius = minOf(root.width, root.height) / 2
        listOf(bounds.topLeft, bounds.topRight, bounds.bottomLeft, bounds.bottomRight).forEach { point ->
            val squared = (point.x - center.x) * (point.x - center.x) + (point.y - center.y) * (point.y - center.y)
            assertTrue("Text $bounds crosses the ${faceDp}dp circle at $point", squared <= radius * radius + 1f)
        }
    }
    private fun assertRowTextInsideCircle(tag: String) {
        val row = compose.onNodeWithTag(tag).fetchSemanticsNode()
        // Unmerged text descendants retain their own bounds, including the value column.
        val nodes = compose.onAllNodes(hasAnyAncestor(hasTestTag(tag)) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue("$tag must contain measured row text", nodes.isNotEmpty())
        nodes.forEach { circleContains(it.boundsInRoot) }
        assertTrue(row.boundsInRoot.height > 0)
    }
    private fun assertFirstClearsTime() {
        val top = compose.onNodeWithTag("console-face").fetchSemanticsNode().boundsInRoot.top
        val first = compose.onNodeWithTag("console-first").fetchSemanticsNode().boundsInRoot
        assertTrue("First row must clear the scaffold's TimeText band", first.top >= top + timeBandBottomPx - 1f)
        assertRowTextInsideCircle("console-first")
    }
    private fun bottomOfList(tag: String, lastIndex: Int) {
        compose.onNodeWithTag(tag).performScrollToIndex(lastIndex)
        settle()
    }

    @Test fun consoleListClearsTimeAndEdgeAndEveryRowFitsRoundFace() {
        val draft = consoleDraft()
        render { ConsoleScreen(draft, 2, rememberDialCopy(), false, {}, {}, {}) }
        assertFirstClearsTime()
        capture("console-list")
        // Bring every editable row fully into view and inspect each label and value's measured bounds.
        listOf(TIME, DISTANCE, "SPEED", "INCLINE", ADD).forEach { field ->
            compose.onNodeWithTag("console-list").performScrollToNode(hasTestTag("console-row-$field"))
            settle()
            assertRowTextInsideCircle("console-row-$field")
        }
        bottomOfList("console-list", 9)
        val last = compose.onNodeWithTag("console-effort-HARD").fetchSemanticsNode().boundsInRoot
        val save = compose.onNodeWithTag("console-save").fetchSemanticsNode().boundsInRoot
        assertTrue("Last radio must clear EdgeButton", last.bottom <= save.top + 1f)
        assertRowTextInsideCircle("console-effort-HARD")
        capture("console-list-rpe")
    }

    @Test fun saveRequiresEffortAndSavingDisablesRows() {
        var draft by mutableStateOf(consoleDraft())
        var saving by mutableStateOf(false)
        render { ConsoleScreen(draft, 2, rememberDialCopy(), saving, {}, { draft = it }, {}) }
        compose.onNodeWithTag("console-save").assertIsNotEnabled()
        bottomOfList("console-list", 9)
        compose.onNodeWithTag("console-effort-GOOD").performClick()
        compose.onNodeWithTag("console-save").assertIsEnabled()
        compose.runOnIdle { saving = true }
        compose.onNodeWithTag("console-save").assertIsNotEnabled().assertTextContains("Saving…")
        compose.onNodeWithTag("console-effort-GOOD").assertIsNotEnabled()
    }

    @Test fun editorDoneWritesPickedTimeAndFitsRoundFace() {
        var result: ConsoleDraft? = null
        render { ConsoleEditor(consoleDraft(), TIME, rememberDialCopy()) { result = it } }
        assertFirstClearsTime()
        // Picker's accessibility scroll action is also what its rotary input selects.
        compose.onNodeWithContentDescription("Time 1").performSemanticsAction(SemanticsActions.ScrollToIndex) { it(26) }
        compose.onNodeWithContentDescription("Time 2").performSemanticsAction(SemanticsActions.ScrollToIndex) { it(15) }
        settle()
        circleContains(compose.onNodeWithTag("console-picker-group").fetchSemanticsNode().boundsInRoot)
        capture("console-editor")
        bottomOfList("console-editor", 1)
        val picker = compose.onNodeWithTag("console-picker-group").fetchSemanticsNode().boundsInRoot
        val done = compose.onNodeWithTag("console-done").fetchSemanticsNode().boundsInRoot
        assertTrue("Picker must clear Done", picker.bottom <= done.top + 1f)
        compose.onNodeWithTag("console-done").performClick()
        assertEquals(1575, result?.seconds)
    }

    @Test fun roundsStepperFitsAndDoneWritesPickedRounds() {
        var result: ConsoleDraft? = null
        render { RoundsStepper(consoleDraft(intervals = true), rememberDialCopy()) { result = it } }
        assertFirstClearsTime()
        bottomOfList("console-editor", 1)
        compose.onNodeWithTag("console-rounds-stepper").performSemanticsAction(SemanticsActions.SetProgress) { it(7f) }
        compose.onRoot().performRotaryScrollInput { rotateToScrollVertically(48f) }
        settle()
        val value = compose.onNodeWithTag("console-rounds-value").fetchSemanticsNode().boundsInRoot
        circleContains(value)
        val last = compose.onNodeWithTag("console-rounds-stepper").fetchSemanticsNode().boundsInRoot
        val done = compose.onNodeWithTag("console-done").fetchSemanticsNode().boundsInRoot
        assertTrue("Stepper must clear Done", last.bottom <= done.top + 1f)
        capture("console-stepper")
        compose.onNodeWithTag("console-done").performClick()
        assertEquals(8, result?.rounds)
    }

    @Test fun rowsFollowBlockKindAndAddNumberDisappearsWhenExhausted() {
        var draft by mutableStateOf(consoleDraft(intervals = true))
        lateinit var copy: cloud.trotter.log.strength.wear.ui.DialCopy
        render {
            copy = rememberDialCopy()
            ConsoleScreen(draft, 2, copy, false, {}, {}, {})
        }
        assertEquals(listOf(ROUNDS, TIME, DISTANCE, "SPEED", "INCLINE", ADD), consoleRows(draft, copy).map { it.key })
        assertEquals(listOf(TIME, DISTANCE, "SPEED", "INCLINE", ADD), consoleRows(consoleDraft(), copy).map { it.key })
        assertEquals(listOf(TIME, AT_GOAL, DISTANCE, "SPEED", "INCLINE", ADD), consoleRows(consoleDraft().copy(seconds = 1800), copy).map { it.key })
        compose.onNodeWithTag("console-row-rounds").assertExists()
        val rounds = compose.onNodeWithTag("console-row-rounds").fetchSemanticsNode().boundsInRoot
        val time = compose.onNodeWithTag("console-row-time").fetchSemanticsNode().boundsInRoot
        assertTrue(rounds.top < time.top)
        compose.runOnIdle { draft = consoleDraft("STAIR_CLIMBER") }
        compose.onNodeWithTag("console-row-steps").assertExists()
        assertEquals(listOf(TIME, STEPS, "LEVEL", ADD), consoleRows(draft, copy).map { it.key })
        compose.onNodeWithTag("console-row-distance").assertDoesNotExist()
        compose.runOnIdle { draft = consoleDraft().let { original -> original.remaining.fold(original) { value, number -> value.add(number) } } }
        compose.onNodeWithTag("console-list").performScrollToNode(hasText("RPE"))
        compose.onNodeWithTag("console-row-add").assertDoesNotExist()
    }

    @Test fun addNumberOpensTheKnownNumberEditor() {
        var draft by mutableStateOf(consoleDraft())
        var field by mutableStateOf(ADD)
        render(scaffold = false) {
            ConsoleFlow(draft, field, 2, rememberDialCopy(), false, { field = it }, { draft = it }, {})
        }
        compose.onNodeWithTag("console-add-HEART_RATE").performClick()
        compose.onNodeWithTag("console-picker-group").assertExists()
        assertTrue(MachineNumber.HEART_RATE in draft.shown)
    }

    @Test fun distanceBlankDoneStoresNoReading() {
        var result: ConsoleDraft? = null
        render { ConsoleEditor(consoleDraft(), DISTANCE, rememberDialCopy()) { result = it } }
        compose.onNodeWithContentDescription("Distance 1").performSemanticsAction(SemanticsActions.ScrollToIndex) { it(0) }
        bottomOfList("console-editor", 1)
        compose.onNodeWithTag("console-done").performClick()
        assertTrue(requireNotNull(result).distanceEdited)
        assertNull(result?.distance)
        assertNull(result?.outcome()?.total)
    }

    @Test fun timeFloorExplainsWhySaveIsDisabled() {
        val draft = consoleDraft(intervals = true).copy(seconds = 1499, effort = cloud.trotter.log.strength.domain.progression.CardioEffort.EASY)
        render { ConsoleScreen(draft, 2, rememberDialCopy(), false, {}, {}, {}) }
        compose.onNodeWithTag("console-save").assertIsNotEnabled()
        compose.onNodeWithTag("console-list").performScrollToNode(hasTestTag("console-row-time"))
        compose.onNodeWithTag("console-error-time", useUnmergedTree = true).assertTextEquals("At least 25:00")
    }

    @Test fun overDistanceExplainsTheCorrectionAndDisablesSave() {
        val draft = savableConsoleDraft().copy(seconds = 1800, atGoal = 4500, atGoalEdited = true, distance = 4000, distanceEdited = true)
        render { ConsoleScreen(draft, 2, rememberDialCopy(), false, {}, {}, {}) }
        compose.onNodeWithTag("console-save").assertIsNotEnabled()
        compose.onNodeWithTag("console-list").performScrollToNode(hasTestTag("console-row-distance"))
        val error = compose.onNodeWithTag("console-error-distance", useUnmergedTree = true)
        error.assertTextEquals("No more than your total distance")
        val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        error.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(layouts)) }
        assertEquals(androidx.compose.ui.graphics.Color(0xFFE5677D), layouts.single().layoutInput.style.color)
    }
}
