package cloud.trotter.log.strength.transfer.health

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
