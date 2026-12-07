// The version lives in gradle.properties; releases override it with -Pversion=<x.y.z>.
// Loading the publish plugins here gives every subproject the same copy of their classes, so the
// Maven Central build service they share has one type (maven-plugin brings its own plugin too).
plugins {
    id("assayer.publish") apply false
    id("org.gradlex.maven-plugin-development") version "1.0.3" apply false
}
allprojects { group = "de.chaoscaot.assayer" }
