package cloud.trotter.log.strength.transfer.backup

import cloud.trotter.log.strength.domain.model.LoggedSet
import cloud.trotter.log.strength.domain.model.sidesAgree
import cloud.trotter.log.strength.data.catalog.ExerciseCatalog
import cloud.trotter.log.strength.data.preferredPlan
import cloud.trotter.log.strength.data.db.entity.PlanEntity
import cloud.trotter.log.strength.data.db.entity.PlanOrigin
import cloud.trotter.log.strength.data.db.entity.Slot
import cloud.trotter.log.strength.data.serialization.CardioRouteJson
import cloud.trotter.log.strength.data.serialization.ConsoleReadoutJson
import cloud.trotter.log.strength.data.serialization.CardioBlockJson
import cloud.trotter.log.strength.data.serialization.CardioDto
import cloud.trotter.log.strength.data.serialization.CardioRuleJson
import cloud.trotter.log.strength.data.serialization.CardioTiming
import cloud.trotter.log.strength.data.serialization.PlanSettingsJson
import cloud.trotter.log.strength.data.serialization.SlotRuleJson
import cloud.trotter.log.strength.domain.progression.CardioEffort
import cloud.trotter.log.strength.domain.progression.EffortScale
import cloud.trotter.log.strength.data.serialization.ParkedLogsJson
import cloud.trotter.log.strength.data.serialization.TestGoalJson
import cloud.trotter.log.strength.data.serialization.TestEventJson
import cloud.trotter.log.strength.domain.standards.TestRef
import cloud.trotter.log.strength.domain.standards.TestStop
import cloud.trotter.log.strength.data.serialization.PlanGoalJson
import cloud.trotter.log.strength.data.serialization.SetupRecipeJson
import cloud.trotter.log.strength.data.serialization.PlanRecipeJson
import cloud.trotter.log.strength.data.serialization.PrescriptionJson
import cloud.trotter.log.strength.data.serialization.OpeningJson
import cloud.trotter.log.strength.data.serialization.SetJson
import cloud.trotter.log.strength.data.serialization.SessionPlanJson
import cloud.trotter.log.strength.domain.library.ExerciseLibrary
import cloud.trotter.log.strength.domain.library.TrackingType
import cloud.trotter.log.strength.domain.progression.CardioMeasures
import cloud.trotter.log.strength.domain.model.ProgressMeasure
import cloud.trotter.log.strength.domain.model.allows
import cloud.trotter.log.strength.domain.model.CardioActivity
import cloud.trotter.log.strength.domain.model.CardioSetResult
import cloud.trotter.log.strength.domain.model.CardioSetStatus
import cloud.trotter.log.strength.domain.model.DistanceSource
import cloud.trotter.log.strength.domain.model.ReadingSource
import cloud.trotter.log.strength.domain.model.Equipment
import cloud.trotter.log.strength.domain.model.MovementPattern
import cloud.trotter.log.strength.domain.model.SetKind
import cloud.trotter.log.strength.domain.standards.RestPolicy
import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.booleanOrNull

/**
 * The pure (Android-free, JVM-testable) core of the A2 backup: it turns a
 * [BackupDocument] into deterministic JSON and back, and — critically — validates
 * an untrusted file completely *before* any of it is handed to the database.
 *
 * The validation order is deliberate, cheapest and most-fundamental first, so a
 * bad file is rejected as early as possible: size → JSON well-formedness →
 * schema version → structural decode → semantic sanity.
 *
 * [maxBytes] is injectable purely so tests can drive the size guard with small
 * inputs; production uses [DEFAULT_MAX_BYTES].
 */
class BackupCodec(private val maxBytes: Long = DEFAULT_MAX_BYTES) {

    private val json = Json {
        encodeDefaults = true
        // Tolerate additive fields from a *same-version* newer build, matching the
        // rule `:data` uses for its own stored JSON. Version incompatibilities are
        // caught explicitly by the schemaVersion check, not silently swallowed.
        ignoreUnknownKeys = true
    }

    fun encode(document: BackupDocument): String =
        json.encodeToString(BackupDocument.serializer(), document)

