---
parent: high-level-design
prefix: CI
---

# Delivery pipeline

## Context and Design Philosophy

The delivery pipeline builds, tests and deploys the collector with GitHub Actions. It owns the workflows in `.github/workflows/`, the Gradle tasks they call, and the deploy sequence: upload code, publish a version, smoke-test it, and point the `live` alias at it.

It doesn't own the function's configuration, the alias's existence, the IAM roles or the GitHub Environments. `opex-infra-cdk` provisions those, and GitHub repository settings hold the Environment variables. This design states what the workflows expect of them.

Three principles guide it:

- **Nothing serves untested.** `live` only ever moves to a version that passed its own smoke test, and the schedule and the event source mapping invoke only `live`.
- **Code only, never configuration.** The pipeline uploads code, publishes versions and moves the alias. It never changes memory, timeout, environment variables, role or any other function setting.
- **Least privilege, no stored keys.** Each job gets only the permissions it needs, and AWS access comes from short-lived GitHub OIDC credentials for one environment.

## Workflows

| Workflow | Trigger | Jobs |
|---|---|---|
| `pull-request.yml` | `pull_request` to `main` (opened, synchronize, reopened) | `build-and-test`, then `deploy` to `qa` (same-repo PRs only) |
| `main.yml` | `push` to `main` | `build-and-test`, then `deploy` to `prod` |
| `deploy-aws-lambda.yml` | `workflow_call`, with inputs `environment` and `artifact-name` | `deploy`: upload, publish, smoke test, promote |

Workflow-level permissions are `contents: read`. Only the `deploy` job adds `id-token: write`. Every third-party action is pinned to a full commit SHA, with its version in a comment.

## Build and test

`build-and-test` runs on `ubuntu-latest`, with a 20-minute timeout. One job holds both stages, so the zip it uploads is exactly the one that was tested.

1. Check out; set up Temurin JDK 17; set up Gradle with its basic cache.
2. **Build:** `./gradlew build` compiles every module, runs the Spotless check, and runs unit, architecture and contract tests.
3. **Test:** `./gradlew integrationTest` runs the Testcontainers tests (MongoDB and MiniStack) on the runner's Docker.
4. `./gradlew :aws:lambdaZip` builds the deployment zip: the shaded JAR of the `aws` module and its dependencies.
5. Upload the zip as a workflow artifact. On failure, upload the test reports instead.

No step calls GitHub's API, a real AWS account or Atlas: GitHub is WireMock, MongoDB and AWS are containers.

Fork PRs run this job only.

## Deploy

`deploy` runs in the GitHub Environment named by its input (`qa` or `prod`), with a 15-minute timeout and the concurrency group `deploy-<environment>`, without cancelling a run in progress. Deploys to one environment never overlap. While one runs, only the newest waiting run is kept, so on shared QA the latest PR's deploy wins.

It reads three Environment variables: `AWS_ROLE_ARN`, `AWS_REGION` and `LAMBDA_FUNCTION_NAME`.

1. **Credentials.** Assume `AWS_ROLE_ARN` through GitHub OIDC (`aws-actions/configure-aws-credentials`).
2. **Upload.** Download the artifact. Run `aws lambda update-function-code` with the zip, then wait until the update completes (`aws lambda wait function-updated-v2`). Record the `CodeSha256` the update returns.
3. **Publish.** Run `aws lambda publish-version` with `--code-sha256` set to the recorded value, so the version is refused if any other code reached `$LATEST` in between. Wait until the version is active (`aws lambda wait published-version-active`), which includes SnapStart preparing its snapshot. A version that fails initialisation (a start-up configuration error, `CFG`) never becomes active, and the run fails here.
4. **Smoke test.** Invoke the new version by its number, synchronously, with `{"mode": "health-check"}`. It passes only if the response has no `FunctionError` and the payload's `status` is `UP` (`INB`, `AWS`). On failure, print the error's reason code and fail the run. `live` doesn't move.
5. **Promote.** `aws lambda update-alias --name live --function-version <version>`.

The smoke test reads the environment's secrets and pings its database, but reads and writes no stored data and calls no external source, so it's safe against PROD.

