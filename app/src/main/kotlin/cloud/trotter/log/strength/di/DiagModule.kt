package cloud.trotter.log.strength.di

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import cloud.trotter.log.strength.diag.ChargingState
import cloud.trotter.log.strength.domain.diag.DiagLog
import cloud.trotter.log.strength.diag.FileDiagLog
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
abstract class DiagModule {
    @Binds abstract fun diagLog(log: FileDiagLog): DiagLog

    companion object {
        @Provides
        fun charging(@ApplicationContext context: Context): ChargingState = ChargingState {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                ?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)?.let { it != 0 } ?: false
        }
    }
}
