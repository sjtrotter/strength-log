package cloud.trotter.log.strength.wear.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import cloud.trotter.log.strength.domain.model.MachineNumber
import cloud.trotter.log.strength.wear.R

@Composable
internal fun DialCopy.withConsoleCopy(): DialCopy {
    val log = stringResource(R.string.console_log)
    val savedOnWatch = stringResource(R.string.console_saved_on_watch)
    val logged = stringResource(R.string.console_logged)
    val loggedOnPhone = stringResource(R.string.console_logged_on_phone)
    val couldntSave = stringResource(R.string.console_couldnt_save)
    val tapToRetry = stringResource(R.string.console_tap_to_retry)
    val estimated = stringResource(R.string.console_estimated)
    val rounds = stringResource(R.string.console_rounds)
    val ofRounds = stringResource(R.string.console_of_rounds)
    val addNumber = stringResource(R.string.console_add_number)
    val time = stringResource(R.string.console_time)
    val distance = stringResource(R.string.console_distance)
    val steps = stringResource(R.string.console_steps)
    val atPlan = stringResource(R.string.console_at_plan)
    val atLeast = stringResource(R.string.console_at_least)
    val overDistance = stringResource(R.string.console_over_distance)
    val rpe = stringResource(R.string.console_rpe)
    val save = stringResource(R.string.console_save)
    val saving = stringResource(R.string.console_saving)
    val editorDone = stringResource(R.string.console_done)
    val efforts = listOf(stringResource(R.string.console_effort_easy), stringResource(R.string.console_effort_good), stringResource(R.string.console_effort_hard))
    val labels = MachineNumber.entries.associateWith { number -> stringResource(when (number) {
        MachineNumber.LEVEL -> R.string.console_number_level
        MachineNumber.INCLINE -> R.string.console_number_incline
        MachineNumber.SPEED -> R.string.console_number_speed
        MachineNumber.WATTS -> R.string.console_number_watts
        MachineNumber.CADENCE -> R.string.console_number_cadence
        MachineNumber.HEART_RATE -> R.string.console_number_heart_rate
        MachineNumber.SPLIT -> R.string.console_number_split
        MachineNumber.STEP_RATE -> R.string.console_number_step_rate
        MachineNumber.FLOORS -> R.string.console_number_floors
    }) }
    val configuration = LocalConfiguration.current
    return remember(this, configuration) {
        copy(
            log = log,
            savedOnWatch = savedOnWatch,
            logged = { logged.format(it) },
            loggedOnPhone = loggedOnPhone,
            couldntSave = couldntSave,
            tapToRetry = tapToRetry,
            estimated = estimated,
            rounds = rounds,
            ofRounds = { current, total -> ofRounds.format(current, total) },
            addNumber = addNumber,
            time = time,
            distance = distance,
            steps = steps,
            atPlan = { atPlan.format(it) },
            atLeast = { atLeast.format(it) },
            overDistance = overDistance,
            rpe = rpe,
            save = save,
            saving = saving,
            editorDone = editorDone,
            effortLines = efforts,
            numberLabel = { number, unit -> if (number == MachineNumber.SPEED) labels.getValue(number).format(unit) else labels.getValue(number) },
        )
    }
}
