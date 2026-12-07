package com.sawsonh.opex.collector.aws.pipeline;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Structural checks of the GitHub Actions workflows. They prove each workflow is shaped as
 * specified; the first QA deploy proves it runs.
 */
class WorkflowsTest {

  static final ObjectMapper YAML = new ObjectMapper(new YAMLFactory());
  static final Path DIR = Path.of(System.getProperty("opex.workflows", ".github/workflows"));
  static final Path ROOT = Path.of(System.getProperty("opex.root", "."));
  static final String PULL_REQUEST = "pull-request.yml";
  static final String MAIN = "main.yml";
  static final String DEPLOY = "deploy-aws-lambda.yml";
  static final String REUSABLE = "./.github/workflows/" + DEPLOY;

  static String text(String file) throws IOException {
    return Files.readString(DIR.resolve(file), StandardCharsets.UTF_8);
  }

  static JsonNode workflow(String file) throws IOException {
    return YAML.readTree(text(file));
  }

  static JsonNode job(String file, String job) throws IOException {
    JsonNode node = workflow(file).path("jobs").path(job);
    assertThat(node.isMissingNode()).as(file + " job " + job).isFalse();
    return node;
  }

  static List<String> strings(JsonNode node) {
    List<String> values = new ArrayList<>();
    if (node.isArray()) {
      node.forEach(n -> values.add(n.asText()));
    } else if (!node.isMissingNode() && !node.isNull()) {
      values.add(node.asText());
    }
    return values;
  }

  /** Every {@code run} script of a job, in step order, joined. */
  static String scripts(JsonNode job) {
    StringBuilder all = new StringBuilder();
    job.path("steps").forEach(step -> all.append(step.path("run").asText()).append('\n'));
    return all.toString();
  }

  static List<JsonNode> stepsUsing(JsonNode job, String action) {
    List<JsonNode> steps = new ArrayList<>();
    job.path("steps")
        .forEach(
            step -> {
              if (step.path("uses").asText().startsWith(action + "@")) {
                steps.add(step);
              }
            });
    return steps;
  }

  static void assertInOrder(String script, String... fragments) {
    int from = 0;
    for (String fragment : fragments) {
      int at = script.indexOf(fragment, from);
      assertThat(at).as("'%s' after position %d", fragment, from).isGreaterThanOrEqualTo(0);
      from = at + fragment.length();
    }
  }

  @Nested
  class Workflows {

    // @spec CI-WF-001
    @Test
    void pullRequestsBuildThenDeploySameRepositoryPrsToQa() throws IOException {
      JsonNode trigger = workflow(PULL_REQUEST).path("on").path("pull_request");
      assertThat(strings(trigger.path("branches"))).containsExactly("main");
      assertThat(strings(trigger.path("types")))
          .containsExactlyInAnyOrder("opened", "synchronize", "reopened");
      assertThat(workflow(PULL_REQUEST).path("on").size()).isEqualTo(1);

      JsonNode deploy = job(PULL_REQUEST, "deploy");
      assertThat(deploy.path("uses").asText()).isEqualTo(REUSABLE);
      assertThat(strings(deploy.path("needs"))).containsExactly("build-and-test");
      assertThat(deploy.path("with").path("environment").asText()).isEqualTo("qa");
      assertThat(deploy.path("if").asText().replace(" ", ""))
          .contains("github.event.pull_request.head.repo.full_name==github.repository");
    }

    // @spec CI-WF-002
    @Test
    void pushesToMainBuildThenDeployToProd() throws IOException {
      JsonNode on = workflow(MAIN).path("on");
      assertThat(on.size()).isEqualTo(1);
      assertThat(strings(on.path("push").path("branches"))).containsExactly("main");

      JsonNode deploy = job(MAIN, "deploy");
      assertThat(deploy.path("uses").asText()).isEqualTo(REUSABLE);
      assertThat(strings(deploy.path("needs"))).containsExactly("build-and-test");
      assertThat(deploy.path("with").path("environment").asText()).isEqualTo("prod");
    }

    // @spec CI-WF-001, CI-WF-002, CI-WF-003
    @ParameterizedTest
    @ValueSource(strings = {PULL_REQUEST, MAIN})
    void deploysTheArtifactThatBuildAndTestUploaded(String file) throws IOException {
      String uploaded =
          stepsUsing(job(file, "build-and-test"), "actions/upload-artifact").stream()
              .filter(s -> s.path("if").asText().contains("success()"))
              .findFirst()
              .orElseThrow()
              .path("with")
              .path("name")
              .asText();
      assertThat(job(file, "deploy").path("with").path("artifact-name").asText())
          .isEqualTo(uploaded)
          .isNotBlank();
    }

