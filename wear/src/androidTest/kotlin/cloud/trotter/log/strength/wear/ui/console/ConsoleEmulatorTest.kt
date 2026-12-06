package cloud.trotter.log.strength.wear.ui.console

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Runs only in CI's Wear emulator; never requires a physical watch. */
@RunWith(Parameterized::class)
class ConsoleEmulatorTest(override val faceDp: Int, override val fontScale: Float) : ConsoleUiContract() {
    override fun screenshotDirectory() = File(
        InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "console-renders",
    )
    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0}dp-font{1}")
        fun faces() = listOf(arrayOf<Any>(192, 1.0f), arrayOf<Any>(192, 1.3f), arrayOf<Any>(227, 1.0f), arrayOf<Any>(227, 1.3f))
    }
}
