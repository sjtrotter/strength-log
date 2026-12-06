package cloud.trotter.log.strength.wear.ui.console

import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w192dp-h192dp-round-watch-xhdpi")
class Console192RenderTest : ConsoleUiContract() {
    override val faceDp = 192
    override val fontScale = 1.0f
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w192dp-h192dp-round-watch-xhdpi")
class Console192LargeFontRenderTest : ConsoleUiContract() {
    override val faceDp = 192
    override val fontScale = 1.3f
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w227dp-h227dp-round-watch-xhdpi")
class Console227RenderTest : ConsoleUiContract() {
    override val faceDp = 227
    override val fontScale = 1.0f
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w227dp-h227dp-round-watch-xhdpi")
class Console227LargeFontRenderTest : ConsoleUiContract() {
    override val faceDp = 227
    override val fontScale = 1.3f
}
