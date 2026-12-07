package cloud.trotter.log.strength

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.Description
import org.junit.runners.model.Statement
import kotlin.test.assertFailsWith

class RequestedWindowSizeRuleTest {
    @Test fun restoresAnUnsetPropertyAfterFailure() = preservingProperty {
        System.clearProperty(PROPERTY)
        val failure = IllegalStateException("test failed")
        val statement = RequestedWindowSizeRule().apply(statement {
            assertEquals("true", System.getProperty(PROPERTY))
            throw failure
        }, description)

        assertSame(failure, assertFailsWith<IllegalStateException> { statement.evaluate() })
        assertNull(System.getProperty(PROPERTY))
    }

    @Test fun restoresThePreviousValue() = preservingProperty {
        System.setProperty(PROPERTY, "false")
        RequestedWindowSizeRule().apply(statement {
            assertEquals("true", System.getProperty(PROPERTY))
        }, description).evaluate()

        assertEquals("false", System.getProperty(PROPERTY))
    }

    @Test fun leavesOtherMethodsAlone() = preservingProperty {
        System.clearProperty(PROPERTY)
        RequestedWindowSizeRule { it.methodName == "dialog" }.apply(statement {
            assertNull(System.getProperty(PROPERTY))
        }, description).evaluate()

        assertNull(System.getProperty(PROPERTY))
    }

    private fun statement(block: () -> Unit) = object : Statement() {
        override fun evaluate() = block()
    }

    private fun preservingProperty(block: () -> Unit) {
        val previous = System.getProperty(PROPERTY)
        try {
            block()
        } finally {
            if (previous == null) System.clearProperty(PROPERTY) else System.setProperty(PROPERTY, previous)
        }
    }

    private val description = Description.createTestDescription(javaClass, "test")

    private companion object {
        const val PROPERTY = "robolectric.windowManager.useRequestedSize"
    }
}
