/**
 * The oldest JUnit Platform the harness supports. The harness compiles against it, and the Gradle
 * plugin adds this launcher, so Assayer does not move a build to a newer JUnit: the build's own JUnit
 * dependencies pull the Platform up to their version.
 */
object JUnitTarget {
    const val MIN = "1.8.2"
}
