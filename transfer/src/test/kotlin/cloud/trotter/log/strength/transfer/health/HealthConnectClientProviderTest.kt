package cloud.trotter.log.strength.transfer.health

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import kotlin.test.assertFailsWith
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
class HealthConnectClientProviderTest {
    @Test fun unavailableSdkReportsStatusForEveryGet() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val statuses = mutableListOf<Pair<Int, Boolean>>()
        val provider = DefaultHealthConnectClientProvider(context) { sdk, client -> statuses += sdk to client }
        repeat(2) { assertNull(provider.get()) }
        assertEquals(List(2) { HealthConnectClient.SDK_UNAVAILABLE to false }, statuses)
    }

    @Test fun reportReadsExposeAvailabilityAndOnlyThePermissionCount() = runTest {
        val absent = HealthConnectReader()
        assertFalse(absent.availabilityForReport())
        assertEquals(0, absent.grantedPermissionCountForReport())
        val client = FakeHealthConnectClient(grantedPermissions = setOf("first", "second"))
        val reader = HealthConnectReader(HealthConnectClientProvider { client }, "own")
        assertTrue(reader.availabilityForReport())
        assertEquals(2, reader.grantedPermissionCountForReport())
    }

    @Test fun reportReadsPreserveProviderAndPermissionFailures() = runTest {
        val brokenProvider = HealthConnectReader(HealthConnectClientProvider { error("provider") }, "own")
        assertFailsWith<IllegalStateException> { brokenProvider.availabilityForReport() }
        assertFailsWith<IllegalStateException> { brokenProvider.grantedPermissionCountForReport() }
        val client = FakeHealthConnectClient(beforePermissionCheck = { error("permissions") })
        val reader = HealthConnectReader(HealthConnectClientProvider { client }, "own")
        assertFailsWith<IllegalStateException> { reader.grantedPermissionCountForReport() }
    }

}
