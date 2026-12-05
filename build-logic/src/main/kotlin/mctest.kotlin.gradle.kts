plugins { id("org.jetbrains.kotlin.jvm") }
java { toolchain.languageVersion = JavaLanguageVersion.of(25) }
kotlin { jvmToolchain(25) }
