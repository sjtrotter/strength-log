package cloud.trotter.log.strength.wear.ui.console

import android.graphics.Bitmap
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.TimeText
import androidx.wear.compose.material3.TimeTextDefaults
import androidx.wear.compose.foundation.CurvedModifier
import androidx.wear.compose.foundation.basicCurvedText
import androidx.wear.compose.foundation.clearAndSetSemantics
import cloud.trotter.log.strength.domain.model.MachineNumber
import cloud.trotter.log.strength.wear.theme.Background
import cloud.trotter.log.strength.wear.theme.WearConsoleTheme
import cloud.trotter.log.strength.wear.theme.dayAccent
import cloud.trotter.log.strength.wear.ui.rememberDialCopy
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestName

/** Identical behavior and geometry assertions on the JVM renderer and the CI emulator. */
@OptIn(ExperimentalTestApi::class)
abstract class ConsoleUiContract {
    @get:Rule val compose = createComposeRule()
    @get:Rule val testName = TestName()
    protected abstract val faceDp: Int
    protected abstract val fontScale: Float
    // Pixel capture runs on the emulator; Robolectric runs the same geometry contract.
    protected open fun screenshotDirectory(): File? = null

    private var previousWindowSize: String? = null

    @After fun captureFinalFrame() {
        // JUnit runs this even after an assertion fails, before the Compose rule disposes the UI.
        try {
            capture("console-${testName.methodName}")
        } finally {
            val previous = previousWindowSize
            if (previous == null) System.clearProperty("robolectric.windowManager.useRequestedSize")
            else System.setProperty("robolectric.windowManager.useRequestedSize", previous)
        }
    }

    @Before fun requestedWindowSize() {
        previousWindowSize = System.getProperty("robolectric.windowManager.useRequestedSize")
        // Match the configured round window.
        System.setProperty("robolectric.windowManager.useRequestedSize", "true")
    }

