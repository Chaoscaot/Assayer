package de.chaoscaot.assayer

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.block.Block
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack

/**
 * Assertion failure carrying expected/actual values so IDEs can show a diff.
 * The engine turns it into an opentest4j `AssertionFailedError` on the Gradle side.
 * Assertions from kotlin.test, Kotest, AssertJ or JUnit also work inside specs.
 */
class HarnessAssertionError(message: String, val expected: String? = null, val actual: String? = null) :
    AssertionError(message)

fun fail(message: String): Nothing = throw HarnessAssertionError(message)

private fun render(value: Any?): String = when (value) {
    is Component -> "Component(\"${value.plainText()}\")"
    is String -> "\"$value\""
    else -> value.toString()
}

infix fun <T> T.shouldBe(expected: T): T {
    if (this != expected) {
        throw HarnessAssertionError("expected: ${render(expected)} but was: ${render(this)}", render(expected), render(this))
    }
    return this
}

infix fun <T> T.shouldNotBe(unexpected: T): T {
    if (this == unexpected) throw HarnessAssertionError("expected value to differ from ${render(unexpected)}")
    return this
}

fun <T : Any> T?.shouldNotBeNull(): T = this ?: fail("expected a non-null value")
fun Any?.shouldBeNull() { if (this != null) throw HarnessAssertionError("expected null but was ${render(this)}", "null", render(this)) }
fun Boolean.shouldBeTrue(message: String = "expected true") { if (!this) fail(message) }
fun Boolean.shouldBeFalse(message: String = "expected false") { if (this) fail(message) }

inline fun <reified T> Any?.shouldBeInstanceOf(): T =
    this as? T ?: fail("expected instance of ${T::class.qualifiedName} but was ${this?.javaClass?.name}")

infix fun <T : Comparable<T>> T.shouldBeGreaterThan(other: T): T = also { if (this <= other) fail("expected $this > $other") }
infix fun <T : Comparable<T>> T.shouldBeLessThan(other: T): T = also { if (this >= other) fail("expected $this < $other") }
infix fun <T : Comparable<T>> T.shouldBeAtLeast(other: T): T = also { if (this < other) fail("expected $this >= $other") }
infix fun <T : Comparable<T>> T.shouldBeAtMost(other: T): T = also { if (this > other) fail("expected $this <= $other") }
infix fun <T : Comparable<T>> T.shouldBeIn(range: ClosedRange<T>): T = also { if (this !in range) fail("expected $this in $range") }

infix fun <T> Iterable<T>.shouldContain(element: T): Iterable<T> =
    also { if (element !in this) fail("expected ${toList()} to contain ${render(element)}") }

infix fun <T> Iterable<T>.shouldNotContain(element: T): Iterable<T> =
    also { if (element in this) fail("expected ${toList()} not to contain ${render(element)}") }

infix fun <T> Collection<T>.shouldHaveSize(size: Int): Collection<T> =
    also { if (this.size != size) throw HarnessAssertionError("expected size $size but was ${this.size}: $this", "$size", "${this.size}") }

fun <T> Collection<T>.shouldBeEmpty(): Collection<T> = also { if (isNotEmpty()) fail("expected empty but was $this") }
fun <T> Collection<T>.shouldNotBeEmpty(): Collection<T> = also { if (isEmpty()) fail("expected a non-empty collection") }

infix fun String?.shouldContain(substring: String): String? =
    also { if (this == null || substring !in this) fail("expected ${render(this)} to contain ${render(substring)}") }

infix fun String?.shouldStartWith(prefix: String): String? =
    also { if (this == null || !startsWith(prefix)) fail("expected ${render(this)} to start with ${render(prefix)}") }

/** Asserts that [block] throws [T] and returns the exception. */
inline fun <reified T : Throwable> shouldThrow(block: () -> Unit): T {
    try {
        block()
    } catch (t: Throwable) {
        if (t is T) return t
        throw HarnessAssertionError("expected ${T::class.qualifiedName} but got ${t.javaClass.name}: ${t.message}").apply { initCause(t) }
    }
    fail("expected ${T::class.qualifiedName} to be thrown, but nothing was thrown")
}

/** Fails if [block] throws, and returns its result. */
inline fun <R> shouldNotThrow(block: () -> R): R = try {
    block()
} catch (t: Throwable) {
    throw HarnessAssertionError("expected no exception but got ${t.javaClass.name}: ${t.message}").apply { initCause(t) }
}

// ---- Adventure components ----

/** Plain text of a component, with formatting removed. */
fun Component.plainText(): String = PlainTextComponentSerializer.plainText().serialize(this)

infix fun Component?.shouldHaveText(text: String): Component {
    val c = shouldNotBeNull()
    c.plainText() shouldBe text
    return c
}

infix fun Component?.shouldContainText(text: String): Component {
    val c = shouldNotBeNull()
    if (text !in c.plainText()) fail("expected component \"${c.plainText()}\" to contain \"$text\"")
    return c
}

/** Asserts that some component in the list contains [text]. Handy for `player.messages`. */
infix fun List<Component>.shouldContainMessage(text: String): List<Component> = also {
    if (none { text in it.plainText() }) fail("no message contains \"$text\". Received: ${map { it.plainText() }}")
}

infix fun List<Component>.shouldNotContainMessage(text: String): List<Component> = also {
    firstOrNull { text in it.plainText() }?.let { fail("unexpected message \"${it.plainText()}\"") }
}

// ---- Bukkit ----

infix fun Block.shouldBeType(material: Material): Block = also { type shouldBe material }
infix fun Location.shouldBeType(material: Material): Location = also { block.type shouldBe material }

infix fun ItemStack?.shouldBeItem(material: Material): ItemStack =
    shouldNotBeNull().also { it.type shouldBe material }

/** Asserts the inventory holds at least [amount] items of [material] in total. */
fun Inventory.shouldContainItem(material: Material, amount: Int = 1): Inventory = also {
    val total = contents.filterNotNull().filter { it.type == material }.sumOf { it.amount }
    if (total < amount) throw HarnessAssertionError("expected at least $amount x $material but found $total", "$amount", "$total")
}

fun Inventory.shouldNotContainItem(material: Material): Inventory = also {
    if (contents.filterNotNull().any { it.type == material }) fail("expected no $material in inventory")
}
