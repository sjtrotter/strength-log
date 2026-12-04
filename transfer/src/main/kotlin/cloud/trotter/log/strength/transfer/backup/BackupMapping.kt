package cloud.trotter.log.strength.transfer.backup

import cloud.trotter.log.strength.data.mapping.sides
import cloud.trotter.log.strength.data.mapping.withSides
import cloud.trotter.log.strength.data.serialization.SidesDto
import cloud.trotter.log.strength.domain.theme.KeepScreenOn
import cloud.trotter.log.strength.data.run.LegacyLog
import cloud.trotter.log.strength.data.serialization.SetJson
import cloud.trotter.log.strength.data.LifterProfile
import cloud.trotter.log.strength.data.serialization.V1Recipe
import cloud.trotter.log.strength.data.serialization.V1Anchors
import cloud.trotter.log.strength.data.serialization.V1Deadlift
import cloud.trotter.log.strength.data.serialization.V1Split
import cloud.trotter.log.strength.data.FullSnapshot
import cloud.trotter.log.strength.data.preferredPlan
import cloud.trotter.log.strength.data.db.entity.WorkoutRunEntity
import cloud.trotter.log.strength.data.db.entity.RunTrackEntity
import cloud.trotter.log.strength.data.db.entity.CustomExerciseEntity
import cloud.trotter.log.strength.data.db.entity.TestResultEntity
import cloud.trotter.log.strength.data.db.entity.CardioRouteEntity
import cloud.trotter.log.strength.data.db.entity.CardioSessionEntity
import cloud.trotter.log.strength.data.db.entity.CardioSetResultEntity
import cloud.trotter.log.strength.data.db.entity.ExerciseLogEntity
import cloud.trotter.log.strength.data.db.entity.PlanEntity
import cloud.trotter.log.strength.data.db.entity.ProgramDayEntity
import cloud.trotter.log.strength.data.db.entity.ProgramExerciseEntity
import cloud.trotter.log.strength.data.db.entity.SessionSetEntity
import cloud.trotter.log.strength.data.db.entity.WorkoutSessionEntity
import cloud.trotter.log.strength.domain.progression.EffortScale
import cloud.trotter.log.strength.domain.model.NOTE_MAX_LENGTH
import cloud.trotter.log.strength.domain.model.CardioMode
import cloud.trotter.log.strength.domain.model.Equipment
import cloud.trotter.log.strength.domain.model.SetStructure
import cloud.trotter.log.strength.domain.standards.RestCategory
import cloud.trotter.log.strength.domain.standards.RestSettings
import cloud.trotter.log.strength.domain.units.WeightUnit
import cloud.trotter.log.strength.domain.units.DistanceUnit
import cloud.trotter.log.strength.domain.theme.ThemePreference

/**
 * Maps between `:data`'s [FullSnapshot] (raw entities + settings) and the portable
 * [BackupDocument]. The document nests days under plans, exercises under days,
 * and sets under sessions, and drops row positions (they are the list order), so
 * this boundary is where that structure is folded and unfolded.
 *
 * Enum-valued *settings* are parsed leniently (an unknown name falls back to the
 * domain default), matching `SettingsStore`'s contract that a value from a newer
 * build never crashes a read. Enum values that would instead throw deeper in the
 * stack — a custom exercise's pattern/equipment — are checked up front by
 * [BackupCodec] and so are safe to parse strictly here.
 */

