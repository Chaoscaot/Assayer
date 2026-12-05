package de.chaoscaot.demo

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** Plain JVM unit test: no server involved, runs on JUnit Jupiter in milliseconds. */
class PriceCalculatorTest {
    @Test
    fun `bulk and vip discounts stack`() {
        assertEquals(100, PriceCalculator.price(10, 10, vip = false))
        assertEquals(576, PriceCalculator.price(10, 64, vip = false))
        assertEquals(461, PriceCalculator.price(10, 64, vip = true))
    }

    @Test
    fun `rejects non-positive amounts`() {
        assertThrows<IllegalArgumentException> { PriceCalculator.price(10, 0, vip = false) }
    }
}
