package de.chaoscaot.inventory

import org.apache.commons.collections4.bag.HashBag
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Plain Jupiter test in a project on JUnit 5, next to the in-server specs. */
class JUnit5Test {
    @Test
    fun `bag counts items`() {
        val bag = HashBag<String>().apply { add("apple", 3) }
        assertEquals(3, bag.getCount("apple"))
    }

    @Test
    fun `adding Assayer keeps the project on JUnit 5`() {
        assertEquals("5", Test::class.java.`package`.implementationVersion.substringBefore('.'))
    }
}