    private fun render(scaffold: Boolean = true, restoration: StateRestorationTester? = null, content: @Composable () -> Unit) {
        val wrapped: @Composable () -> Unit = {
            val density = LocalDensity.current.density
            val config = LocalConfiguration.current
            val sized = remember(config) { android.content.res.Configuration(config).apply { screenWidthDp = faceDp; screenHeightDp = faceDp; this.fontScale = this@ConsoleUiContract.fontScale } }
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale), LocalConfiguration provides sized) {
                WearConsoleTheme(2) {
                    assertEquals(dayAccent(2), MaterialTheme.colorScheme.primary)
                    Box(Modifier.requiredSize(faceDp.dp).background(Background).testTag("console-face")) {
                        if (scaffold) AppScaffold(timeText = {
                            TimeText { time ->
                                // The default TimeText renderer, with semantics on the actual
                                // curved text node rather than its face-sized CurvedLayout.
                                basicCurvedText(time, modifier = CurvedModifier.clearAndSetSemantics { contentDescription = "console-time" }) {
                                    TimeTextDefaults.timeTextStyle()
                                }
                            }
                        }) { content() }
                        else content()
                    }
                }
            }
        }
        if (restoration == null) compose.setContent(wrapped) else restoration.setContent(wrapped)
        settle()
    }
    private fun settle() {
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
    }
    private fun capture(screen: String) {
        val directory = screenshotDirectory() ?: return
        val output = File(directory, "$screen-${faceDp}dp-font$fontScale.png")
        output.parentFile.mkdirs()
        output.outputStream().use { compose.onNodeWithTag("console-face").captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun assertUnclippedText(node: SemanticsNodeInteraction) {
        val layouts = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(layouts)) }
        assertTrue("Text must expose a layout", layouts.isNotEmpty())
        layouts.forEach { layout ->
            assertFalse("Clipped text: ${layout.layoutInput.text}", layout.hasVisualOverflow)
            (0 until layout.lineCount).forEach { line ->
                assertFalse("Ellipsized line $line: ${layout.layoutInput.text}", layout.isLineEllipsized(line))
            }
        }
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
        val row = compose.onNodeWithTag(tag).assertIsDisplayed().fetchSemanticsNode()
        // boundsInRoot includes ancestor graphics-layer transforms. Inspect only rows
        // explicitly scrolled into the reading area, rather than a partially visible
        // edge row returned by performScrollToNode's minimal visibility scrolling.
        val nodes = compose.onAllNodes(hasAnyAncestor(hasTestTag(tag)) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
            .fetchSemanticsNodes().filter { node ->
                // Lazy rows can retain unplaced semantics. An empty value (Add number)
                // draws no text, but every placed, nonblank label/value must have bounds.
                node.layoutInfo.isPlaced && node.config[SemanticsProperties.Text].any { it.text.isNotBlank() }
            }
        assertTrue("$tag must contain placed row text", nodes.isNotEmpty())
        nodes.forEach { node ->
            assertFalse("$tag text ${node.config[SemanticsProperties.Text]} has empty bounds", node.boundsInRoot.isEmpty)
            circleContains(node.boundsInRoot)
            assertUnclippedText(compose.onNode(SemanticsMatcher("text node ${node.id}") { it.id == node.id }, useUnmergedTree = true))
        }
        assertTrue(row.boundsInRoot.height > 0)
    }
    private fun assertFirstClearsTime() {
        val time = compose.onNodeWithContentDescription("console-time", useUnmergedTree = true)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val first = compose.onNodeWithTag("console-first").fetchSemanticsNode().boundsInRoot
        assertTrue("First row $first must clear actual TimeText $time", first.top >= time.bottom - 1f)
        assertRowTextInsideCircle("console-first")
    }
    private fun assertEdgeLabel(tag: String, expected: String) {
        val button = compose.onNodeWithTag(tag).assertIsDisplayed()
        // Enforce Wear's touch-target minimum as well as the label's measured layout.
        button.assertHeightIsAtLeast(48.dp)
        val label = compose.onNode(hasText(expected) and hasAnyAncestor(hasTestTag(tag)), useUnmergedTree = true)
            .assertIsDisplayed().assertTextEquals(expected)
        assertUnclippedText(label)
        val clipped = label.fetchSemanticsNode().boundsInRoot
        val unclipped = label.getUnclippedBoundsInRoot()
        val full = with(compose.density) {
            Rect(unclipped.left.toPx(), unclipped.top.toPx(), unclipped.right.toPx(), unclipped.bottom.toPx())
        }
        assertEquals("$tag clips label width", full.width, clipped.width, 1f)
        assertEquals("$tag clips label height", full.height, clipped.height, 1f)
        val edge = button.fetchSemanticsNode().boundsInRoot
        assertTrue("$tag label $full must fit inside button $edge",
            full.left >= edge.left - 1f && full.right <= edge.right + 1f &&
                full.top >= edge.top - 1f && full.bottom <= edge.bottom + 1f)
        circleContains(full)
    }
    private fun bottomOfList(tag: String, lastIndex: Int) {
        val list = compose.onNodeWithTag(tag).performScrollToIndex(lastIndex)
        settle()
        // ScrollToIndex centers the last item; finish scrolling so EdgeButton can fully expand.
        val distance = with(compose.density) { faceDp.dp.toPx() }
        list.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, distance) }
        settle()
        val range = list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        assertEquals("$tag must be at its end", range.maxValue(), range.value(), 0.001f)
    }
    private fun assertSaveAtRest(expected: String) {
        bottomOfList("console-list", 9)
        // The scaffold intentionally shrinks Save while scrolling; only measure it at rest.
        compose.onNodeWithTag("console-save").assertHeightIsEqualTo(56.dp)
        assertEdgeLabel("console-save", expected)
    }
    private fun assertEditorControlsFit(tag: String) {
        val controls = compose.onNodeWithTag(tag).assertIsDisplayed()
        val bounds = controls.fetchSemanticsNode().boundsInRoot
        val unclipped = controls.getUnclippedBoundsInRoot()
        with(compose.density) {
            assertEquals("$tag clips controls height", unclipped.height.toPx(), bounds.height, 1f)
        }
        val title = compose.onNodeWithTag("console-first").fetchSemanticsNode().boundsInRoot
        val done = compose.onNodeWithTag("console-done").fetchSemanticsNode().boundsInRoot
        assertTrue("$tag must clear title", bounds.top >= title.bottom - 1f)
        assertTrue("$tag must clear Done", bounds.bottom <= done.top + 1f)
        circleContains(bounds)
    }

    @Test fun consoleListClearsTimeAndEdgeAndEveryRowFitsRoundFace() {
        val draft = consoleDraft()
        render { ConsoleScreen(draft, 2, rememberDialCopy(), false, {}, {}, {}) }
        assertFirstClearsTime()
        capture("console-list")
        // Bring every editable row fully into view and inspect each label and value's measured bounds.
        listOf(TIME, DISTANCE, "SPEED", "INCLINE", ADD).forEachIndexed { index, field ->
            compose.onNodeWithTag("console-list").performScrollToIndex(index + 1)
            settle()
            assertRowTextInsideCircle("console-row-$field")
        }
        listOf("EASY", "GOOD", "HARD").forEachIndexed { index, effort ->
            compose.onNodeWithTag("console-list").performScrollToIndex(index + 7)
            settle()
            assertRowTextInsideCircle("console-effort-$effort")
        }
        assertSaveAtRest("Save")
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
        assertSaveAtRest("Save")
        compose.onNodeWithTag("console-saving", useUnmergedTree = true).assertDoesNotExist()
        compose.runOnIdle { saving = true }
        settle()
        capture("console-saving")
        compose.onNodeWithTag("console-save").assertIsNotEnabled().assertContentDescriptionEquals("Saving")
            .assertHeightIsEqualTo(56.dp)
        compose.onNodeWithTag("console-saving", useUnmergedTree = true).assertIsDisplayed()
            .assertRangeInfoEquals(ProgressBarRangeInfo.Indeterminate)
        compose.onNodeWithText("Save", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("console-effort-GOOD").assertIsNotEnabled()
    }

    @Test fun listTimeScrollsAwayWithTheRowsAndReturnsAtTheTop() {
        render { ConsoleScreen(consoleDraft(), 2, rememberDialCopy(), false, {}, {}, {}) }
        val clock = compose.onNodeWithContentDescription("console-time", useUnmergedTree = true)
        clock.assertIsDisplayed()
        // Do not use settle(): M3 intentionally shows the clock again after its idle timeout.
        compose.mainClock.autoAdvance = false
        try {
            compose.onNodeWithTag("console-list").performTouchInput { swipeUp(durationMillis = 500) }
            compose.mainClock.advanceTimeBy(300)
            compose.waitForIdle()
            val time = clock.fetchSemanticsNode().boundsInRoot
            val face = compose.onNodeWithTag("console-face").fetchSemanticsNode().boundsInRoot
            assertTrue("TimeText $time must scroll out of the reading area", time.isEmpty || time.bottom <= face.top + 1f)
            capture("console-list-scrolling")
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.onNodeWithTag("console-list").performScrollToIndex(0)
        settle()
        assertFirstClearsTime()
    }

    @Test fun everyEditorTitleClearsActualTimeBoundsAfterInputAndIdle() {
        val cases = buildList {
            add(consoleDraft(intervals = true) to ROUNDS)
            add(consoleDraft() to TIME)
            add(consoleDraft() to DISTANCE)
            add(consoleDraft().copy(seconds = 1800) to AT_GOAL)
            add(consoleDraft("STAIR_CLIMBER") to STEPS)
            add(consoleDraft() to ADD) // Log-on-phone fallback frame.
            val covered = mutableSetOf<MachineNumber>()
            listOf("TREADMILL_RUN", "STATIONARY_BIKE", "ROWER", "STAIR_CLIMBER").forEach { activity ->
                val draft = consoleDraft(activity).let { it.remaining.fold(it) { value, number -> value.add(number) } }
                draft.shown.filter { covered.add(it) }.forEach { add(draft to it.name) }
            }
            assertEquals(MachineNumber.entries.toSet(), covered)
        }
        var index by mutableIntStateOf(0)
        render {
            key(index) {
                val (draft, field) = cases[index]
                ConsoleEditor(draft, field, rememberDialCopy()) {}
            }
        }
        cases.indices.forEach { next ->
            compose.runOnIdle { index = next }
            settle()
            assertFirstClearsTime()
            // On the old lazy-list frame this moves Rounds underneath the clock.
            compose.onNodeWithTag("console-editor").performTouchInput { swipeUp(durationMillis = 500) }
            settle()
            assertFirstClearsTime()
            assertEdgeLabel("console-done", "Done")
            val (draft, field) = cases[next]
            when (field) {
                ROUNDS -> assertEditorControlsFit("console-rounds-stepper")
                ADD -> Unit
                else -> {
                    assertEditorControlsFit("console-picker-group")
                    assertPickerNumerals(consolePickerSpec(draft, field).divisors.size)
                }
            }
        }
    }

    @Test fun editorDoneWritesPickedTimeAndFitsRoundFace() {
        var result: ConsoleDraft? = null
        render { ConsoleEditor(consoleDraft(), TIME, rememberDialCopy()) { result = it } }
        assertFirstClearsTime()
        assertEdgeLabel("console-done", "Done")
        assertPickerNumerals()
        // Picker's accessibility scroll action is also what its rotary input selects.
        compose.onNodeWithContentDescription("Time 1").performSemanticsAction(SemanticsActions.ScrollToIndex) { it(26) }
        compose.onNodeWithContentDescription("Time 2").performSemanticsAction(SemanticsActions.ScrollToIndex) { it(15) }
        settle()
        compose.onNodeWithTag("console-selected-numeral-0", useUnmergedTree = true).assertTextEquals("26")
        compose.onNodeWithTag("console-selected-numeral-1", useUnmergedTree = true).assertTextEquals("15")
        assertPickerNumerals()
        assertEditorControlsFit("console-picker-group")
        capture("console-editor")
        val picker = compose.onNodeWithTag("console-picker-group").fetchSemanticsNode().boundsInRoot
        assertPickerNumerals()
        val done = compose.onNodeWithTag("console-done").fetchSemanticsNode().boundsInRoot
        assertTrue("Picker must clear Done", picker.bottom <= done.top + 1f)
        assertFirstClearsTime()
        assertEdgeLabel("console-done", "Done")
        compose.onNodeWithTag("console-done").performClick()
        assertEquals(1575, result?.seconds)
    }

    private fun assertPickerNumerals(columnCount: Int = 2) {
        val group = compose.onNodeWithTag("console-picker-group").fetchSemanticsNode().boundsInRoot
        (0 until columnCount).forEach { column ->
            val text = compose.onNodeWithTag("console-selected-numeral-$column", useUnmergedTree = true)
            text.assertIsDisplayed()
            assertUnclippedText(text)
            val numeral = text.fetchSemanticsNode().boundsInRoot
            circleContains(numeral)
            assertTrue("Numeral must fit the PickerGroup", numeral.left >= group.left - 1f && numeral.right <= group.right + 1f)
            val full = text.getUnclippedBoundsInRoot()
            with(compose.density) {
                assertTrue("Numeral must fit the PickerGroup height", full.top.toPx() >= group.top - 1f && full.bottom.toPx() <= group.bottom + 1f)
                assertEquals("Picker clips numeral height", full.height.toPx(), numeral.height, 1f)
            }
        }
    }

    @Test fun roundsStepperFitsAndDoneWritesPickedRounds() {
        var result: ConsoleDraft? = null
        render { RoundsStepper(consoleDraft(intervals = true), rememberDialCopy()) { result = it } }
        assertFirstClearsTime()
        assertEdgeLabel("console-done", "Done")
        compose.onNodeWithContentDescription("More rounds").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Fewer rounds").performClick()
        compose.onNodeWithTag("console-rounds-value").assertTextEquals("9 of 10")
        compose.onNodeWithContentDescription("More rounds").performClick()
        val maximum = compose.onNodeWithTag("console-rounds-value").assertTextEquals("10 of 10")
        assertUnclippedText(maximum)
        circleContains(maximum.fetchSemanticsNode().boundsInRoot)
        compose.onNodeWithTag("console-rounds-stepper").performSemanticsAction(SemanticsActions.SetProgress) { it(7f) }
        compose.onRoot().performRotaryScrollInput { rotateToScrollVertically(48f) }
        settle()
        val value = compose.onNodeWithTag("console-rounds-value").fetchSemanticsNode().boundsInRoot
        assertUnclippedText(compose.onNodeWithTag("console-rounds-value"))
        circleContains(value)
        val last = compose.onNodeWithTag("console-rounds-stepper").fetchSemanticsNode().boundsInRoot
        val done = compose.onNodeWithTag("console-done").fetchSemanticsNode().boundsInRoot
        assertTrue("Stepper must clear Done", last.bottom <= done.top + 1f)
        // Check the same state as the render, after rotary input and the idle timeout.
        assertFirstClearsTime()
        assertEdgeLabel("console-done", "Done")
        assertEditorControlsFit("console-rounds-stepper")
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
        settle()
        compose.onNodeWithTag("console-done").performClick()
        assertTrue(requireNotNull(result).distanceEdited)
        assertNull(result?.distance)
        assertNull(result?.outcome()?.total)
    }

    @Test fun dismissedDistanceReopensAtEstimateFromChangedTime() {
        var draft by mutableStateOf(consoleDraft())
        var field by mutableStateOf(LIST)
        lateinit var back: OnBackPressedDispatcher
        render(scaffold = false) {
            back = requireNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            ConsoleFlow(draft, field, 2, rememberDialCopy(), false, { field = it }, { draft = it }, {})
        }
        compose.onNodeWithTag("console-list").performScrollToIndex(2)
        compose.onNodeWithTag("console-row-distance").performClick()
        compose.onNodeWithContentDescription("Distance 2").performSemanticsAction(SemanticsActions.ScrollToIndex) { it(75) }
        // The same platform back navigation as dismiss; no draft is committed.
        compose.runOnIdle { back.onBackPressed() }
        compose.onNodeWithTag("console-list").performScrollToIndex(1)
        compose.onNodeWithTag("console-row-time").performClick()
        compose.onNodeWithContentDescription("Time 1").performSemanticsAction(SemanticsActions.ScrollToIndex) { it(30) }
        settle()
        compose.onNodeWithTag("console-done").performClick()
        assertEquals(1800, draft.seconds)
        compose.onNodeWithTag("console-list").performScrollToIndex(3)
        compose.onNodeWithTag("console-row-distance").performClick()
        settle()
        compose.onNodeWithTag("console-done").performClick()
        assertEquals(draft.unit.toMetres(2.98), draft.distance)
    }

    @Test fun openEditorRestoresUncommittedPickAfterProcessDeath() {
        val restoration = StateRestorationTester(compose)
        var result: ConsoleDraft? = null
        render(scaffold = false, restoration = restoration) {
            var draft by androidx.compose.runtime.saveable.rememberSaveable(stateSaver = ConsoleDraft.saver) { mutableStateOf(consoleDraft()) }
            var field by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(TIME) }
            ConsoleFlow(draft, field, 2, rememberDialCopy(), false, { field = it }, { draft = it; result = it }, {})
        }
        compose.onNodeWithContentDescription("Time 1").performSemanticsAction(SemanticsActions.ScrollToIndex) { it(30) }
        settle()
        restoration.emulateSavedInstanceStateRestore()
        settle()
        compose.onNodeWithTag("console-done").performClick()
        assertEquals(1800, result?.seconds)
    }

    @Test fun zeroDistanceCannotBeCommittedAndWholeColumnPreservesHundredths() {
        var result: ConsoleDraft? = null
        // Seed the editor at 0.00; converting through picked() would reject zero.
        val draft = consoleDraft().copy(distance = 0, distanceEdited = true)
        lateinit var pickerState: ConsolePickerState
        lateinit var scope: CoroutineScope
        render {
            pickerState = rememberConsolePickerState(draft, DISTANCE)
            scope = rememberCoroutineScope()
            ConsoleEditor(draft, DISTANCE, rememberDialCopy(), pickerState) { result = it }
        }
        compose.onNodeWithTag("console-selected-numeral-0", useUnmergedTree = true).assertTextEquals("0")
        compose.onNodeWithTag("console-selected-numeral-1", useUnmergedTree = true).assertTextEquals("00")
        settle()
        compose.onNodeWithTag("console-done").assertIsNotEnabled()
        compose.onNodeWithTag("console-done").performClick()
        assertNull("Disabled Done must not commit zero distance", result)
        // Drive the editor's actual picker states directly, without accessibility scrolling.
        compose.runOnIdle { scope.launch { pickerState.states[1].scrollToOption(50) } }
        settle()
        compose.onNodeWithTag("console-selected-numeral-0", useUnmergedTree = true).assertTextEquals("0")
        compose.onNodeWithTag("console-selected-numeral-1", useUnmergedTree = true).assertTextEquals("50")
        // Whole-column index 0 is blank, 1 is zero, and 2 is one whole unit.
        compose.runOnIdle { scope.launch { pickerState.states[0].scrollToOption(2) } }
        settle()
        compose.onNodeWithTag("console-selected-numeral-0", useUnmergedTree = true).assertTextEquals("1")
        compose.onNodeWithTag("console-selected-numeral-1", useUnmergedTree = true).assertTextEquals("50")
        assertPickerNumerals()
        settle()
        compose.onNodeWithTag("console-done").assertIsEnabled()
        compose.onNodeWithTag("console-done").performClick()
        assertEquals(consoleDraft().unit.toMetres(1.50), result?.distance)
    }

    @Test fun timeFloorExplainsWhySaveIsDisabled() {
        val draft = consoleDraft(intervals = true).copy(seconds = 1499, effort = cloud.trotter.log.strength.domain.progression.CardioEffort.EASY)
        render { ConsoleScreen(draft, 2, rememberDialCopy(), false, {}, {}, {}) }
        compose.onNodeWithTag("console-save").assertIsNotEnabled()
        compose.onNodeWithTag("console-list").performScrollToIndex(2)
        settle()
        compose.onNodeWithTag("console-error-time", useUnmergedTree = true).assertTextEquals("At least 25:00")
        assertRowTextInsideCircle("console-row-time")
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
        compose.onNodeWithTag("console-list").performScrollToIndex(3)
        settle()
        assertRowTextInsideCircle("console-row-distance")
    }
}
