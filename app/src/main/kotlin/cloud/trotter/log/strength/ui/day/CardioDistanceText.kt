package cloud.trotter.log.strength.ui.day

import cloud.trotter.log.strength.domain.units.DistanceUnit
import java.util.Locale

/** Estimates use fixed hundredths ("about 2.70 mi"); measured values retain their existing formatting. */
internal fun estimatedDistanceText(metres: Int, unit: DistanceUnit): String = if (unit == DistanceUnit.M) unit.format(metres)
    else String.format(Locale.US, "%.2f %s", unit.fromMetres(metres), unit.symbol)
