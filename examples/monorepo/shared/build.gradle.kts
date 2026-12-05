plugins { java }

java.toolchain.languageVersion = JavaLanguageVersion.of(25)

dependencies {
    compileOnly("io.papermc.paper:paper-api:26.3.build.273-stable")
}
