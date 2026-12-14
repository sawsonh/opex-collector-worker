dependencies {
  implementation(platform(libs.jackson.bom))
  implementation(libs.jackson.databind)
  implementation(libs.jackson.yaml)
  implementation(libs.jackson.jsr310)
  implementation(libs.mongodb.driver.sync)
  implementation(libs.slf4j.api)

  testImplementation(platform(libs.junit.bom))
  testImplementation(platform(libs.testcontainers.bom))
  testImplementation(libs.junit.jupiter)
  testImplementation(libs.assertj)
  testImplementation(libs.mockito)
  testImplementation(libs.archunit)
  testImplementation(libs.wiremock)
  testImplementation(libs.testcontainers.junit)
  testImplementation(libs.testcontainers.mongodb)
  testImplementation(libs.json.schema.validator)
  testRuntimeOnly(libs.junit.launcher)
  testImplementation(libs.logback.classic)
}

tasks.withType<Test>().configureEach {
  // The contract tests read the AsyncAPI document at the repo root.
  systemProperty("opex.asyncapi", rootProject.file("asyncapi.yaml").absolutePath)
}