fun FullSnapshot.toDocument(): BackupDocument {
    val exercisesByDay = exercises.groupBy { it.planId to it.dayId }
    val daysByPlan = days.groupBy { it.planId }
    val setsBySession = sessionSets.groupBy { it.sessionId }
    val cardioSetsBySession = cardioSetResults.groupBy { it.cardioSessionId }
    val routesBySession = cardioRoutes.associateBy { it.cardioSessionId }
    return BackupDocument(
        schemaVersion = CURRENT_SCHEMA_VERSION,
        settings = SettingsBackup(
            bodyweightLb = profile.bodyweightLb?.let { Math.round(it).toInt() },
            bodyweightLbPrecise = profile.bodyweightLb,
            age = profile.age,
            weightUnit = unit.name,
            wizardComplete = wizardComplete,
            selectedPlanId = selectedPlanId,
            restTimerEnabled = restSettings.enabled,
            restRampSeconds = restSettings.overrides[RestCategory.RAMP],
            restTopSeconds = restSettings.overrides[RestCategory.TOP],
            restBackoffSeconds = restSettings.overrides[RestCategory.BACKOFF],
            restWorkSeconds = restSettings.overrides[RestCategory.WORK],
            restLightSeconds = restSettings.overrides[RestCategory.LIGHT],
            keepScreenOn = keepScreenOn == KeepScreenOn.DURING_WORKOUTS,
            keepScreen = keepScreenOn.name,
            topSetHelperSeen = topSetHelperSeen,
            supersetHelperSeen = supersetHelperSeen,
            theme = themePreference.name,
            distanceUnit = distanceUnit?.name,
            effortScale = effortScale.name,
        ),
        customExercises = customExercises.map {
            CustomExerciseBackup(
                id = it.id,
                name = it.name,
                pattern = it.pattern,
                equipmentCsv = it.equipmentCsv,
                perHand = it.perHand,
                goalStartLb = it.goalStartLb,
                tracking = it.tracking,
                targetReps = it.targetReps,
                targetSeconds = it.targetSeconds,
            )
        },
        plans = plans.sortedWith(compareBy({ it.position }, { it.id })).map { plan ->
            PlanBackup(
                id = plan.id,
                name = plan.name,
                origin = plan.origin,
                createdAt = plan.createdAt,
                archived = plan.archived,
                onToday = plan.onToday,
                offerStrengthIncreases = plan.offerStrengthIncreases,
                offerCardioIncreases = plan.offerCardioIncreases,
                recipeJson = plan.recipeJson,
                goalJson = plan.goalJson,
                testGoalJson = plan.testGoalJson,
                settingsJson = plan.settingsJson,
                autoApply = plan.autoApply,
                lightCycleRemaining = plan.lightCycleRemaining,
                deloadEveryCycles = plan.deloadEveryCycles,
                cyclesCompleted = plan.cyclesCompleted,
                suggestedDay = plan.suggestedDayId,
                days = daysByPlan[plan.id].orEmpty().sortedBy { it.position }.map { day ->
                    ProgramDayBackup(
                        dayId = day.dayId,
                        title = day.title,
                        emphasisLine = day.emphasisLine,
                        cardioJson = day.cardioJson,
                        kind = day.kind,
                        cardioBlockJson = day.cardioBlockJson,
                        nextRunId = day.nextRunId,
                        closedAt = day.closedAt,
                        cardioWorkingJson = day.cardioWorkingJson,
                        cardioKeepToPlan = day.cardioKeepToPlan,
                        cardioProgressBy = day.cardioProgressBy,
                        cardioIncreasePercent = day.cardioIncreasePercent,
                        cardioRuleJson = day.cardioRuleJson,
                        exercises = exercisesByDay[plan.id to day.dayId].orEmpty().sortedBy { it.position }.map { ex ->
                            ProgramExerciseBackup(
                                id = ex.id,
                                exerciseId = ex.exerciseId,
                                structure = ex.structure,
                                targetSets = ex.targetSets,
                                supersetExerciseId = ex.supersetExerciseId,
                                note = ex.note,
                                prescriptionJson = ex.prescriptionJson,
                                keepToPlan = ex.keepToPlan,
                                parkedLogsJson = ex.parkedLogsJson,
                                noteUpdatedAt = ex.noteUpdatedAt,
                                ruleJson = ex.ruleJson,
                                partnerRuleJson = ex.partnerRuleJson,
                            )
                        },
                    )
                },
            )
        },
        runs = runs.map { run ->
            RunBackup(run.id, run.planId, run.dayId, run.dayTitle, run.planName, run.startedAt,
                runTracks.filter { it.runId == run.id }.sortedWith(compareBy({ it.position }, { it.slot }, { it.id })).map {
                    RunTrackBackup(it.id, it.position, it.programExerciseId, it.slot, it.exerciseId,
                        it.retired, it.plannedJson, it.setsJson, it.updatedAt, it.dropped, it.note, it.openingJson)
                },
                draft = run.draft,
            )
        },
        testResults = testResults.map {
            TestResultBackup(id = it.id, completedAt = it.completedAt, planId = it.planId, dayId = it.dayId,
                runId = it.runId, programExerciseId = it.programExerciseId, setIndex = it.setIndex,
                exerciseId = it.exerciseId, eventId = it.eventId, eventVersion = it.eventVersion,
                windowSeconds = it.windowSeconds, count = it.count, seconds = it.seconds, stop = it.stop, rulesJson = it.rulesJson)
        },
        program = emptyList(),
        liveLogs = logs.map {
            LiveLogBackup(
                planId = it.planId,
                dayId = it.dayId,
                programExerciseId = it.programExerciseId,
                slot = it.slot,
                setsJson = it.setsJson,
                checkDate = null,
                updatedAt = it.updatedAt,
            )
        },
        sessions = sessions.map { s ->
            SessionBackup(
                id = s.id,
                dayId = s.dayId,
                dayTitle = s.dayTitle,
                startedAt = s.startedAt,
                completedAt = s.completedAt,
                bodyweightLb = s.bodyweightLb?.let { Math.round(it).toInt() },
                bodyweightLbPrecise = s.bodyweightLb,
                note = s.note,
                roughDay = s.roughDay,
                sets = setsBySession[s.id].orEmpty().map { set ->
                    SessionSetBackup(
                        id = set.id,
                        exerciseId = set.exerciseId,
                        exerciseName = set.exerciseName,
                        slot = set.slot,
                        setIndex = set.setIndex,
                        kind = set.kind,
                        weightLb = set.weightLb,
                        reps = set.reps,
                        done = set.done,
                        seconds = set.seconds,
                        startedAtMillis = set.startedAtMillis,
                        completedAtMillis = set.completedAtMillis,
                        trackPosition = set.trackPosition,
                        plannedIndex = set.plannedIndex,
                        rir = set.rir,
                        sides = set.sides()?.let(SidesDto::of),
                    )
                },
                planId = s.planId,
                planName = s.planName,
                runId = s.runId,
                plannedJson = s.plannedJson,
            )
        },
        cardioSessions = cardioSessions.map {
            CardioSessionBackup(
                id = it.id, dayId = it.dayId, mode = it.mode, hard = it.hard,
                label = it.label, startedAt = it.startedAt, completedAt = it.completedAt,
                seconds = it.seconds, stepsCompleted = it.stepsCompleted,
                planId = it.planId, planName = it.planName,
                activity = it.activity,
                note = it.note,
                effort = it.effort,
                increaseApplied = it.increaseApplied,
                route = routesBySession[it.id]?.pointsJson,
                console = it.consoleJson,
                sets = cardioSetsBySession[it.id].orEmpty().sortedWith(compareBy({ it.position }, { it.id })).map { set ->
                    CardioSetResultBackup(
                        id = set.id, specJson = set.specJson, status = set.status,
                        elapsedSeconds = set.elapsedSeconds, metres = set.metres, distanceSource = set.distanceSource,
                        metresAtEnd = set.metresAtEnd,
                        secondsAtEnd = set.secondsAtEnd,
                        readingSource = set.readingSource,
                        centis = set.centis,
                        timingMethod = set.timingMethod,
                        startProtocol = set.startProtocol,
                    )
                },
            )
        },
    )
}

