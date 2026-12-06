/**
 * The Paper versions Assayer supports.
 *
 * Server internals differ between Minecraft versions, so the harness is compiled once per [Line]:
 * a group of versions whose internals the harness uses are the same. Each line is compiled against
 * its newest version and published as its own artifact; the Gradle plugin picks the line from
 * `paperVersion`. The newest line is published as `harness`, older ones as `harness-<line id>`.
 *
 * Adding a Minecraft version: add a [Release] to an existing line if the harness compiles and the
 * demo suite passes on it unchanged, otherwise add a line (and a `harness/lines/<id>` project).
 */
object PaperTarget {
    /** The newest line, which the published `harness` artifact is built for. */
    val CURRENT get() = LINES.last()
    val VERSION get() = CURRENT.target.version
    val BUILD get() = CURRENT.target.build

    val LINES = listOf(
        Line(
            "1.21.1", java = 21,
            Release("1.21", 130),
            Release("1.21.1", 133, "39bd8c00b9e18de91dcabd3cc3dcfa5328685a53b7187a2f63280c22e2d287b9"),
        ),
        Line("1.21.3", java = 21, Release("1.21.3", 83, "87e973e1d338e869e7fdbc4b8fadc1579d7bb0246a0e0cf6e5700ace6c8bc17e")),
        Line("1.21.4", java = 21, Release("1.21.4", 232, "5ee4f542f628a14c644410b08c94ea42e772ef4d29fe92973636b6813d4eaffc")),
        Line("1.21.5", java = 21, Release("1.21.5", 114, "2ae6ae22adf417699746e0f89fc2ef6cb6ee050a5f6608cee58f0535d60b509e")),
        Line(
            "1.21.8", java = 21,
            Release("1.21.6", 48),
            Release("1.21.7", 32),
            Release("1.21.8", 60, "8de7c52c3b02403503d16fac58003f1efef7dd7a0256786843927fa92ee57f1e"),
        ),
        Line(
            "1.21.10", java = 21,
            Release("1.21.9", 59),
            Release("1.21.10", 130, "158703f75a26f842ea656b3dc6d75bf3d1ec176b97a2c36384d0b80b3871af53"),
        ),
        Line("1.21.11", java = 21, Release("1.21.11", 132, "5ffef465eeeb5f2a3c23a24419d97c51afd7dbb4923ff42df9a3f58bba1ccfba")),
        Line(
            "26.1", java = 25,
            Release("26.1.1", 29, channel = "alpha"),
            Release("26.1.2", 74, "1d70b1dab9cf4a6de615209a536f3a45a2186240253c428213ce2188ab95e5f7"),
        ),
        Line("26.2", java = 25, Release("26.2", 135, "ef3dbc68b013deafdbbee3bebf1ba351671ebcda94a8f136809b7532d5ba2fe1")),
        Line("26.3", java = 25, Release("26.3", 273, "2279e4e07120679c8847eee24565b37494b8189b7fd9f33767a3757f2f041364")),
    )

    fun line(id: String): Line = LINES.firstOrNull { it.id == id } ?: error("No harness line $id in PaperTarget.LINES")

    /**
     * One Paper version: the build used by default, and the checksum of its Paperclip jar for the
     * version a line compiles against. [channel] is the build's release channel, part of the
     * paper-api version from 26.1 on.
     */
    data class Release(val version: String, val build: Int, val paperclipSha256: String? = null, val channel: String = "stable") {
        /** The paper-api Maven version for this build. Paper published one snapshot per version before 26.1. */
        val api: String get() = if (version.startsWith("1.")) "$version-R0.1-SNAPSHOT" else "$version.build.$build-$channel"
    }

    /** Versions one harness artifact supports; [java] is the oldest Java those Paper versions run on. */
    class Line(val id: String, val java: Int, vararg releases: Release) {
        val releases = releases.toList()
        val target = this.releases.last()

        /** The published artifact. */
        val artifact get() = if (this === CURRENT) "harness" else "harness-$id"

        init {
            require(target.paperclipSha256 != null) { "Line $id compiles against ${target.version}, which needs a paperclip checksum" }
        }
    }
}
