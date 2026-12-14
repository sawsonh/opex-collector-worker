plugins { id("com.gradleup.shadow") }

dependencies {
  implementation(project(":core"))
  implementation(platform(libs.aws.sdk.bom))
  implementation(platform(libs.jackson.bom))
  implementation(libs.aws.lambda.core)
  implementation(libs.jackson.databind)
  implementation(libs.jackson.yaml)
  implementation(libs.slf4j.api)
  implementation(libs.aws.sdk.sqs) {
    exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
    exclude(group = "software.amazon.awssdk", module = "apache-client")
  }
  implementation(libs.aws.sdk.secretsmanager) {
    exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
    exclude(group = "software.amazon.awssdk", module = "apache-client")
  }
  implementation(libs.aws.sdk.url.connection.client)
  runtimeOnly(libs.logback.classic)
  runtimeOnly(libs.logstash.encoder)

  testImplementation(platform(libs.junit.bom))
  testImplementation(platform(libs.testcontainers.bom))
  testImplementation(libs.junit.jupiter)
  testImplementation(libs.assertj)
  testImplementation(libs.mockito)
  testImplementation(libs.testcontainers.junit)
  testImplementation(libs.testcontainers.core)
  testRuntimeOnly(libs.junit.launcher)
  testImplementation(libs.logback.classic)
}

tasks.shadowJar {
  archiveClassifier.set("all")
  mergeServiceFiles()
}

// @spec CI-BT-004
val lambdaZip by tasks.registering(Zip::class) {
  description = "Builds the Lambda deployment zip: the shaded JAR under lib/."
  group = "build"
  archiveFileName.set("opex-collector-worker-aws.zip")
  destinationDirectory.set(layout.buildDirectory.dir("distributions"))
  from(tasks.shadowJar) { into("lib") }
  doLast {
    val zip = archiveFile.get().asFile
    val limit = 50L * 1024 * 1024
    check(zip.length() < limit) {
      "${zip.name} is ${zip.length()} bytes; Lambda's direct-upload limit is $limit bytes"
    }
  }
}

tasks.withType<Test>().configureEach {
  // The pipeline checks read the GitHub Actions workflows at the repo root.
  systemProperty("opex.workflows", rootProject.file(".github/workflows").absolutePath)
  systemProperty("opex.root", rootProject.projectDir.absolutePath)
}
