package cloud.trotter.log.strength.run

import cloud.trotter.log.strength.domain.diag.DiagLog
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import androidx.core.content.ContextCompat
import androidx.core.location.LocationListenerCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.location.LocationRequestCompat
import cloud.trotter.log.strength.domain.cardio.Fix
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

@Singleton
open class PlatformLocationSource @Inject constructor(
    @ApplicationContext private val context: Context,
    private val diag: DiagLog = DiagLog.None,
) : LocationSource {
    private val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager

    override fun access(): LocationAccess = when {
        !context.packageManager.hasSystemFeature(PackageManager.FEATURE_LOCATION_GPS) -> LocationAccess.UNAVAILABLE
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ->
            if (LocationManagerCompat.isLocationEnabled(manager) && manager.isProviderEnabled(LocationManager.GPS_PROVIDER))
                LocationAccess.PRECISE else LocationAccess.LOCATION_OFF
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED ->
            LocationAccess.APPROXIMATE
        else -> LocationAccess.DENIED
    }

    override fun updates(): Flow<Fix> = callbackFlow {
        val listener = LocationListenerCompat { location ->
            trySend(location.toFix())
        }
        try {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                close()
                return@callbackFlow
            }
            LocationManagerCompat.requestLocationUpdates(
                manager, LocationManager.GPS_PROVIDER,
                LocationRequestCompat.Builder(1_000L)
                    .setQuality(LocationRequestCompat.QUALITY_HIGH_ACCURACY)
                    .setMinUpdateIntervalMillis(1_000L)
                    .setMinUpdateDistanceMeters(0f).build(),
                ContextCompat.getMainExecutor(context), listener,
            )
        } catch (e: SecurityException) {
            diag.error("run.platform_updates", e)
            close()
        }
        awaitClose { LocationManagerCompat.removeUpdates(manager, listener) }
    }
}
