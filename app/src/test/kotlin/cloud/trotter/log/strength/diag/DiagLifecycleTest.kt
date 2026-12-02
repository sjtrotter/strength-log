package cloud.trotter.log.strength.diag

import android.app.Activity
import android.app.Application
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DiagLifecycleTest {
    @Test fun callbacksRecordEachActivityTransitionAndRestoreState() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val log = RecordingDiagLog()
        val callbacks = DiagLifecycleCallbacks(log)
        application.registerActivityLifecycleCallbacks(callbacks)
        try {
            Robolectric.buildActivity(Activity::class.java).use { controller ->
                controller.create(Bundle()).start().resume().pause().stop().destroy()
            }
            assertEquals(listOf("created", "started", "resumed", "paused", "stopped", "destroyed"),
                log.events.map { it.fields["event"] })
            assertEquals(setOf("Activity"), log.events.map { it.fields["activity"] }.toSet())
            assertEquals(true, log.events.first().fields["restored"])
            assertEquals(false, log.events.last().fields["changing_config"])
            log.events.clear()
            Robolectric.buildActivity(Activity::class.java).use { it.create().destroy() }
            assertFalse(log.events.first().fields["restored"] as Boolean)
        } finally {
            application.unregisterActivityLifecycleCallbacks(callbacks)
        }
    }

    @Test fun defaultErrorHelperRecordsOnlyWhereAndClass() {
        val log = RecordingDiagLog()
        log.error("test", IllegalStateException("sentinel"))
        assertEquals(RecordingDiagLog.Event("error", mapOf("where" to "test",
            "class" to "java.lang.IllegalStateException")), log.events.single())
    }
}
