rootProject.name = "opex-collector-worker"

pluginManagement {
  repositories {
    gradlePluginPortal()
    mavenCentral()
  }
}

dependencyResolutionManagement {
  repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
  repositories { mavenCentral() }
}

// Resolves the download URLs in gradle/gradle-daemon-jvm.properties (./gradlew updateDaemonJvm).
plugins { id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0" }

include("core", "aws")