    // @spec CI-WF-003
    @Test
    void theDeployWorkflowIsOnlyCallable() throws IOException {
      JsonNode on = workflow(DEPLOY).path("on");
      assertThat(on.size()).isEqualTo(1);
      JsonNode inputs = on.path("workflow_call").path("inputs");
      assertThat(inputs.fieldNames())
          .toIterable()
          .containsExactlyInAnyOrder("environment", "artifact-name");
      inputs.forEach(input -> assertThat(input.path("required").asBoolean()).isTrue());
      JsonNode download =
          stepsUsing(job(DEPLOY, "deploy"), "actions/download-artifact").stream()
              .findFirst()
              .orElseThrow();
      assertThat(download.path("with").path("name").asText())
          .isEqualTo("${{ inputs.artifact-name }}");
    }

    // @spec CI-WF-004
    @ParameterizedTest
    @ValueSource(strings = {PULL_REQUEST, MAIN, DEPLOY})
    void grantsReadOnlyContentsAndIdTokensOnlyToDeploy(String file) throws IOException {
      JsonNode root = workflow(file);
      assertThat(root.path("permissions")).isEqualTo(YAML.valueToTree(Map.of("contents", "read")));
      root.path("jobs")
          .fields()
          .forEachRemaining(
              job -> {
                String idToken = job.getValue().path("permissions").path("id-token").asText();
                if (job.getKey().equals("deploy")) {
                  assertThat(idToken).as(file + " deploy id-token").isEqualTo("write");
                } else {
                  assertThat(idToken).as(file + " " + job.getKey() + " id-token").isEmpty();
                }
              });
    }

    // @spec CI-WF-005
    @ParameterizedTest
    @ValueSource(strings = {PULL_REQUEST, MAIN, DEPLOY})
    void pinsEveryThirdPartyActionToACommitWithItsVersion(String file) throws IOException {
      Matcher uses = Pattern.compile("(?m)^\\s*(?:-\\s*)?uses:\\s*(\\S+)(.*)$").matcher(text(file));
      int count = 0;
      while (uses.find()) {
        String target = uses.group(1);
        if (target.startsWith("./")) {
          continue;
        }
        count++;
        assertThat(target).as(file).matches("[\\w.-]+/[\\w./-]+@[0-9a-f]{40}");
        assertThat(uses.group(2)).as(file + " " + target).matches("\\s*#\\s*v\\d+.*");
      }
      if (!file.equals(DEPLOY)) {
        assertThat(count).as(file + " third-party actions").isPositive();
      }
    }
  }

  @Nested
  class BuildAndTest {

    // @spec CI-BT-001
    @ParameterizedTest
    @ValueSource(strings = {PULL_REQUEST, MAIN})
    void buildsAndTestsOnJdk17InOrder(String file) throws IOException {
      JsonNode job = job(file, "build-and-test");
      assertThat(job.path("runs-on").asText()).isEqualTo("ubuntu-latest");
      assertThat(job.path("timeout-minutes").asInt()).isEqualTo(20);
      JsonNode java = stepsUsing(job, "actions/setup-java").get(0).path("with");
      assertThat(java.path("distribution").asText()).isEqualTo("temurin");
      assertThat(java.path("java-version").asText()).isEqualTo("17");
      assertThat(stepsUsing(job, "gradle/actions/setup-gradle")).hasSize(1);
      assertInOrder(
          scripts(job), "./gradlew build", "./gradlew integrationTest", "./gradlew :aws:lambdaZip");
    }

    // @spec CI-BT-002
    @ParameterizedTest
    @ValueSource(strings = {PULL_REQUEST, MAIN})
    void uploadsTheZipOnSuccessAndTheReportsOnFailure(String file) throws IOException {
      List<JsonNode> uploads = stepsUsing(job(file, "build-and-test"), "actions/upload-artifact");
      assertThat(uploads)
          .anySatisfy(
              s -> {
                assertThat(s.path("if").asText()).contains("success()");
                assertThat(s.path("with").path("path").asText())
                    .contains("aws/build/distributions/opex-collector-worker-aws.zip");
              });
      assertThat(uploads)
          .anySatisfy(
              s -> {
                assertThat(s.path("if").asText()).contains("failure()");
                assertThat(s.path("with").path("path").asText()).contains("build/reports/tests");
              });
    }

    // @spec CI-BT-005
    @Test
    void runsGradleOnTemurin17EverywhereAndProvisionsIt() throws IOException {
      Properties daemon = new Properties();
      try (var in = Files.newInputStream(ROOT.resolve("gradle/gradle-daemon-jvm.properties"))) {
        daemon.load(in);
      }
      assertThat(daemon.getProperty("toolchainVersion")).isEqualTo("17");
      assertThat(daemon.getProperty("toolchainVendor")).isEqualTo("ADOPTIUM");
      for (String platform :
          List.of(
              "LINUX.X86_64",
              "LINUX.AARCH64",
              "MAC_OS.X86_64",
              "MAC_OS.AARCH64",
              "WINDOWS.X86_64")) {
        assertThat(daemon.getProperty("toolchainUrl." + platform))
            .as(platform)
            .startsWith("https://");
      }
      // Tests run on the daemon's JDK, so this proves the setting took effect.
      assertThat(Runtime.version().feature()).isEqualTo(17);
    }

