package cloud.trotter.log.strength.diag

class RecordingDiagLog : DiagLog {
    data class Event(val kind: String, val fields: Map<String, Any?>)
    val events = mutableListOf<Event>()

    override fun log(kind: String, vararg fields: Pair<String, Any?>) {
        events += Event(kind, fields.toMap())
    }
}
