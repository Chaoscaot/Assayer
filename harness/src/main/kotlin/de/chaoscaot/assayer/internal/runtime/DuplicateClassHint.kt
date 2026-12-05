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
            "$name is loaded twice: the tests have their own copy and a plugin has another. Tests share a " +
                "plugin's copy only of libraries on its runtimeClasspath or in its plugin.yml `libraries:`. If the " +
                "plugin loads this library another way (a PluginLoader, for example), add it to " +
                "assayer { providedByPlugin.from(...) }. A plugin must not relocate kotlin or kotlinx.",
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
