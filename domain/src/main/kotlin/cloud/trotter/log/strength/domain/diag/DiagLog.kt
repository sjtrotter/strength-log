package cloud.trotter.log.strength.domain.diag

fun interface DiagLog {
    fun log(kind: String, vararg fields: Pair<String, Any?>)

    fun error(where: String, error: Throwable) {
        log("error", "where" to where, "class" to error.javaClass.name)
    }

    object None : DiagLog {
        override fun log(kind: String, vararg fields: Pair<String, Any?>) = Unit
    }
}
