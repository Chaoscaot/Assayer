package de.chaoscaot.assayer.internal.runtime

/**
 * Explains failures caused by the tests and a plugin each loading their own copy of a library:
 * `ClassCastException: class X cannot be cast to class X` and `LinkageError: loader constraint violation`.
 */
internal object DuplicateClassHint {
    private val sameClassCast = Regex("^class (\\S+) cannot be cast to class (\\S+) ")
    private val constraintNames = listOf(
        Regex("wants to load (?:class|interface|abstract class) (\\S+?)\\. A different"),
        Regex("for the type (\\S+) used in the signature"),
    )

    fun explain(failure: Throwable): Throwable {
        val name = generateSequence(failure) { it.cause?.takeIf { c -> c !== it } }.take(8).firstNotNullOfOrNull(::duplicateName)
            ?: return failure
        return AssertionError(
            "$name exists in two classloaders. If the tests and the plugin each have their own copy of its " +
                "library, add the library to assayer { providedByPlugin.from(...) }. Tests share the plugin's copy " +
                "automatically only for libraries on its runtimeClasspath or in its plugin.yml `libraries:`; a " +
                "PluginLoader's libraries, and other installed plugins' `libraries:`, need providedByPlugin.",
            failure,
        )
    }

    private fun duplicateName(t: Throwable): String? {
        val message = t.message.orEmpty()
        return when (t) {
            is ClassCastException -> sameClassCast.find(message)?.groupValues?.takeIf { it[1] == it[2] }?.get(1)
            is LinkageError -> if (message.startsWith("loader constraint violation")) {
                constraintNames.firstNotNullOfOrNull { it.find(message)?.groupValues?.get(1) } ?: "A class"
            } else {
                null
            }
            else -> null
        }
    }
}
