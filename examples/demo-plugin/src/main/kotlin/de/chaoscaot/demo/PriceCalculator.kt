package de.chaoscaot.demo

/** Pure logic with no Bukkit dependency: testable with plain JUnit in the test JVM. */
object PriceCalculator {
    fun price(basePrice: Int, amount: Int, vip: Boolean): Int {
        require(amount > 0) { "amount must be positive" }
        val bulkDiscount = if (amount >= 64) 0.9 else 1.0
        val vipDiscount = if (vip) 0.8 else 1.0
        return Math.round(basePrice * amount * bulkDiscount * vipDiscount).toInt()
    }
}
