plugins {
  alias(libs.plugins.spotless) apply false
  alias(libs.plugins.shadow) apply false
}

subprojects {
  apply(plugin = "java")
  apply(plugin = "com.diffplug.spotless")

  group = "com.sawsonh.opex.collector"

  // The Lambda runtime is java17; compile for it whatever JDK runs Gradle.
  tasks.withType<JavaCompile>().configureEach {
    options.release.set(17)
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-Xlint:all", "-parameters"))
  }

  extensions.configure<com.diffplug.gradle.spotless.SpotlessExtension> {
    java {
      googleJavaFormat()
      target("src/**/*.java")
    }
  }

  // Unit, architecture and contract tests run in `build`; tests tagged "integration"
  // need Docker (Testcontainers) and run only in `integrationTest`.
  tasks.named<Test>("test") {
    useJUnitPlatform { excludeTags("integration") }
  }

  val sourceSets = extensions.getByType<SourceSetContainer>()
  tasks.register<Test>("integrationTest") {
    description = "Runs Testcontainers tests (needs Docker)."
    group = "verification"
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform { includeTags("integration") }
    shouldRunAfter("test")
  }
}