    // @spec CI-BT-006
    @Test
    void pinsGoogleJavaFormat() throws IOException {
      String build = Files.readString(ROOT.resolve("build.gradle.kts"), StandardCharsets.UTF_8);
      assertThat(build)
          .contains("googleJavaFormat(\"1.28.0\")")
          .doesNotContain("googleJavaFormat()");
    }

    // @spec CI-BT-003
    @ParameterizedTest
    @ValueSource(strings = {PULL_REQUEST, MAIN})
    void usesNoCredentials(String file) throws IOException {
      String job = job(file, "build-and-test").toString();
      assertThat(job)
          .doesNotContain("secrets.")
          .doesNotContain("vars.")
          .doesNotContain("configure-aws-credentials")
          .doesNotContain("GITHUB_TOKEN")
          .doesNotContain("environment");
    }
  }

  @Nested
  class Deploy {

    JsonNode deploy() throws IOException {
      return job(DEPLOY, "deploy");
    }

    // @spec CI-DEP-001
    @Test
    void runsInTheEnvironmentOneAtATime() throws IOException {
      JsonNode job = deploy();
      assertThat(job.path("environment").asText()).isEqualTo("${{ inputs.environment }}");
      assertThat(job.path("timeout-minutes").asInt()).isEqualTo(15);
      assertThat(job.path("concurrency").path("group").asText())
          .isEqualTo("deploy-${{ inputs.environment }}");
      assertThat(job.path("concurrency").path("cancel-in-progress").asBoolean(true)).isFalse();
    }

    // @spec CI-DEP-002
    @Test
    void assumesTheEnvironmentsRoleThroughOidc() throws IOException {
      JsonNode credentials =
          stepsUsing(deploy(), "aws-actions/configure-aws-credentials").get(0).path("with");
      assertThat(credentials.path("role-to-assume").asText()).isEqualTo("${{ vars.AWS_ROLE_ARN }}");
      assertThat(credentials.path("aws-region").asText()).isEqualTo("${{ vars.AWS_REGION }}");
      assertThat(credentials.has("aws-access-key-id")).isFalse();
      assertThat(deploy().toString())
          .contains("vars.LAMBDA_FUNCTION_NAME")
          .doesNotContain("secrets.");
    }

    // @spec CI-DEP-003, CI-DEP-004, CI-DEP-005, CI-DEP-007
    @Test
    void uploadsPublishesSmokeTestsThenPromotes() throws IOException {
      assertInOrder(
          scripts(deploy()),
          "aws lambda update-function-code",
          "CodeSha256",
          "aws lambda wait function-updated-v2",
          "aws lambda publish-version",
          "--code-sha256",
          "aws lambda wait published-version-active",
          "aws lambda invoke",
          "health-check",
          "FunctionError",
          "UP",
          "aws lambda update-alias",
          "live");
    }

    // @spec CI-DEP-005
    @Test
    void invokesTheNewVersionByNumberSynchronously() throws IOException {
      String script = scripts(deploy());
      String invoke = script.substring(script.indexOf("aws lambda invoke"));
      invoke = invoke.substring(0, invoke.indexOf('\n', invoke.indexOf("--qualifier")));
      assertThat(invoke).contains("--qualifier").doesNotContain("--qualifier live");
      assertThat(invoke).doesNotContain("--invocation-type Event");
      assertThat(invoke).contains("{\"mode\": \"health-check\"}");
    }

    // @spec CI-DEP-006, CI-DEP-008
    @Test
    void reportsVersionsAndTheSmokeTestReason() throws IOException {
      String script = scripts(deploy());
      assertThat(script).contains("aws lambda get-alias");
      assertThat(script).containsPattern("(?i)echo .*version");
      assertThat(script).containsPattern("(?i)errorMessage");
      assertThat(script).contains("exit 1");
    }

    // @spec CI-DEP-009
    @Test
    void neverChangesTheFunctionsConfiguration() throws IOException {
      assertThat(text(DEPLOY))
          .doesNotContain("update-function-configuration")
          .doesNotContain("put-function-concurrency")
          .doesNotContain("put-provisioned-concurrency-config")
          .doesNotContain("put-function-event-invoke-config")
          .doesNotContain("add-permission")
          .doesNotContain("create-alias")
          .doesNotContain("delete-")
          .doesNotContain("--environment")
          .doesNotContain("--role");
      Matcher aliases = Pattern.compile("update-alias[^\\n]*").matcher(scripts(deploy()));
      while (aliases.find()) {
        assertThat(aliases.group()).contains("live");
      }
    }
  }
}
