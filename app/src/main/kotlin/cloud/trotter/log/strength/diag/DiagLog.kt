package cloud.trotter.log.strength.diag

fun interface DiagLog {
    fun log(kind: String, vararg fields: Pair<String, Any?>)

    object None : DiagLog {
        override fun log(kind: String, vararg fields: Pair<String, Any?>) = Unit
    }
}
