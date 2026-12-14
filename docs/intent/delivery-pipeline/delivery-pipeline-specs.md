# Delivery pipeline — EARS specs

Design: `delivery-pipeline-design.md` (prefix `CI`).

The **pipeline** is the GitHub Actions workflows in `.github/workflows/`.

## Workflows

- [x] **CI-WF-001**: When a pull request to `main` is opened, synchronized or reopened, `pull-request.yml` shall run `build-and-test`, then, only if the PR's head repository is this repository, `deploy-aws-lambda.yml` for environment `qa`.
- [x] **CI-WF-002**: When a commit is pushed to `main`, `main.yml` shall run `build-and-test`, then `deploy-aws-lambda.yml` for environment `prod`.
- [x] **CI-WF-003**: `deploy-aws-lambda.yml` shall be callable only through `workflow_call`, with inputs `environment` and `artifact-name`.
- [x] **CI-WF-004**: The pipeline's workflows shall set workflow-level permissions to `contents: read`, and only the `deploy` job shall add `id-token: write`.
- [x] **CI-WF-005**: The pipeline shall pin every third-party action to a full commit SHA, with its version in a comment.

## Build and test

- [x] **CI-BT-001**: The `build-and-test` job shall run on `ubuntu-latest` with a 20-minute timeout, set up Temurin JDK 17 and Gradle with its cache, then run `./gradlew build`, `./gradlew integrationTest` and `./gradlew :aws:lambdaZip`, in that order.
- [x] **CI-BT-002**: When `build-and-test` succeeds, it shall upload the deployment zip as a workflow artifact; if it fails, then it shall upload the test reports instead.
- [x] **CI-BT-003**: The `build-and-test` job shall call no GitHub API, real AWS account or Atlas cluster.
- [x] **CI-BT-004**: `:aws:lambdaZip` shall write the shaded deployment zip to `aws/build/distributions/opex-collector-worker-aws.zip`, and fail the build if it is 50 MB or larger.
- [x] **CI-BT-005**: The build shall run the Gradle daemon on Temurin JDK 17, set by `gradle/gradle-daemon-jvm.properties` with download URLs for every supported platform, so Gradle provisions that JDK on a machine without it.
- [x] **CI-BT-006**: The build shall format and check Java code with google-java-format pinned to 1.28.0.

## Deploy

- [x] **CI-DEP-001**: The `deploy` job shall run in the GitHub Environment named by its input, with a 15-minute timeout and concurrency group `deploy-<environment>` that never cancels a run in progress.
- [x] **CI-DEP-002**: The `deploy` job shall assume `AWS_ROLE_ARN` through GitHub OIDC, using the Environment's `AWS_REGION` and `LAMBDA_FUNCTION_NAME`.
- [x] **CI-DEP-003**: The `deploy` job shall upload the zip with `aws lambda update-function-code`, wait with `aws lambda wait function-updated-v2`, and record the returned `CodeSha256`.
- [x] **CI-DEP-004**: The `deploy` job shall publish a version with `aws lambda publish-version --code-sha256` set to the recorded value, then wait with `aws lambda wait published-version-active`.
- [x] **CI-DEP-005**: When the new version is active, the `deploy` job shall invoke that version by number, synchronously, with `{"mode": "health-check"}`, and pass the smoke test only if there is no `FunctionError` and the payload's `status` is `UP`.
- [x] **CI-DEP-006**: If the smoke test fails, then the `deploy` job shall print the error's reason code, leave `live` unchanged and fail the run.
- [x] **CI-DEP-007**: When the smoke test passes, the `deploy` job shall point the `live` alias at the new version.
- [x] **CI-DEP-008**: The `deploy` job shall log the new version number and the previous `live` version.
- [x] **CI-DEP-009**: The pipeline shall never change the function's configuration (memory, timeout, environment variables, role or any other setting).
