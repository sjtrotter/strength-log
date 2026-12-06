package cloud.trotter.log.strength.wear.ui

import cloud.trotter.log.strength.domain.model.MachineNumber

/** Localized copy resolved at the Compose boundary before the pure render model is built. */
data class DialCopy(
    val continueText: String,
    val start: String,
    val day: (String) -> String,
    val setOf: (Int, Int) -> String,
    val exerciseKind: (String, String) -> String,
    val waitingOnPhone: String,
    val swapping: String,
    val useThis: String,
    val alternateOf: (Int, Int) -> String,
    val tapToLog: String,
    val goal: (String) -> String,
    val rest: String,
    val tapToSkip: String,
    val next: (String) -> String,
    val rested: (String) -> String,
    val done: String,
    val minutes: (Int) -> String,
    val volume: (String, String) -> String,
    val sets: (Int) -> String,
    val undo: String,
    val set: (Int) -> String,
    val took: (String) -> String,
    val thenPartner: (String, String) -> String,
    val releaseToReturn: String,
    val queued: (Int) -> String,
    val nothingOnToday: String,
    val noExercisesYet: String,
    val rampLabel: (Int) -> String,
    val topLabel: String,
    val backoffLabel: String,
    val cardio: String,
    val cardioStart: String,
    val cardioHoldToStop: String,
    val cardioStop: String,
    val log: String = "Log",
    val savedOnWatch: String = "Saved on watch",
    val logged: (String) -> String = { "Logged $it" },
    val loggedOnPhone: String = "Logged on phone",
    val couldntSave: String = "Couldn't save",
    val tapToRetry: String = "Tap to retry",
    val estimated: String = "estimated",
    val rounds: String = "Rounds",
    val ofRounds: (Int, Int) -> String = { value, count -> "$value of $count" },
    val addNumber: String = "Add number",
    val time: String = "Time",
    val distance: String = "Distance",
    val steps: String = "Steps",
    val atPlan: (String) -> String = { "At $it" },
    val atLeast: (String) -> String = { "At least $it" },
    val overDistance: String = "No more than your total distance",
    val rpe: String = "RPE",
    val effortLines: List<String> = listOf("Easy · full sentences", "Good · short sentences", "Hard · a few words"),
    val save: String = "Save",
    val saving: String = "Saving…",
    val editorDone: String = "Done",
    val numberLabel: (MachineNumber, String) -> String = { number, unit ->
        when (number) {
            MachineNumber.LEVEL -> "Level"
            MachineNumber.INCLINE -> "Incline %"
            MachineNumber.SPEED -> "Speed $unit/h"
            MachineNumber.WATTS -> "Watts"
            MachineNumber.CADENCE -> "Cadence rpm"
            MachineNumber.HEART_RATE -> "Heart rate bpm"
            MachineNumber.SPLIT -> "Split /500 m"
            MachineNumber.STEP_RATE -> "Step rate /min"
            MachineNumber.FLOORS -> "Floors"
        }
    },
    val logOnPhone: String = "Log on phone",
    val timedRepStop: String = "Stop",
    val timesUp: String = "Time’s up",
    val repAim: (Int) -> String = { "/ $it" },
)
