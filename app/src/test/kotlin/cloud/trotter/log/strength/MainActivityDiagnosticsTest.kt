package cloud.trotter.log.strength

import android.app.Application
import android.content.Intent
import android.net.Uri
import cloud.trotter.log.strength.diag.RecordingDiagLog
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class MainActivityDiagnosticsTest {
    @Test fun startActivityRecordsOnlyTheIntentMetadata() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).get()
        val log = RecordingDiagLog()
        activity.diagLog = log
        activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com/private"))
            .setPackage("com.example.viewer").putExtra("note", "private"))
        val event = log.events.single { it.kind == "start_activity" }
        assertEquals(Intent.ACTION_VIEW, event.fields["action"])
        assertEquals("https", event.fields["scheme"])
        assertEquals("com.example.viewer", event.fields["package"])
        assertEquals(-1, event.fields["request"])
        assertEquals(setOf("action", "scheme", "package", "component", "request", "inner"), event.fields.keys)
    }

    @Test fun touchMarkersAreLimitedToOnePerSecondAndCountInteractions() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).get()
        val log = RecordingDiagLog()
        activity.diagLog = log
        activity.onUserInteraction()
        repeat(10) { activity.onUserInteraction() }
        ShadowSystemClock.advanceBy(Duration.ofMillis(999))
        activity.onUserInteraction()
        assertEquals(listOf(1), log.events.map { it.fields["n"] })
        ShadowSystemClock.advanceBy(Duration.ofMillis(1))
        activity.onUserInteraction()
        assertEquals(listOf(1, 12), log.events.map { it.fields["n"] })
    }
}