    /** Reads a backup off a stream, enforcing the byte ceiling as it goes so an
     *  oversized (or endless) file never fully buffers. */
    fun readCapped(input: InputStream): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) throw BackupError.TooLarge(total, maxBytes)
            out.write(buf, 0, n)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    /**
     * Decodes and fully validates [text], throwing a typed [BackupError] on any
     * problem. On success the returned document is safe to restore as-is.
     */
    fun decode(text: String): BackupDocument {
        if (text.length.toLong() > maxBytes) throw BackupError.TooLarge(text.length.toLong(), maxBytes)

        val root = try {
            json.parseToJsonElement(text)
        } catch (e: SerializationException) {
            throw BackupError.Malformed("not valid JSON", e)
        }
        val raw = root as? JsonObject
            ?: throw BackupError.Malformed("top-level value is not a JSON object")
        val version = (raw["schemaVersion"] as? JsonPrimitive)?.intOrNull
            ?: throw BackupError.Malformed("missing or non-integer schemaVersion")
        // Future plan goals stay unknown in old versions, even when they have the wrong type.
        val obj = if (version < 35) {
            val plans = raw["plans"] as? JsonArray
            if (plans == null) raw else JsonObject(raw + ("plans" to JsonArray(
                plans.map { if (it is JsonObject) JsonObject(it - "testGoalJson") else it },
            )))
        } else raw

        if (version in 1..36) requireV37ShapesAbsent(obj)
        if (version in 1..35) {
            (obj["cardioSessions"] as? JsonArray)?.forEach { value ->
                val session = value as? JsonObject ?: return@forEach
                if (session["console"] != null && session["console"] != JsonNull) {
                    throw BackupError.Inconsistent("console requires schema v36")
                }
                (session["sets"] as? JsonArray)?.forEach { row ->
                    val set = row as? JsonObject
                    if ((set?.get("distanceSource") as? JsonPrimitive)?.content == "ESTIMATED" ||
                        (set?.get("readingSource") as? JsonPrimitive)?.content == "ESTIMATED") {
                        throw BackupError.Inconsistent("estimated sources require schema v36")
                    }
                }
            }
        }
        if (version in 1..34) requireV35ShapesAbsent(obj)
        if (version in 1..32) requireSidesAbsent(obj)
        if (version in 1..33) requireV34ShapesAbsent(obj)
        if (version in 1..31) requireV32ShapesAbsent(obj)
        if (version in 1..30) requireV31ShapesAbsent(obj)

        // Pre-v27 decoding discards settingsJson, so inspect its v28 and v29 facts before that version shaping.
        if (version in 1..26) {
            (obj["plans"] as? JsonArray)?.forEach { plan ->
                val fields = plan as? JsonObject
                val settings = (fields?.get("settingsJson") as? JsonPrimitive)?.content
                if (settings?.let(PlanSettingsJson::hasLegacyMains) == true) {
                    throw BackupError.Inconsistent("settingsJson legacyMains requires schema v29")
                }
                if (settings?.let(PlanSettingsJson::hasPlanFacts) == true) {
                    throw BackupError.Inconsistent("settingsJson equipment and goals require schema v28")
                }
                val recipe = (fields?.get("recipeJson") as? JsonPrimitive)?.content
                if (recipe?.let(SetupRecipeJson::isV2) == true) {
                    throw BackupError.Inconsistent("recipe v2 requires schema v28")
                }
            }
        }
        if (version < 23) {
            (obj["plans"] as? JsonArray)?.forEach { plan ->
                val recipe = ((plan as? JsonObject)?.get("recipeJson") as? JsonPrimitive)?.content
                if (recipe != null) {
                    val fields = runCatching { json.parseToJsonElement(recipe) as? JsonObject }.getOrNull()
                    if (fields?.containsKey("cardioFirst") == true) {
                        throw BackupError.Inconsistent("cardioFirst requires schema v23")
                    }
                }
            }
        }
        val document = when (version) {
            // Every version shares one decoder, with defaulted additions: v2
            // added session-set `seconds` and custom-exercise tracking/targets,
            // v3 added the rest-timer prefs, v4
            // added keep-screen-on, v5 made a session's bodyweight nullable, v6
            // added cardio sessions, v7 added program-day kinds, and v8 added
            // plans and their live-log/selection pointers; v9 added each plan's
            // recipe and rotation; v10 added authored prescriptions; v28 added recipe v2 and plan settings'
            // equipment and goals; v29 added plan settings' legacyMains; v30 made the profile optional;
            // v33 added each-side results. Older documents decode
            // with newer fields at their defaults; the version determines which
            // program shape is valid and how it restores. A newer version is
            // still rejected loudly rather than silently misread.
            1, 2, 3, 4 -> withLegacyUnknownBodyweight(decodeCurrent(requireLegacySessionBodyweights(obj), version))
            5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25, 26, 27, 28, 29, 30, 31, 32, 33, 34, 35, 36,
            CURRENT_SCHEMA_VERSION -> decodeCurrent(obj, version)
            else -> throw BackupError.UnsupportedSchemaVersion(version, CURRENT_SCHEMA_VERSION)
        }
        validate(document)
        return document
    }

    private fun requireV37ShapesAbsent(root: JsonObject) {
        fun visit(value: JsonElement) {
            when (value) {
                is JsonArray -> value.forEach(::visit)
                is JsonObject -> {
                    if ((value["activity"] as? JsonPrimitive)?.content == "STAIR_CLIMBER") {
                        throw BackupError.Inconsistent("stair climber requires schema v37")
                    }
                    value.forEach { (key, child) ->
                        if (key in listOf("cardioBlockJson", "cardioWorkingJson", "goalJson") && child is JsonPrimitive && child.isString) {
                            runCatching { json.parseToJsonElement(child.content) }.getOrNull()?.let(::visit)
                        } else visit(child)
                    }
                }
                else -> Unit
            }
        }
        visit(root)
    }

    /** Check before legacy shaping discards future fields, without changing old payload parsing (#644). */
    private fun requireSidesAbsent(root: JsonObject) {
        fun visit(value: JsonElement) {
            when (value) {
                is JsonArray -> value.forEach(::visit)
                is JsonObject -> {
                    if (value["sides"] != null && value["sides"] != JsonNull && "weightLb" in value && "reps" in value) {
                        throw BackupError.Inconsistent("each-side results require schema v33")
                    }
                    value.forEach { (key, child) ->
                        if (key in listOf("setsJson", "plannedJson", "parkedLogsJson") && child is JsonPrimitive && child.isString) {
                            runCatching { json.parseToJsonElement(child.content) }.getOrNull()?.let(::visit)
                        } else visit(child)
                    }
                }
                else -> Unit
            }
        }
        visit(root)
    }

    /** Earlier writers cannot produce test links, answers or results (#646). */
    private fun requireV35ShapesAbsent(root: JsonObject) {
        if ((root["testResults"] as? JsonArray)?.isNotEmpty() == true) {
            throw BackupError.Inconsistent("test results require schema v35")
        }
        (root["plans"] as? JsonArray)?.forEach { element ->
            val plan = element as? JsonObject ?: return@forEach
            val recipe = (plan["recipeJson"] as? JsonPrimitive)?.content?.let {
                runCatching { json.parseToJsonElement(it) as? JsonObject }.getOrNull()
            }
            if ((recipe?.get("tests") as? JsonArray)?.isNotEmpty() == true) {
                throw BackupError.Inconsistent("test answers require schema v35")
            }
            forEachPrescription(plan) { prescription ->
                if (prescription["testEventId"] != null && prescription["testEventId"] != JsonNull) {
                    throw BackupError.Inconsistent("test link requires schema v35")
                }
            }
        }
    }

    private fun forEachPrescription(plan: JsonObject, action: (JsonObject) -> Unit) {
        (plan["days"] as? JsonArray)?.forEach { day ->
            ((day as? JsonObject)?.get("exercises") as? JsonArray)?.forEach { element ->
                val text = ((element as? JsonObject)?.get("prescriptionJson") as? JsonPrimitive)?.content
                val prescription = text?.let { runCatching { json.parseToJsonElement(it) as? JsonObject }.getOrNull() }
                if (prescription != null) action(prescription)
            }
        }
    }

    private fun requireV34ShapesAbsent(root: JsonObject) {
        fun checkSlot(element: JsonElement) {
            val slot = element as? JsonObject ?: return
            val text = (slot["ruleJson"] as? JsonPrimitive)?.content ?: return
            val rule = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return
            if (rule["loadSource"] != null && rule["loadSource"] != JsonNull) {
                throw BackupError.Inconsistent("load source requires schema v34")
            }
        }
        fun checkDay(element: JsonElement) { ((element as? JsonObject)?.get("exercises") as? JsonArray)?.forEach(::checkSlot) }
        (root["plans"] as? JsonArray)?.forEach { ((it as? JsonObject)?.get("days") as? JsonArray)?.forEach(::checkDay) }
        (root["program"] as? JsonArray)?.forEach(::checkDay)
    }

    private fun requireV32ShapesAbsent(root: JsonObject) {
        (root["plans"] as? JsonArray)?.forEach { element ->
            val text = ((element as? JsonObject)?.get("recipeJson") as? JsonPrimitive)?.content ?: return@forEach
            val recipe = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return@forEach
            if ((recipe["v"] as? JsonPrimitive)?.intOrNull == 2 &&
                ((recipe["branch"] as? JsonPrimitive)?.content == "SPRINT" ||
                    ((recipe["both"] as? JsonObject)?.get("sprint") as? JsonPrimitive)?.booleanOrNull == true)) {
                throw BackupError.Inconsistent("sprint recipe requires schema v32")
            }
        }
    }

    private fun requireV31ShapesAbsent(root: JsonObject) {
        fun payload(fields: JsonObject, key: String): JsonObject? =
            (fields[key] as? JsonPrimitive)?.content?.let { text ->
                runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
            }
        fun checkDay(element: JsonElement) {
            val day = element as? JsonObject ?: return
            val rule = payload(day, "cardioRuleJson") ?: return
            if (rule["ladderLevel"] != null && rule["ladderLevel"] != JsonNull &&
                ((rule["credits"] as? JsonPrimitive)?.intOrNull?.let { it > 0 } == true ||
                    (rule["ladderCounted"] as? JsonArray)?.isNotEmpty() == true ||
                    (rule["ladderRaised"] != null && rule["ladderRaised"] != JsonNull))) {
                throw BackupError.Inconsistent("credited or dated ladder rule requires schema v31")
            }
        }
        (root["plans"] as? JsonArray)?.forEach { element ->
            val plan = element as? JsonObject ?: return@forEach
            val recipe = payload(plan, "recipeJson")
            if (recipe != null && (recipe["v"] as? JsonPrimitive)?.intOrNull == 2 &&
                (recipe["branch"] as? JsonPrimitive)?.content in listOf("RUN", "BOTH")) {
                throw BackupError.Inconsistent("Run and Both recipe requires schema v31")
            }
            val goal = payload(plan, "goalJson")
            if (goal != null && (goal["type"] as? JsonPrimitive)?.content == "timed" &&
                (goal["underSeconds"] == null || goal["underSeconds"] == JsonNull)) {
                throw BackupError.Inconsistent("timed goal without a time requires schema v31")
            }
            (plan["days"] as? JsonArray)?.forEach(::checkDay)
        }
        (root["program"] as? JsonArray)?.forEach(::checkDay)
    }

    /**
     * Decodes and checks the version's program shape with the shared decoder.
     * v1–v7 ignore stray `plans` and live-log `planId` as unknown fields, while
     * v8 and later reject a non-empty legacy `program`.
     */
    private fun decodeCurrent(obj: JsonObject, version: Int): BackupDocument {
        if (version < 9) requireLegacyRecipe(obj)
        val shaped = if (version < 8) {
            JsonObject(obj.toMutableMap().apply {
                remove("plans")
                val logs = get("liveLogs") as? JsonArray
                if (logs != null) {
                    put("liveLogs", JsonArray(logs.map { if (it is JsonObject) JsonObject(it - "planId") else it }))
                }
            })
        } else {
            JsonObject(obj.toMutableMap().apply {
                if (version == 8) {
                    val plans = get("plans") as? JsonArray
                    if (plans != null) {
                        put("plans", JsonArray(plans.map {
                            if (it is JsonObject) JsonObject(it - "recipeJson" - "suggestedDay") else it
                        }))
                    }
                } else {
                    val settings = get("settings") as? JsonObject
                    if (settings != null) {
                        put("settings", JsonObject(settings - LEGACY_RECIPE_FIELDS.toSet() - "suggestedDay"))
                    }
                }
            })
        }
        // Future fields stay unknown in old versions, even when they have the wrong type.
        val withTests = if (version < 35) {
            JsonObject(shaped - "testResults")
        } else shaped
        val withGoals = if (version < 25) {
            val plans = withTests["plans"] as? JsonArray
            if (plans == null) withTests else JsonObject(withTests + ("plans" to JsonArray(
                plans.map { if (it is JsonObject) JsonObject(it - "goalJson") else it },
            )))
        } else withTests
        val withCardioNotes = if (version < 22) {
            val sessions = withGoals["cardioSessions"] as? JsonArray
            if (sessions == null) withGoals else JsonObject(withGoals + ("cardioSessions" to JsonArray(
                sessions.map { if (it is JsonObject) JsonObject(it - "note") else it },
            )))
        } else withGoals
        val withMembership = if (version < 15) {
            val plans = withCardioNotes["plans"] as? JsonArray
            if (plans == null) withCardioNotes else JsonObject(withCardioNotes + ("plans" to JsonArray(
                plans.map { if (it is JsonObject) JsonObject(it - "onToday") else it },
            )))
        } else withCardioNotes
        val withDayFields = if (version < 11) withoutFutureDayFields(withMembership, version) else withMembership
        val withRunFields = if (version < 13) withoutRunFields(withDayFields) else withDayFields
        val withSlotAndNoteFields = if (version < 14) withoutSlotAndNoteFields(withRunFields) else withRunFields
        val versioned = if (version < 12) {
            val sessions = withSlotAndNoteFields["cardioSessions"] as? JsonArray
            if (sessions == null) withSlotAndNoteFields else JsonObject(withSlotAndNoteFields + ("cardioSessions" to JsonArray(
                sessions.map { if (it is JsonObject) JsonObject(it - "activity" - "sets") else it },
            )))
        } else withSlotAndNoteFields
        val withDistanceUnit = if (version < 19) {
            val settings = versioned["settings"] as? JsonObject
            if (settings == null) versioned else JsonObject(versioned + ("settings" to JsonObject(settings - "distanceUnit")))
        } else versioned
        val document = try {
            json.decodeFromJsonElement(BackupDocument.serializer(), withVersionedBodyweights(withVersionedSlotFields(withVersionedCardioProgress(withVersion27Fields(withDistanceUnit, version), version), version), version))
        } catch (e: SerializationException) {
            throw BackupError.Malformed("does not match schema v$CURRENT_SCHEMA_VERSION", e)
        }
        if (version >= 8 && document.program.isNotEmpty()) {
            throw BackupError.Malformed("program must be empty in schema v$version")
        }
        return document
    }

    private fun withVersion27Fields(root: JsonObject, version: Int): JsonObject {
        if (version >= 27) return root
        fun mapRows(value: JsonElement?, transform: (JsonObject) -> JsonObject): JsonElement? =
            (value as? JsonArray)?.let { rows -> JsonArray(rows.map { if (it is JsonObject) transform(it) else it }) } ?: value
        fun stripDays(value: JsonElement?): JsonElement? = mapRows(value) { day ->
            JsonObject((day - "cardioRuleJson").toMutableMap().apply {
                mapRows(get("exercises")) { JsonObject(it - setOf("ruleJson", "partnerRuleJson")) }?.let { put("exercises", it) }
            })
        }
        return JsonObject(root.toMutableMap().apply {
            (get("settings") as? JsonObject)?.let { put("settings", JsonObject(it - "effortScale")) }
            stripDays(get("program"))?.let { put("program", it) }
            mapRows(get("runs")) { JsonObject(it - "draft") }?.let { put("runs", it) }
            mapRows(get("plans")) { plan ->
                JsonObject((plan - setOf("settingsJson", "autoApply", "lightCycleRemaining", "deloadEveryCycles", "cyclesCompleted"))
                    .toMutableMap().apply { stripDays(get("days"))?.let { put("days", it) } })
            }?.let { put("plans", it) }
            mapRows(get("sessions")) { session ->
                JsonObject((session - "roughDay").toMutableMap().apply {
                    mapRows(get("sets")) { JsonObject(it - "rir") }?.let { put("sets", it) }
                })
            }?.let { put("sessions", it) }
            mapRows(get("cardioSessions")) { session ->
                JsonObject((session - setOf("effort", "increaseApplied")).toMutableMap().apply {
                    mapRows(get("sets")) {
                        JsonObject(it - setOf("metresAtEnd", "secondsAtEnd", "readingSource", "centis", "timingMethod", "startProtocol"))
                    }?.let { put("sets", it) }
                })
            }?.let { put("cardioSessions", it) }
        })
    }

    private fun withVersionedCardioProgress(root: JsonObject, version: Int): JsonObject {
        if (version >= 20) return root
        val dayFields = setOf("cardioWorkingJson", "cardioKeepToPlan", "cardioProgressBy", "cardioIncreasePercent")
        fun stripDays(value: JsonElement?): JsonElement? = (value as? JsonArray)?.let { days ->
            JsonArray(days.map { if (it is JsonObject) JsonObject(it - dayFields) else it })
        } ?: value
        return JsonObject(root.toMutableMap().apply {
            stripDays(get("program"))?.let { put("program", it) }
            (get("plans") as? JsonArray)?.let { plans ->
                put("plans", JsonArray(plans.map { plan ->
                    if (plan !is JsonObject) plan else {
                        val stripped = plan - "offerStrengthIncreases" - "offerCardioIncreases"
                        val days = stripDays(plan["days"])
                        JsonObject(if (days == null) stripped else stripped + ("days" to days))
                    }
                }))
            }
        })
    }

    private fun withVersionedBodyweights(root: JsonObject, version: Int): JsonObject {
        if (version >= 17) return root
        return JsonObject(root.toMutableMap().apply {
            (get("settings") as? JsonObject)?.let { put("settings", JsonObject(it - "bodyweightLbPrecise")) }
            (get("sessions") as? JsonArray)?.let { sessions ->
                put("sessions", JsonArray(sessions.map {
                    if (it is JsonObject) JsonObject(it - "bodyweightLbPrecise") else it
                }))
            }
        })
    }

    private fun withVersionedSlotFields(root: JsonObject, version: Int): JsonObject {
        val ignoredFields = buildSet {
            add(if (version >= 16) "isMain" else "structure")
            if (version < 18) add("parkedLogsJson")
            if (version < 26) add("noteUpdatedAt")
        }
        fun stripDays(value: JsonElement?): JsonElement? = (value as? JsonArray)?.let { days ->
            JsonArray(days.map { day ->
                if (day !is JsonObject) day else {
                    val exercises = day["exercises"] as? JsonArray
                    if (exercises == null) day else JsonObject(day + ("exercises" to JsonArray(exercises.map {
                        if (it is JsonObject) {
                            JsonObject(it - ignoredFields)
                        } else it
                    })))
                }
            })
        } ?: value
        return JsonObject(root.toMutableMap().apply {
            stripDays(get("program"))?.let { put("program", it) }
            (get("plans") as? JsonArray)?.let { plans ->
                put("plans", JsonArray(plans.map { plan ->
                    if (plan !is JsonObject) plan else {
                        val days = stripDays(plan["days"])
                        if (days == null) plan else JsonObject(plan + ("days" to days))
                    }
                }))
            }
            if (version < 26) {
                (get("runs") as? JsonArray)?.let { runs ->
                    put("runs", JsonArray(runs.map { run ->
                        if (run !is JsonObject) run else {
                            val tracks = run["tracks"] as? JsonArray
                            if (tracks == null) run else JsonObject(run + ("tracks" to JsonArray(tracks.map {
                                if (it is JsonObject) JsonObject(it - "note") else it
                            })))
                        }
                    }))
                }
            }
        })
    }

    private fun withoutSlotAndNoteFields(root: JsonObject): JsonObject {
        fun stripDays(value: JsonElement?): JsonElement? = (value as? JsonArray)?.let { days ->
            JsonArray(days.map { day ->
                if (day !is JsonObject) day else {
                    val exercises = day["exercises"] as? JsonArray
                    if (exercises == null) day else JsonObject(day + ("exercises" to JsonArray(exercises.map {
                        if (it is JsonObject) JsonObject(it - "keepToPlan") else it
                    })))
                }
            })
        } ?: value
        return JsonObject(root.toMutableMap().apply {
            stripDays(get("program"))?.let { put("program", it) }
            (get("plans") as? JsonArray)?.let { plans ->
                put("plans", JsonArray(plans.map { plan ->
                    if (plan !is JsonObject) plan else {
                        val days = stripDays(plan["days"])
                        if (days == null) plan else JsonObject(plan + ("days" to days))
                    }
                }))
            }
            (get("sessions") as? JsonArray)?.let { sessions ->
                put("sessions", JsonArray(sessions.map { if (it is JsonObject) JsonObject(it - "note") else it }))
            }
        })
    }

    private fun withoutRunFields(root: JsonObject): JsonObject {
        fun stripDays(value: JsonElement?): JsonElement? = (value as? JsonArray)?.let { days ->
            JsonArray(days.map { if (it is JsonObject) JsonObject(it - "nextRunId" - "closedAt") else it })
        } ?: value
        return JsonObject(root.toMutableMap().apply {
            remove("runs")
            stripDays(get("program"))?.let { put("program", it) }
            (get("plans") as? JsonArray)?.let { plans ->
                put("plans", JsonArray(plans.map { plan ->
                    if (plan !is JsonObject) plan else {
                        val days = stripDays(plan["days"])
                        if (days == null) plan else JsonObject(plan + ("days" to days))
                    }
                }))
            }
            (get("sessions") as? JsonArray)?.let { sessions ->
                put("sessions", JsonArray(sessions.map { session ->
                    if (session !is JsonObject) session else {
                        val row = JsonObject(session - "runId" - "plannedJson")
                        val sets = row["sets"] as? JsonArray
                        if (sets == null) row else JsonObject(row + ("sets" to JsonArray(sets.map {
                            if (it is JsonObject) JsonObject(it - "trackPosition" - "plannedIndex") else it
                        })))
                    }
                }))
            }
        })
    }

    private fun withoutFutureDayFields(root: JsonObject, version: Int): JsonObject {
        fun stripDays(value: JsonElement?): JsonElement? =
            (value as? JsonArray)?.let { dayRows ->
                JsonArray(dayRows.map { day ->
                    if (day !is JsonObject) day else {
                        val currentDay = JsonObject(day - "cardioBlockJson")
                        val exercises = currentDay["exercises"] as? JsonArray
                        if (version >= 10 || exercises == null) currentDay else {
                            JsonObject(currentDay + ("exercises" to JsonArray(exercises.map {
                                if (it is JsonObject) JsonObject(it - "prescriptionJson") else it
                            })))
                        }
                    }
                })
            } ?: value
        return JsonObject(root.toMutableMap().apply {
            stripDays(get("program"))?.let { put("program", it) }
            val plans = get("plans") as? JsonArray
            if (plans != null) put("plans", JsonArray(plans.map { plan ->
                if (plan !is JsonObject) plan else {
                    val planDays = stripDays(plan["days"])
                    if (planDays == null) plan else JsonObject(plan + ("days" to planDays))
                }
            }))
        })
    }

    /** Pre-v9 recipe fields were required; null defaults must not hide truncation. */
    private fun requireLegacyRecipe(obj: JsonObject) {
        val settings = obj["settings"] as? JsonObject ?: return
        LEGACY_RECIPE_FIELDS.forEach { field ->
            val value = settings[field]
            if (value == null || value == JsonNull) {
                throw BackupError.Malformed("settings $field is required before schema v9")
            }
        }
    }

    /**
     * Pre-v5, a session's bodyweight was a REQUIRED number. The current
     * decoder would quietly default an absent field to null, which for a
     * legacy document means accepting truncation as data — so absence (or an
     * explicit JSON null) in a v1-v4 document stays what it always was there:
     * malformed.
     */
    private fun requireLegacySessionBodyweights(obj: JsonObject): JsonObject {
        val sessions = obj["sessions"] as? JsonArray ?: return obj
        sessions.forEachIndexed { i, el ->
            val bw = (el as? JsonObject)?.get("bodyweightLb")
            if (bw !is JsonPrimitive || bw.intOrNull == null) {
                throw BackupError.Malformed("session[$i] bodyweightLb is required before schema v5")
            }
        }
        return obj
    }

    /**
     * Pre-v5, a session's bodyweight was a required number and CSV-imported
     * history was written as 0 — the value that made those documents
     * unrestorable. 0 was never a real bodyweight, so it can only have meant
     * "none recorded", which v5 spells null.
     */
    private fun withLegacyUnknownBodyweight(doc: BackupDocument): BackupDocument =
        doc.copy(
            sessions = doc.sessions.map { if (it.bodyweightLb == 0) it.copy(bodyweightLb = null) else it },
        )

    /**
     * Semantic checks the type system can't express. These reject a file that
     * would decode but then break the app: an out-of-range or impossible value, a
     * custom exercise the catalog couldn't ingest, a program slot pointing at a
     * non-existent exercise, a duplicate primary key that would abort the restore
     * transaction with a raw SQLite error, a self-contradictory pointer/log, or —
     * critically — an embedded `setsJson`/`cardioJson`/`recipeJson` payload the app's own
     * codecs can't read (those strings go into Room verbatim and are decoded on
     * every program/log read, so a poisoned one would crash every collect).
     *
     * Session-set exercise ids are intentionally *not* checked against the
     * catalog: history denormalizes the exercise name precisely so a completed
     * workout survives the deletion of its exercise, so a session legitimately may
     * reference an id that no longer resolves.
     */
    private fun validate(doc: BackupDocument) {
        validateSettings(doc.settings, doc.schemaVersion)
        val customIds = validateCustomExercises(doc.customExercises)
        val slotIds = HashSet<Long>()
        if (doc.schemaVersion >= 8) {
            val slotsByPlan = LinkedHashMap<Long, Map<String, Set<Long>>>()
            for (plan in doc.plans) {
                if (plan.id <= 0) throw BackupError.Inconsistent("plan id must be positive: ${plan.id}")
                if (plan.id in slotsByPlan) throw BackupError.Inconsistent("duplicate plan id ${plan.id}")
                if (PlanOrigin.entries.none { it.name == plan.origin }) {
                    throw BackupError.Inconsistent("unknown plan origin '${plan.origin}'")
                }
                slotsByPlan[plan.id] = validateProgram(plan.days, customIds, slotIds, doc.schemaVersion)
                if (doc.schemaVersion >= 11) {
                    plan.days.forEach { day ->
                        day.cardioBlockJson?.let { block ->
                            decodePayload("cardioBlockJson of day '${day.dayId}'") { CardioBlockJson.validate(block) }
                        }
                        if (doc.schemaVersion >= 20) {
                            day.cardioWorkingJson?.let { working ->
                                if (day.cardioBlockJson == null) throw BackupError.Inconsistent("cardio working block requires a plan block")
                                try {
                                    CardioBlockJson.validate(working)
                                } catch (_: IllegalArgumentException) {
                                    throw BackupError.Inconsistent("invalid cardio working block on day '${day.dayId}'")
                                }
                            }
                            if (day.cardioProgressBy != null && ProgressMeasure.entries.none { it.name == day.cardioProgressBy }) {
                                throw BackupError.Inconsistent("unknown cardio progress measure '${day.cardioProgressBy}'")
                            }
                            if (day.cardioIncreasePercent != null &&
                                day.cardioIncreasePercent !in CardioMeasures.MIN_PERCENT..CardioMeasures.MAX_PERCENT
                            ) throw BackupError.Inconsistent("cardio increase must be 1..25 on day '${day.dayId}'")
                        }
                    }
                }
                if (doc.schemaVersion >= 10) {
                    plan.days.flatMap { it.exercises }.forEach { ex ->
                        ex.prescriptionJson?.let { prescription ->
                            decodePayload("prescriptionJson of slot ${ex.id}") { PrescriptionJson.validate(prescription) }
                            if (ex.targetSets !in 1..99) {
                                throw BackupError.Inconsistent("prescribed targetSets must be 1..99 on slot ${ex.id}")
                            }
                        }
                    }
                }
                if (doc.schemaVersion >= 25) {
                    plan.goalJson?.let { goal ->
                        try {
                            PlanGoalJson.validate(goal)
                        } catch (_: IllegalArgumentException) {
                            throw BackupError.Inconsistent("invalid goalJson of plan ${plan.id}")
                        }
                    }
                }
                if (doc.schemaVersion >= 35) {
                    plan.testGoalJson?.let { goal ->
                        try {
                            TestGoalJson.validate(goal)
                        } catch (_: IllegalArgumentException) {
                            throw BackupError.Inconsistent("invalid testGoalJson of plan ${plan.id}")
                        }
                    }
                }
                if (doc.schemaVersion >= 9) {
                    plan.recipeJson?.let { recipe ->
                        if (doc.schemaVersion < 28 && SetupRecipeJson.isV2(recipe)) {
                            throw BackupError.Inconsistent("recipe v2 of plan ${plan.id} requires schema v28")
                        }
                        decodePayload("recipeJson of plan ${plan.id}") { PlanRecipeJson.validate(recipe) }
                    }
                    validateSuggestedDay(plan.suggestedDay, plan.days)
                }
            }
            val preferredId = preferredPlan(doc.plans.mapIndexed { position, plan ->
                PlanEntity(plan.id, plan.name, plan.origin, position, plan.createdAt, plan.archived)
            }, doc.settings.selectedPlanId)?.id
            val selectedPlan = doc.plans.firstOrNull { it.id == preferredId }
            if (doc.schemaVersion == 8) {
                validateSuggestedDay(doc.settings.suggestedDay, selectedPlan?.days.orEmpty())
            }
            for ((planId, logs) in doc.liveLogs.groupBy { it.planId }) {
                if (planId == null) throw BackupError.Inconsistent("live log planId is required in schema v${doc.schemaVersion}")
                val slotsByDay = slotsByPlan[planId]
                    ?: throw BackupError.Inconsistent("live log references unknown plan $planId")
                validateLiveLogs(logs, slotsByDay)
            }
        } else {
            val slotsByDay = validateProgram(doc.program, customIds, slotIds, doc.schemaVersion)
            validateSuggestedDay(doc.settings.suggestedDay, doc.program)
            validateLiveLogs(doc.liveLogs, slotsByDay)
        }
        if (doc.schemaVersion >= 27) validateVersion27(doc)
        validateSessions(doc.sessions)
        validateCardioSessions(doc.cardioSessions)
        if (doc.schemaVersion >= 12) validateCardioSets(doc.cardioSessions, doc.schemaVersion)
        if (doc.schemaVersion >= 13) validateRuns(doc)
        validateSides(doc)
        validateTestResults(doc.testResults)
    }

    private fun validateTestResults(results: List<TestResultBackup>) {
        val ids = HashSet<Long>()
        for (result in results) {
            if (result.id <= 0 || !ids.add(result.id)) {
                throw BackupError.Inconsistent("invalid or duplicate test result id ${result.id}")
            }
            if (TestStop.entries.none { it.name == result.stop }) {
                throw BackupError.Inconsistent("unknown test stop '${result.stop}' on result ${result.id}")
            }
            if ((result.count == null) == (result.seconds == null)) {
                throw BackupError.Inconsistent("test result ${result.id} needs exactly one number")
            }
            if ((result.count != null && result.count < 0) || (result.seconds != null && result.seconds < 0)) {
                throw BackupError.Inconsistent("negative number on test result ${result.id}")
            }
            val ref = runCatching { TestRef(result.eventId, result.eventVersion, result.windowSeconds) }.getOrElse {
                throw BackupError.Inconsistent("invalid identity of test result ${result.id}")
            }
            if (runCatching { TestEventJson.validateSnapshot(result.rulesJson, ref, result.exerciseId) }.isFailure) {
                throw BackupError.Inconsistent("invalid or mismatched rulesJson of test result ${result.id}")
            }
        }
    }

    private fun validateVersion27(doc: BackupDocument) {
        fun checkValue(what: String, check: () -> Unit) {
            try {
                check()
            } catch (_: IllegalArgumentException) {
                throw BackupError.Inconsistent("invalid $what")
            }
        }
        fun checkRir(what: String, values: List<Int?>) {
            checkValue("rir in $what") {
                require(values.all { it == null || it in 0..EffortScale.MAX_REPS_LEFT })
            }
        }
        fun checkSets(what: String, payload: String, malformed: Boolean = false) {
            val sets = decodePayload(what, malformed = malformed) { SetJson.decodeSets(payload) }
            checkRir(what, sets.map { it.rir })
        }
        checkValue("effortScale in settings") { EffortScale.valueOf(doc.settings.effortScale) }
        for (plan in doc.plans) {
            if (doc.schemaVersion < 28 && plan.settingsJson?.let(PlanSettingsJson::hasPlanFacts) == true) {
                throw BackupError.Inconsistent("settingsJson equipment and goals of plan ${plan.id} require schema v28")
            }
            if (doc.schemaVersion < 29 && plan.settingsJson?.let(PlanSettingsJson::hasLegacyMains) == true) {
                throw BackupError.Inconsistent("settingsJson legacyMains of plan ${plan.id} requires schema v29")
            }
            checkValue("settingsJson of plan ${plan.id}") { plan.settingsJson?.let(PlanSettingsJson::validate) }
            checkValue("progression state of plan ${plan.id}") {
                require(plan.lightCycleRemaining in 0..99)
                require(plan.deloadEveryCycles == null || plan.deloadEveryCycles in 4..8)
                require(plan.cyclesCompleted in 0..100_000)
            }
        }
        for (day in doc.plans.flatMap { it.days } + doc.program) {
            checkValue("cardioRuleJson of day '${day.dayId}'") { day.cardioRuleJson?.let(CardioRuleJson::validate) }
            for (slot in day.exercises) {
                checkValue("ruleJson of slot ${slot.id}") { slot.ruleJson?.let(SlotRuleJson::validate) }
                checkValue("partnerRuleJson of slot ${slot.id}") {
                    slot.partnerRuleJson?.let { require(slot.supersetExerciseId != null); SlotRuleJson.validate(it) }
                }
                slot.parkedLogsJson?.let { parked ->
                    ParkedLogsJson.decode(parked).forEach { track ->
                        checkSets("parked setsJson of slot ${slot.id}", track.setsJson)
                    }
                }
            }
        }
        for (log in doc.liveLogs) {
            checkSets("setsJson of slot ${log.programExerciseId} in day '${log.dayId}'", log.setsJson)
        }
        for (run in doc.runs) for (track in run.tracks) {
            checkSets("plannedJson of run track ${track.id}", track.plannedJson, malformed = true)
            decodePayload("openingJson of run track ${track.id}", malformed = true) { track.openingJson?.let(OpeningJson::validate) }
            checkSets("setsJson of run track ${track.id}", track.setsJson, malformed = true)
        }
        for (session in doc.sessions) {
            checkRir("session ${session.id}", session.sets.map { it.rir })
            session.plannedJson?.let { planned ->
                val tracks = decodePayload("plannedJson of session ${session.id}") { SessionPlanJson.decode(planned) }
                checkRir("plannedJson of session ${session.id}", tracks.flatMap { it.sets }.map { it.rir })
            }
        }
        for (session in doc.cardioSessions) {
            checkValue("route of cardio session ${session.id}") {
                session.route?.let { require(CardioRouteJson.decode(it) != null) }
            }
            checkValue("effort of cardio session ${session.id}") { session.effort?.let(CardioEffort::valueOf) }
            for (set in session.sets) {
                checkValue("cardio set ${set.id} in session ${session.id}") {
                    require(set.metresAtEnd == null || set.metresAtEnd >= 0)
                    require(set.secondsAtEnd == null || set.secondsAtEnd >= 0)
                    set.readingSource?.let(ReadingSource::valueOf)
                    CardioTiming.of(set.centis, set.timingMethod, set.startProtocol)
                }
            }
        }
    }

    private fun validateRuns(doc: BackupDocument) {
        val days = doc.plans.flatMap { plan -> plan.days.map { (plan.id to it.dayId) to it } }
        val identities = HashSet<String>()
        for ((_, day) in days) {
            if (day.nextRunId.isNotBlank() && !identities.add(day.nextRunId)) {
                throw BackupError.Inconsistent("duplicate nextRunId on day '${day.dayId}'")
            }
        }
        if (doc.runs.size > 1) throw BackupError.Inconsistent("at most one workout run may be open")
        val trackIds = HashSet<Long>()
        for (run in doc.runs) {
            val day = days.firstOrNull { it.first == (run.planId to run.dayId) }?.second
            if (run.id.isBlank() || day == null || day.nextRunId != run.id) {
                throw BackupError.Inconsistent("run '${run.id}' must match its day's nextRunId")
            }
            val trackKeys = HashSet<Triple<Long?, String, String>>()
            for (track in run.tracks) {
                if (!trackIds.add(track.id)) {
                    throw BackupError.Inconsistent("duplicate run-track id ${track.id}")
                }
                if (!trackKeys.add(Triple(track.programExerciseId, track.slot, track.exerciseId))) {
                    throw BackupError.Inconsistent("duplicate track key in run '${run.id}'")
                }
                if (track.slot != Slot.MAIN && track.slot != Slot.SS) {
                    throw BackupError.Inconsistent("unknown run-track slot '${track.slot}'")
                }
                decodePayload("plannedJson of run track ${track.id}", malformed = true) { SetJson.decodeSets(track.plannedJson) }
                decodePayload("setsJson of run track ${track.id}", malformed = true) { SetJson.decodeSets(track.setsJson) }
            }
            if (run.draft && run.tracks.any { SetJson.decodeSets(it.setsJson).any { row -> row.done } }) {
                throw BackupError.Inconsistent("a draft run cannot hold done sets")
            }
        }
        val sessionRunIds = HashSet<String>()
        for (session in doc.sessions) {
            val runId = session.runId ?: continue
            if (runId.isBlank() || !sessionRunIds.add(runId)) {
                throw BackupError.Inconsistent("blank or duplicate session runId '$runId'")
            }
            if (runId in identities) {
                throw BackupError.Inconsistent("session runId '$runId' is a day's nextRunId")
            }
        }
    }

    /** Only v33 carries sides, and each row's values must be their weaker side (#644). */
    private fun validateSides(doc: BackupDocument) {
        fun check(what: String, set: LoggedSet) {
            val sides = set.sides ?: return
            if (doc.schemaVersion < 33) throw BackupError.Inconsistent("each-side results in $what require schema v33")
            if (!sides.valid || !set.sidesAgree) throw BackupError.Inconsistent("$what does not match its sides")
        }
        fun checkPayload(what: String, payload: String, malformed: Boolean = false) =
            decodePayload(what, malformed) { SetJson.decodeSets(payload) }.forEach { check(what, it) }
        for (session in doc.sessions) {
            for (set in session.sets) {
                check("set ${set.id} in session ${session.id}",
                    LoggedSet(set.weightLb, set.reps, SetKind.WORK, set.done, set.seconds, sides = set.sides?.toDomain()))
            }
            // Older plans restore verbatim; v27 first validates their structure.
            if (doc.schemaVersion >= 27) session.plannedJson?.let { planned ->
                decodePayload("plannedJson of session ${session.id}") { SessionPlanJson.decode(planned) }
                    .flatMap { it.sets + it.offer?.beforeSets.orEmpty() + it.offer?.afterSets.orEmpty() }
                    .forEach { check("plannedJson of session ${session.id}", it.toDomain()) }
            }
        }
        for (log in doc.liveLogs) checkPayload("setsJson of slot ${log.programExerciseId} in day '${log.dayId}'", log.setsJson)
        for (run in doc.runs) for (track in run.tracks) {
            checkPayload("plannedJson of run track ${track.id}", track.plannedJson, malformed = true)
            checkPayload("setsJson of run track ${track.id}", track.setsJson, malformed = true)
        }
        for (day in doc.plans.flatMap { it.days } + doc.program) for (slot in day.exercises) {
            slot.parkedLogsJson?.let { parked ->
                decodePayload("parkedLogsJson of slot ${slot.id}") { ParkedLogsJson.decode(parked) }
                    .forEach { checkPayload("parked setsJson of slot ${slot.id}", it.setsJson) }
            }
        }
    }

    private fun validateSuggestedDay(suggestedDay: String?, days: List<ProgramDayBackup>) {
        suggestedDay?.let { suggested ->
            if (days.none { it.dayId == suggested }) {
                throw BackupError.Inconsistent("suggestedDay '$suggested' is not a day in this backup")
            }
        }
    }

    private fun validateSettings(settings: SettingsBackup, version: Int) {
        if (version < 30 && (settings.bodyweightLb == null || settings.age == null)) {
            throw BackupError.Inconsistent("bodyweightLb and age are required before schema v30")
        }
        if (settings.distanceUnit != null && settings.distanceUnit !in listOf("MI", "KM")) {
            throw BackupError.Inconsistent("unknown distance unit '${settings.distanceUnit}'")
        }
        if (settings.daysPerWeek != null && settings.daysPerWeek !in 2..6) {
            throw BackupError.Inconsistent("daysPerWeek out of range: ${settings.daysPerWeek}")
        }
        if (settings.bodyweightLb != null && settings.bodyweightLb <= 0) {
            throw BackupError.Inconsistent("bodyweightLb must be positive: ${settings.bodyweightLb}")
        }
        validatePreciseBodyweight(settings.bodyweightLbPrecise)
        if (settings.age != null && settings.age < 0) throw BackupError.Inconsistent("age must not be negative: ${settings.age}")
        settings.restOverrides().forEach { (category, seconds) ->
            if (seconds !in 0..RestPolicy.MAX_REST_SECONDS) {
                throw BackupError.Inconsistent("rest override for $category out of range: $seconds")
            }
        }
    }

    private fun validateCustomExercises(customs: List<CustomExerciseBackup>): Set<String> {
        val codeIds = ExerciseLibrary.entries.mapTo(HashSet()) { it.id }
        val customIds = HashSet<String>()
        for (c in customs) {
            if (!c.id.startsWith(ExerciseCatalog.CUSTOM_ID_PREFIX)) {
                throw BackupError.InvalidCustomExercise(
                    "id '${c.id}' lacks the '${ExerciseCatalog.CUSTOM_ID_PREFIX}' prefix",
                )
            }
            if (c.id in codeIds) throw BackupError.InvalidCustomExercise("id '${c.id}' collides with a catalog id")
            if (!customIds.add(c.id)) throw BackupError.InvalidCustomExercise("duplicate id '${c.id}'")
            if (MovementPattern.entries.none { it.name == c.pattern }) {
                throw BackupError.InvalidCustomExercise("unknown pattern '${c.pattern}' on '${c.id}'")
            }
            c.equipmentCsv.split(",").filter { it.isNotBlank() }.forEach { token ->
                if (Equipment.entries.none { it.name == token }) {
                    throw BackupError.InvalidCustomExercise("unknown equipment '$token' on '${c.id}'")
                }
            }
            if (c.goalStartLb < 0) {
                throw BackupError.Inconsistent("negative goalStartLb on '${c.id}': ${c.goalStartLb}")
            }
            if (TrackingType.entries.none { it.name == c.tracking }) {
                throw BackupError.InvalidCustomExercise("unknown tracking '${c.tracking}' on '${c.id}'")
            }
            if ((c.targetReps ?: 0) < 0 || (c.targetSeconds ?: 0) < 0) {
                throw BackupError.Inconsistent("negative rep/time target on '${c.id}'")
            }
        }
        return customIds
    }

    /** Returns each day's set of slot ids for the live-log checks. */
    private fun validateProgram(
        program: List<ProgramDayBackup>,
        customIds: Set<String>,
        slotIds: MutableSet<Long>,
        version: Int,
    ): Map<String, Set<Long>> {
        val resolvable = ExerciseLibrary.entries.mapTo(HashSet()) { it.id } + customIds
        val dayIds = HashSet<String>()
        for (day in program) {
            if (!dayIds.add(day.dayId)) throw BackupError.Inconsistent("duplicate day id '${day.dayId}'")
            if (day.kind == "REST" && (version < 24 || day.exercises.isNotEmpty() ||
                    day.cardioJson != null || day.cardioBlockJson != null)) {
                throw BackupError.Inconsistent("Rest entries require schema v24 and no exercises or cardio")
            }
            if (day.kind != "STRENGTH" && day.kind != "CARDIO" && day.kind != "REST") {
                throw BackupError.Inconsistent("unknown program day kind '${day.kind}'")
            }
            decodePayload("cardioJson of day '${day.dayId}'") { CardioDto.decode(day.cardioJson) }
            for (ex in day.exercises) {
                if (!slotIds.add(ex.id)) throw BackupError.Inconsistent("duplicate program exercise id ${ex.id}")
                if (ex.exerciseId !in resolvable) throw BackupError.DanglingExerciseReference(ex.exerciseId)
                val ss = ex.supersetExerciseId
                if (ss != null && ss !in resolvable) throw BackupError.DanglingExerciseReference(ss)
                if (ex.targetSets < 1) {
                    throw BackupError.Inconsistent("targetSets must be at least 1 on slot ${ex.id}: ${ex.targetSets}")
                }
                ex.parkedLogsJson?.let { parked ->
                    decodePayload("parkedLogsJson of slot ${ex.id}") {
                        ParkedLogsJson.decode(parked).forEach { SetJson.decodeSets(it.setsJson) }
                    }
                }
            }
        }
        return program.associate { d -> d.dayId to d.exercises.mapTo(HashSet()) { it.id } }
    }

    private fun validateLiveLogs(logs: List<LiveLogBackup>, slotsByDay: Map<String, Set<Long>>) {
        val logKeys = HashSet<Triple<String, Long, String>>()
        for (log in logs) {
            val slots = slotsByDay[log.dayId]
                ?: throw BackupError.Inconsistent("live log references unknown day '${log.dayId}'")
            if (log.programExerciseId !in slots) {
                throw BackupError.Inconsistent(
                    "live log references unknown slot ${log.programExerciseId} in day '${log.dayId}'",
                )
            }
            if (log.slot != Slot.MAIN && log.slot != Slot.SS) {
                throw BackupError.Inconsistent("unknown live-log slot kind '${log.slot}'")
            }
            if (!logKeys.add(Triple(log.dayId, log.programExerciseId, log.slot))) {
                throw BackupError.Inconsistent(
                    "duplicate live log for (${log.dayId}, ${log.programExerciseId}, ${log.slot})",
                )
            }
            val sets = decodePayload("setsJson of slot ${log.programExerciseId} in day '${log.dayId}'") {
                SetJson.decodeSets(log.setsJson)
            }
            sets.forEach { s ->
                if (s.weightLb < 0 || s.reps < 0 || s.seconds < 0) {
                    throw BackupError.Inconsistent(
                        "negative weight/reps/seconds in live log for slot ${log.programExerciseId} in day '${log.dayId}'",
                    )
                }
            }
        }
    }

    private fun validatePreciseBodyweight(value: Double?) {
        if (value != null && (!value.isFinite() || value <= 0 || value > Int.MAX_VALUE.toDouble() ||
                kotlin.math.abs(value * 10 - Math.round(value * 10)) > 0.000001)) {
            throw BackupError.Inconsistent("bodyweightLbPrecise must be positive tenths of a pound: $value")
        }
    }

    private fun validateSessions(sessions: List<SessionBackup>) {
        val sessionIds = HashSet<Long>()
        val setIds = HashSet<Long>()
        for (s in sessions) {
            if (!sessionIds.add(s.id)) throw BackupError.Inconsistent("duplicate session id ${s.id}")
            // Null is "none recorded" and legitimate; any number that isn't a real
            // bodyweight is not (a legacy 0 has already been mapped to null).
            if (s.bodyweightLb != null && s.bodyweightLb <= 0) {
                throw BackupError.Inconsistent("session ${s.id} bodyweightLb must be positive: ${s.bodyweightLb}")
            }
            validatePreciseBodyweight(s.bodyweightLbPrecise)
            for (set in s.sets) {
                if (!setIds.add(set.id)) throw BackupError.Inconsistent("duplicate session set id ${set.id}")
                if (set.slot != Slot.MAIN && set.slot != Slot.SS) {
                    throw BackupError.Inconsistent("unknown session-set slot kind '${set.slot}' in session ${s.id}")
                }
                if (SetKind.entries.none { it.name == set.kind }) {
                    throw BackupError.Inconsistent("unknown set kind '${set.kind}' on set ${set.id} in session ${s.id}")
                }
                if (set.weightLb < 0 || set.reps < 0 || set.setIndex < 0 || set.seconds < 0) {
                    throw BackupError.Inconsistent("negative weight/reps/setIndex/seconds on set ${set.id} in session ${s.id}")
                }
            }
        }
    }

    private fun validateCardioSessions(sessions: List<CardioSessionBackup>) {
        val ids = HashSet<Long>()
        sessions.forEachIndexed { index, session ->
            if (!ids.add(session.id)) {
                throw BackupError.Inconsistent("duplicate cardio session id ${session.id}")
            }
            if (session.completedAt <= session.startedAt) {
                throw BackupError.Inconsistent("cardio session[$index] completedAt must be after startedAt")
            }
            if (session.seconds !in 0..86_400) {
                throw BackupError.Inconsistent("cardio session[$index] seconds out of range: ${session.seconds}")
            }
            if (session.label.isBlank()) {
                throw BackupError.Inconsistent("cardio session[$index] label must not be blank")
            }
            if (session.label.length > 80) {
                throw BackupError.Inconsistent("cardio session[$index] label is longer than 80 characters")
            }
            if (session.stepsCompleted < 0) {
                throw BackupError.Inconsistent("cardio session[$index] stepsCompleted must not be negative")
            }
        }
    }

    private fun validateCardioSets(sessions: List<CardioSessionBackup>, version: Int) {
        val ids = HashSet<Long>()
        for (session in sessions) {
            // Room assigns a fresh id to 0 on insert while the set rows keep 0, so a
            // session 0 with sets would restore its sets orphaned. Other ids, negative
            // ones from older files included, are inserted as given and stay linked.
            if (session.id == 0L && session.sets.isNotEmpty()) {
                throw BackupError.Inconsistent("cardio session 0 cannot carry sets")
            }
            if (session.activity != null && CardioActivity.entries.none { it.name == session.activity }) {
                throw BackupError.Inconsistent("unknown cardio activity '${session.activity}' in session ${session.id}")
            }
            session.console?.let { text ->
                decodePayload("console in session ${session.id}") {
                    ConsoleReadoutJson.decode(text).also { console ->
                        session.activity?.let { require(console.allows(CardioActivity.valueOf(it))) }
                    }.validate(session.sets.map { set ->
                        CardioSetResult(CardioBlockJson.decodeSet(set.specJson), CardioSetStatus.valueOf(set.status),
                            set.elapsedSeconds, set.metres, set.distanceSource?.let(DistanceSource::valueOf))
                    })
                }
            }
            for (set in session.sets) {
                if (set.id <= 0 || !ids.add(set.id)) {
                    throw BackupError.Inconsistent("invalid or duplicate cardio set id ${set.id}")
                }
                decodePayload("cardio set ${set.id} in session ${session.id}") {
                    CardioSetResult(
                        spec = CardioBlockJson.decodeSet(set.specJson),
                        status = CardioSetStatus.valueOf(set.status),
                        elapsedSeconds = set.elapsedSeconds,
                        metres = set.metres,
                        distanceSource = set.distanceSource?.let(DistanceSource::valueOf),
                        metresAtEnd = if (version >= 27) set.metresAtEnd else null,
                        secondsAtEnd = if (version >= 27) set.secondsAtEnd else null,
                        readingSource = if (version >= 27) set.readingSource?.let(ReadingSource::valueOf) else null,
                    ).also { row -> session.activity?.let { require(row.allows(CardioActivity.valueOf(it))) } }
                }
            }
        }
    }

    /** Runs one of `:data`'s own payload codecs (SSOT — the exact decoders the app
     *  uses at read time) and converts any failure to the typed error. */
    private fun <T> decodePayload(
        what: String,
        malformed: Boolean = false,
        decode: () -> T,
    ): T =
        try {
            decode()
        } catch (e: Exception) {
            if (malformed) throw BackupError.Malformed("$what: ${e.message}", e)
            throw BackupError.InvalidPayload("$what: ${e.message}", e)
        }

    companion object {
        private val LEGACY_RECIPE_FIELDS = listOf(
            "emphasis", "cardioMode", "cardioPlacement", "fiveKGoal", "daysPerWeek",
            "split", "anchorScheme", "deadliftVariant", "equipment",
        )

        /**
         * 32 MiB. A full backup is normally kilobytes-to-low-megabytes; this cap
         * only exists to bound the transient memory a restore allocates (the file
         * is buffered into a string and then a full object graph) and to refuse a
         * malicious or corrupt file outright. 32 MiB comfortably holds a very
         * dense history — order-of a decade of near-daily logging, ~150k+ session
         * sets — while keeping the one-shot allocation within a modern phone's
         * heap.
         */
        const val DEFAULT_MAX_BYTES: Long = 32L * 1024 * 1024
    }
}