The job logs the version number and the previous `live` version, so a rollback target is in the run log. Rolling back is pointing `live` at an earlier version by hand. No workflow does it.

Fork PRs get no OIDC token, so `pull-request.yml` runs `deploy` only when the PR's head repository is this repository.

## Expectations of `opex-infra-cdk` and GitHub settings

- GitHub Environments `qa` and `prod`, each with `AWS_ROLE_ARN`, `AWS_REGION` and `LAMBDA_FUNCTION_NAME`.
- Per environment, an OIDC role whose trust policy accepts only this repository's matching GitHub Environment, allowed to run on that environment's collector function: `UpdateFunctionCode`, `GetFunction`, `GetFunctionConfiguration`, `PublishVersion`, `InvokeFunction`, `GetAlias` and `UpdateAlias`.
- Branch protection on `main` requiring the `build-and-test` check, with squash merge only.

## Gradle tasks

| Task | Does |
|---|---|
| `build` | Compile, Spotless check, unit, architecture and contract tests (all modules) |
| `integrationTest` | Testcontainers tests (needs Docker) |
| `:aws:lambdaZip` | The deployment zip at `aws/build/distributions/opex-collector-worker-aws.zip` |
| `spotlessApply` | Format the code |

The zip must stay below Lambda's 50 MB limit for a direct upload. The build fails if it's larger.

## Testing

`WorkflowsTest` in the `aws` module reads the workflow files and checks their structure: triggers, permissions, pinned actions, and the order and content of the deploy commands. It doesn't run them. The first deploy to QA is what proves they work. `:aws:lambdaZip` enforces its own size limit.

## Decisions & Alternatives

| Decision | Chosen | Alternatives Considered | Rationale |
|---|---|---|---|
| Build and test stages | One job, two stages | Separate jobs sharing the build through an artifact or cache | The zip deployed is the one that was tested, with no second build that could differ, and one runner start-up instead of two. |
| Guard on publish | `--code-sha256` from the upload | Publish whatever `$LATEST` holds | If anything else changed `$LATEST` in between, the publish fails rather than shipping code that wasn't tested here. |
| Smoke test target | The new version by number | `$LATEST`; the `live` alias | Testing the exact version that will be promoted, before `live` points at it, means a bad version never runs a fan-out or a work item. |
| Smoke test pass condition | No function error and `status` `UP` | Function error only | A failing health check already raises a function error; checking the status as well catches a handler that returned without running the check. |
| Rollback | Manual alias update | A rollback workflow; automatic rollback | Nothing to roll back automatically: a failed version never becomes `live`. A rare manual rollback needs only one CLI call. |
| Gradle cache | `setup-gradle`'s basic cache | Its default enhanced cache | The enhanced cache is proprietary, and for private repositories it's only a free preview. |
| Actions pinned by commit SHA | Full SHA | Version tags | A tag can be moved to different code; a SHA can't. |
| Concurrency on QA | Queue, keep the newest waiting run | Cancel the running deploy; per-PR environments | Cancelling mid-deploy could leave `$LATEST` updated without a version. Per-PR environments cost a function per PR. |
| Direct zip upload | Upload the zip in the API call | Upload to S3 first | No bucket to provision while the zip is well under 50 MB. The size check makes the limit visible before it breaks a deploy. |

## Open Questions & Future Decisions

### Deferred
1. **Old versions.** Every deploy publishes a version, and nothing deletes old ones. Lambda's code storage limit is far off at this rate. A later cleanup could keep only the last few versions besides `live`.
2. **Dependency updates.** Whether Dependabot or Renovate keeps the pinned action SHAs and Gradle dependencies current.

## References

- `docs/high-level-design.md`: Delivery pipeline; Requirements on `opex-infra-cdk`
- AWS host (`AWS`): the handler and the function error on a failing health check
- Inbound dispatch (`INB`): the health report
- Configuration and wiring (`CFG`): start-up errors that stop a version from initialising
- `opex-infra-cdk`: the function, alias, OIDC roles and their permissions
- `opex-aggregator-worker`: its delivery pipeline design, which this one mirrors
