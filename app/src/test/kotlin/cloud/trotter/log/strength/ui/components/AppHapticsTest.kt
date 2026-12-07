package cloud.trotter.log.strength.ui.components

import android.view.HapticFeedbackConstants
import kotlin.test.Test
import kotlin.test.assertEquals

class AppHapticsTest {
    @Test fun `cues use their authored constants at API boundaries`() {
        for ((cue, sdk, expected) in listOf(
            Triple(AppHaptics.Cue.STEP_DETENT, 34, HapticFeedbackConstants.SEGMENT_TICK),
            Triple(AppHaptics.Cue.STEP_DETENT, 33, HapticFeedbackConstants.CLOCK_TICK),
            Triple(AppHaptics.Cue.CONFIRM_TICK, 33, HapticFeedbackConstants.CONFIRM),
            Triple(AppHaptics.Cue.UNTICK, 33, HapticFeedbackConstants.CLOCK_TICK),
            Triple(AppHaptics.Cue.FINISH, 33, HapticFeedbackConstants.CONFIRM),
            Triple(AppHaptics.Cue.BOUNDARY, 33, HapticFeedbackConstants.REJECT),
            Triple(AppHaptics.Cue.CONFIRM_TICK, 29, HapticFeedbackConstants.VIRTUAL_KEY),
            Triple(AppHaptics.Cue.FINISH, 26, HapticFeedbackConstants.VIRTUAL_KEY),
            Triple(AppHaptics.Cue.BOUNDARY, 26, HapticFeedbackConstants.LONG_PRESS),
            Triple(AppHaptics.Cue.UNTICK, 26, HapticFeedbackConstants.CLOCK_TICK),
        )) {
            assertEquals(expected, AppHaptics.feedbackConstant(cue, sdk), "$cue on API $sdk")
        }
    }
}
