package cloud.trotter.log.strength

import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/** Robolectric's full-screen frame for wrap-content dialogs can keep Compose from idling. */
class RequestedWindowSizeRule(
    private val enabled: (Description) -> Boolean = { true },
) : TestRule {
    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            if (!enabled(description)) {
                base.evaluate()
                return
            }
            val previous = System.getProperty(PROPERTY)
            System.setProperty(PROPERTY, "true")
            try {
                base.evaluate()
            } finally {
                if (previous == null) System.clearProperty(PROPERTY) else System.setProperty(PROPERTY, previous)
            }
        }
    }

    private companion object {
        const val PROPERTY = "robolectric.windowManager.useRequestedSize"
    }
}