fun BackupDocument.toSnapshot(): FullSnapshot {
    val profile = if (schemaVersion < 30 && !settings.hasLifterAnswers) LifterProfile() else LifterProfile(
        bodyweightLb = settings.bodyweightLbPrecise ?: settings.bodyweightLb?.toDouble(),
        age = settings.age,
    )
    val legacyRecipe = if (schemaVersion < 9) V1Recipe(
        equipment = checkNotNull(settings.equipment).mapNotNull { name ->
            Equipment.entries.firstOrNull { it.name == name }
        }.toSet(),
        cardioMode = enumOrDefault(settings.cardioMode, CardioMode.OUTDOOR_RUN),
        fiveKGoal = checkNotNull(settings.fiveKGoal),
        daysPerWeek = checkNotNull(settings.daysPerWeek).coerceIn(2, 6),
        split = enumOrDefault(settings.split, V1Split.FULL_BODY),
        anchorScheme = enumOrDefault(settings.anchorScheme, V1Anchors.PROTOTYPE),
        deadliftVariant = enumOrDefault(settings.deadliftVariant, V1Deadlift.TRAP_BAR),
    ) else null

    val programs = if (schemaVersion >= 8) {
        plans.map { it.id to it.days }
    } else {
        listOf(PlanEntity.LEGACY_ID to program)
    }
    val dayEntities = programs.flatMap { (planId, days) ->
        days.mapIndexed { index, day ->
            ProgramDayEntity(
                planId = planId,
                dayId = day.dayId,
                position = index,
                title = day.title,
                emphasisLine = day.emphasisLine,
                cardioJson = day.cardioJson,
                kind = day.kind,
                cardioBlockJson = if (schemaVersion >= 11) day.cardioBlockJson else null,
                nextRunId = if (schemaVersion >= 13) day.nextRunId else "",
                closedAt = if (schemaVersion >= 13) day.closedAt else null,
                cardioWorkingJson = if (schemaVersion >= 20) day.cardioWorkingJson else null,
                cardioKeepToPlan = schemaVersion >= 20 && day.cardioKeepToPlan,
                cardioProgressBy = if (schemaVersion >= 20) day.cardioProgressBy else null,
                cardioIncreasePercent = if (schemaVersion >= 20) day.cardioIncreasePercent else null,
                cardioRuleJson = if (schemaVersion >= 27) day.cardioRuleJson else null,
            )
        }
    }
    val exerciseEntities = programs.flatMap { (planId, days) ->
        days.flatMap { day ->
            day.exercises.mapIndexed { pos, ex ->
                ProgramExerciseEntity(
                    id = ex.id,
                    planId = planId,
                    dayId = day.dayId,
                    position = pos,
                    exerciseId = ex.exerciseId,
                    structure = if (schemaVersion >= 16) {
                        enumOrDefault(ex.structure, SetStructure.STRAIGHT)
                    } else {
                        SetStructure.fromLegacy(ex.isMain == true)
                    }.name,
                    targetSets = ex.targetSets,
                    supersetExerciseId = ex.supersetExerciseId,
                    note = ex.note,
                    prescriptionJson = if (schemaVersion >= 10) ex.prescriptionJson else null,
                    keepToPlan = ex.keepToPlan ?: (schemaVersion >= 10 && ex.prescriptionJson != null),
                    parkedLogsJson = if (schemaVersion >= 18) ex.parkedLogsJson else null,
                    noteUpdatedAt = if (schemaVersion >= 26) ex.noteUpdatedAt else null,
                    ruleJson = if (schemaVersion >= 27) ex.ruleJson else null,
                    partnerRuleJson = if (schemaVersion >= 27) ex.partnerRuleJson else null,
                )
            }
        }
    }
    val logEntities = liveLogs.filter { it.checkDate == null }.map {
        ExerciseLogEntity(
            planId = if (schemaVersion >= 8) checkNotNull(it.planId) else PlanEntity.LEGACY_ID,
            dayId = it.dayId,
            programExerciseId = it.programExerciseId,
            slot = it.slot,
            setsJson = it.setsJson,
            updatedAt = it.updatedAt,
        )
    }
    val sessionEntities = sessions.map {
        WorkoutSessionEntity(
            id = it.id,
            dayId = it.dayId,
            dayTitle = it.dayTitle,
            startedAt = it.startedAt,
            completedAt = it.completedAt,
            bodyweightLb = it.bodyweightLbPrecise ?: it.bodyweightLb?.toDouble(),
            note = it.note.ifEmpty { settings.sessionNotes[it.id].orEmpty() }.trim().take(NOTE_MAX_LENGTH),
            planId = it.planId,
            planName = it.planName,
            runId = if (schemaVersion >= 13) it.runId else null,
            plannedJson = if (schemaVersion >= 13) it.plannedJson else null,
            roughDay = schemaVersion >= 27 && it.roughDay,
        )
    }
    val sessionSetEntities = sessions.flatMap { s ->
        s.sets.map { set ->
            SessionSetEntity(
                id = set.id,
                sessionId = s.id,
                exerciseId = set.exerciseId,
                exerciseName = set.exerciseName,
                slot = set.slot,
                setIndex = set.setIndex,
                kind = set.kind,
                weightLb = set.weightLb,
                reps = set.reps,
                done = set.done,
                seconds = set.seconds,
                startedAtMillis = set.startedAtMillis,
                completedAtMillis = set.completedAtMillis,
                trackPosition = if (schemaVersion >= 13) set.trackPosition else null,
                plannedIndex = if (schemaVersion >= 13) set.plannedIndex else null,
                rir = if (schemaVersion >= 27) set.rir else null,
            ).withSides(if (schemaVersion >= 33) set.sides?.toDomain() else null)
        }
    }

    val restoredPlans = if (schemaVersion >= 8) plans.mapIndexed { index, plan ->
        PlanEntity(
            id = plan.id,
            name = plan.name,
            origin = plan.origin,
            position = index,
            createdAt = plan.createdAt,
            archived = plan.archived,
            onToday = schemaVersion >= 15 && plan.onToday == true,
            offerStrengthIncreases = schemaVersion < 20 || plan.offerStrengthIncreases,
            offerCardioIncreases = schemaVersion >= 20 && plan.offerCardioIncreases,
            recipeJson = if (schemaVersion >= 9) plan.recipeJson else null,
            goalJson = if (schemaVersion >= 25) plan.goalJson else null,
            testGoalJson = if (schemaVersion >= 35) plan.testGoalJson else null,
            settingsJson = if (schemaVersion >= 27) plan.settingsJson else null,
            autoApply = if (schemaVersion >= 27) plan.autoApply else false,
            lightCycleRemaining = if (schemaVersion >= 27) plan.lightCycleRemaining else 0,
            deloadEveryCycles = if (schemaVersion >= 27) plan.deloadEveryCycles else null,
            cyclesCompleted = if (schemaVersion >= 27) plan.cyclesCompleted else 0,
            suggestedDayId = if (schemaVersion >= 9) plan.suggestedDay else null,
        )
    } else emptyList()

    return FullSnapshot(
        profile = profile,
        unit = enumOrDefault(settings.weightUnit, WeightUnit.LB),
        wizardComplete = settings.wizardComplete,
        suggestedDay = if (schemaVersion >= 9) null else settings.suggestedDay,
        legacyRecipe = legacyRecipe,
        selectedPlanId = settings.selectedPlanId?.let { preferredPlan(restoredPlans, it)?.id },
        restSettings = RestSettings(
            enabled = settings.restTimerEnabled,
            overrides = settings.restOverrides(),
        ),
        keepScreenOn = KeepScreenOn.entries.firstOrNull { it.name == settings.keepScreen }
            ?: KeepScreenOn.fromLegacy(settings.keepScreenOn),
        topSetHelperSeen = settings.topSetHelperSeen,
        supersetHelperSeen = settings.supersetHelperSeen,
        themePreference = enumOrDefault(settings.theme, ThemePreference.SYSTEM),
        effortScale = if (schemaVersion >= 27) enumOrDefault(settings.effortScale, EffortScale.WORDS) else EffortScale.WORDS,
        distanceUnit = if (schemaVersion >= 19) settings.distanceUnit?.let { name ->
            DistanceUnit.entries.firstOrNull { it.name == name }
        } else null,
        customExercises = customExercises.map {
            CustomExerciseEntity(
                id = it.id,
                name = it.name,
                pattern = it.pattern,
                equipmentCsv = it.equipmentCsv,
                perHand = it.perHand,
                goalStartLb = it.goalStartLb,
                tracking = it.tracking,
                targetReps = it.targetReps,
                targetSeconds = it.targetSeconds,
            )
        },
        plans = if (schemaVersion >= 15) restoredPlans else {
            val preferredId = preferredPlan(restoredPlans, settings.selectedPlanId)?.id
            restoredPlans.map { it.copy(onToday = it.id == preferredId) }
        },
        runs = if (schemaVersion >= 13) runs.map {
            WorkoutRunEntity(it.id, it.planId, it.dayId, it.dayTitle, it.planName, it.startedAt, draft = it.draft)
        } else emptyList(),
        runTracks = if (schemaVersion >= 13) runs.flatMap { run ->
            run.tracks.map {
                RunTrackEntity(it.id, run.id, it.position, it.programExerciseId, it.slot, it.exerciseId,
                    it.retired, it.plannedJson, it.setsJson, it.updatedAt, it.dropped,
                    note = if (schemaVersion >= 26) it.note.trim().take(NOTE_MAX_LENGTH) else "",
                    openingJson = if (schemaVersion >= 27) it.openingJson else null)
            }
        } else emptyList(),
        days = dayEntities,
        exercises = exerciseEntities,
        logs = logEntities,
        legacyLogs = liveLogs.mapNotNull { log ->
            val date = log.checkDate ?: return@mapNotNull null
            LegacyLog(if (schemaVersion >= 8) checkNotNull(log.planId) else PlanEntity.LEGACY_ID,
                log.dayId, log.programExerciseId, log.slot, SetJson.decodeSets(log.setsJson), date, log.updatedAt)
        },
        sessions = sessionEntities,
        sessionSets = sessionSetEntities,
        cardioSessions = cardioSessions.map {
            CardioSessionEntity(
                id = it.id, dayId = it.dayId, mode = it.mode, hard = it.hard,
                label = it.label, startedAt = it.startedAt, completedAt = it.completedAt,
                seconds = it.seconds, stepsCompleted = it.stepsCompleted,
                planId = it.planId, planName = it.planName,
                activity = if (schemaVersion >= 12) it.activity else null,
                note = if (schemaVersion >= 22) it.note else "",
                effort = if (schemaVersion >= 27) it.effort else null,
                increaseApplied = if (schemaVersion >= 27) it.increaseApplied else false,
                consoleJson = if (schemaVersion >= 36) it.console else null,
            )
        },
        testResults = if (schemaVersion >= 35) testResults.map {
            TestResultEntity(id = it.id, completedAt = it.completedAt, planId = it.planId, dayId = it.dayId,
                runId = it.runId, programExerciseId = it.programExerciseId, setIndex = it.setIndex,
                exerciseId = it.exerciseId, eventId = it.eventId, eventVersion = it.eventVersion,
                windowSeconds = it.windowSeconds, count = it.count, seconds = it.seconds, stop = it.stop, rulesJson = it.rulesJson)
        } else emptyList(),
        cardioRoutes = cardioSessions.mapNotNull { s -> s.route?.let { CardioRouteEntity(s.id, it) } },
        cardioSetResults = if (schemaVersion >= 12) cardioSessions.flatMap { session ->
            session.sets.mapIndexed { position, set ->
                CardioSetResultEntity(
                    id = set.id, cardioSessionId = session.id, position = position,
                    specJson = set.specJson, status = set.status, elapsedSeconds = set.elapsedSeconds,
                    metres = set.metres, distanceSource = set.distanceSource,
                    metresAtEnd = if (schemaVersion >= 27) set.metresAtEnd else null,
                    secondsAtEnd = if (schemaVersion >= 27) set.secondsAtEnd else null,
                    readingSource = if (schemaVersion >= 27) set.readingSource else null,
                    centis = if (schemaVersion >= 27) set.centis else null,
                    timingMethod = if (schemaVersion >= 27) set.timingMethod else null,
                    startProtocol = if (schemaVersion >= 27) set.startProtocol else null,
                )
            }
        } else emptyList(),
    )
}

/**
 * The document's five nullable rest fields as the domain's override map. A null
 * field is simply omitted — absent means "use the [cloud.trotter.log.strength.domain.standards.RestPolicy]
 * default", the same rule `SettingsStore` reads and writes — so this is the one
 * place the field↔category pairing is spelled out.
 */
fun SettingsBackup.restOverrides(): Map<RestCategory, Int> = buildMap {
    restRampSeconds?.let { put(RestCategory.RAMP, it) }
    restTopSeconds?.let { put(RestCategory.TOP, it) }
    restBackoffSeconds?.let { put(RestCategory.BACKOFF, it) }
    restWorkSeconds?.let { put(RestCategory.WORK, it) }
    restLightSeconds?.let { put(RestCategory.LIGHT, it) }
}

private inline fun <reified E : Enum<E>> enumOrDefault(name: String?, default: E): E =
    enumValues<E>().firstOrNull { it.name == name } ?: default
