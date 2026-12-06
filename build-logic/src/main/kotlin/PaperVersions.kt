/** Compares Minecraft versions such as `1.21`, `1.21.11` and `26.3` part by part. */
object PaperVersions : Comparator<String> {
    override fun compare(a: String, b: String): Int {
        val x = a.split('.').map(String::toInt)
        val y = b.split('.').map(String::toInt)
        for (i in 0 until maxOf(x.size, y.size)) {
            val c = x.getOrElse(i) { 0 }.compareTo(y.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        return 0
    }

    /**
     * Whether [version] is in the range a `harness/src/versions` directory is named for:
     * `1.21.4+` (that version and newer) or `1.21-1.21.3` (both ends included; an end also covers
     * its patch versions, so `1.21.5-26.1` holds 26.1.2).
     */
    fun inRange(range: String, version: String): Boolean = if (range.endsWith("+")) {
        compare(version, range.removeSuffix("+")) >= 0
    } else {
        val (from, to) = range.split('-').also { require(it.size == 2) { "Bad version range directory '$range'" } }
        compare(version, from) >= 0 && (compare(version, to) <= 0 || version.startsWith("$to."))
    }
}
