# AGENTS.md — opex-collector-worker

Guidance for AI coding agents (and humans) working in this repo.

## Development process: spec-driven (mandatory)

All work in this repo follows **Spec-Driven Development using the `linked-intent-dev` Claude skill**. This is not optional.

- Load and follow the `linked-intent-dev` skill before starting any feature, fix or refactor.
- Write or update the spec first and get it agreed. Code comes after the spec, not the other way round.
- Every code change must trace back to a spec. If a change has no spec, stop and write one.
- When code and spec disagree, treat it as a defect: fix the code, or update the spec on purpose and say so.
- If the skill isn't available in your session, stop and ask rather than improvising a different process.

The project's what and why, its tenets and its key design decisions are in `docs/high-level-design.md`. Read it before any architectural change.

## What this project is

opex-collector-worker ingests data from external engineering tools and stores it, curated, for **operational excellence reporting**. Turning that data into metrics is the job of a sibling worker, **`opex-aggregator-worker`**, which scales and deploys independently.

- **Sources:** GitHub first. Jira, SonarQube, PagerDuty and others will follow.
- **First collector: GitHub.** It pulls **merged PRs only** (open or closed-unmerged PRs are ignored). For each configured repo, it calls the GitHub API and stores each PR with the reviews, comments, commits and size that the aggregator needs for metrics such as PR cycle time, Time to First Engagement, Time from First Engagement to Merge, PR complexity and the PR Comment-to-Complexity ratio.
- **Ingest only.** This worker never computes metrics. Its daily fan-out publishes ingest work items to the **collector queue** only. When an ingest succeeds, and only then, it hands that range to the aggregator as its last step, by publishing a chained aggregate work item (same tenant, source, date range and correlation ID) to the **aggregator queue**. The aggregator publishes nothing and has no schedule.
- **Multi-tenant:** every job and every stored record belongs to one tenant.
- **Demo project, lowest cost.** It runs only while there's work and targets about a dollar a month (no VPC, no NAT gateway, no provisioned concurrency). Don't add paid infrastructure without asking.
- **Configuration is owned elsewhere.** Tenants configure their external sources, for example which GitHub repos to track, through **`opex-web-api`** (a separate service, outside this repo). It writes those configurations to a **MongoDB Atlas** collection. This worker reads that collection and never writes it.
- **Stored data,** all in MongoDB Atlas: curated raw source data (`raw_*`, owned here) and **job executions** (one status record per work item, used for status reporting and recovery; one collection shared with the aggregator, its document defined identically in both repos, with each worker writing its own job type's records). The aggregator's daily metrics are not touched here.
- **Business logic doesn't know it's MongoDB.** Domain and use cases depend on storage-neutral repository ports. MongoDB exists only in the persistence adapter, which connects to Atlas directly with the MongoDB Java driver. Swapping the store, or how it's reached, means a new adapter implementing the same ports.
- **Who reads the stored data** (other than the aggregator, through the stored-data contract) is out of scope for this repo.
- **Cloud-host neutral.** The worker runs on AWS Lambda today. All business logic lives in a host-neutral `core` module, so moving to another host means adding a host module, not changing `core`.

## How it runs

The worker is one **AWS Lambda function outside any VPC**. Lambda's own network gives it outbound internet access to GitHub, the AWS APIs (SQS, Secrets Manager) and MongoDB Atlas (TLS, with the Atlas IP access list open to all addresses and a least-privilege database user for this worker per environment). Nothing runs between invocations. One function serves three triggers:

1. **Fan-out (daily).** EventBridge Scheduler invokes the `live` alias with `{"mode": "fan-out"}`. It reads every tenant's source configuration and the job executions, and publishes one ingest work-item message per *tenant × repo* covering a UTC date range to the **collector queue**, each with its own new correlation ID. The range runs from the day after the latest collected `periodEnd` (job executions with `collectedAt`) up to yesterday, so on a healthy run it's just yesterday. A failed run folds into the next day's range. The range start never reaches back further than the 7-day recovery window. For GitHub, the payload carries the repo URL, and the job pulls the PRs **merged within the date range (UTC)**. Fan-out never publishes aggregate work items.
2. **Work item (queue).** An SQS event source mapping from the **collector queue** to the `live` alias with **batch size 1** and **maximum concurrency 5**. Each invocation handles one ingest message and routes it using the `collector` field. A message whose `jobType` isn't `ingest` is rejected. The pollers stop receiving while 5 invocations are running, so waiting messages stay in the queue without using up retries. The aggregator has its own queue and its own cap of 5.
3. **Health check (deploy smoke test).** The pipeline invokes the new version with `{"mode": "health-check"}`. It confirms the version started, resolved its configuration and secrets, and got an answer from Atlas through `DataStoreHealth`. It reads and writes no stored data and calls no external sources.

Each published version uses **SnapStart** for fast Java cold starts. Anything that mustn't be frozen into the snapshot (the MongoDB client and its connections, secrets, random seeds) is created lazily on the first invocation after restore.

**Ingest** pulls the source data for its UTC date range (for GitHub, PRs merged in that range), curates it, and stores it in Atlas. On success it publishes a chained `aggregate` work item for the same tenant, repo, date range and correlation ID to the aggregator queue. Ingest never computes metrics. Each chain is recorded as one job execution keyed by its correlation ID (tenant, source, source unit, period, `status`, `collectedAt`, `aggregatedAt`): ingest moves it through `COLLECTING` → `COLLECTED` (or `COLLECTION_FAILED`/`COLLECTION_REJECTED`) and sets `collectedAt` once on success, before publishing the chained aggregate; the aggregator records aggregation on the same document. `collectedAt` present is the only thing anything relies on (fan-out's next range); the rest is informational. Job executions never control a running job.

The "delta" is the date range after the latest collected `periodEnd`, as recorded in job executions. `collectedAt` is not a watermark: it says when, `periodEnd` says which dates. Each work item's result depends only on its tenant, source unit and date range.

### Work-item message envelope

Every message uses the same envelope, whatever queue carries it. Collector-specific details go in `payloadString`, a **stringified JSON** document parsed by that collector's own payload class.

```json
{
  "tenantId": "6b0480d6e2f81b78584bc4d6",
  "correlationId": "5f1d2c7e-3a9b-4e8f-9c61-2b7d0e4a8f13",
  "collector": "github",
  "jobType": "ingest",
  "payloadString": "{\"repoUrl\": \"https://github.com/<owner>/<repo>\"}",
  "periodStart": "2026-12-01",
  "periodEnd": "2026-12-01"
}
```

| Field | Meaning |
|---|---|
| `tenantId` | The tenant's `ObjectId` (the `_id` of its document in `tenants`, the collection `opex-web-api` owns), as 24 hexadecimal characters; held and logged in lowercase. Required on every message, and carried into every read, write and log line. Stored as an `ObjectId`. |
| `correlationId` | Optional UUID identifying one work-item chain. Fan-out creates a new one for each ingest work item it publishes; ingest copies its value onto the chained aggregate. Retries and redeliveries keep it. If it's absent or not a UUID, the worker derives one from the message ID before doing anything else, so redeliveries get the same one. It's the job execution's key and logged on every work-item log line. Tracing only; never used to decide, lock or deduplicate work. |
| `collector` | Enum. Which collector handles the message: `github` first, then `jira`, `sonarqube`, `pagerduty`, and so on. Unknown values reject the message straight to the dead-letter queue. |
| `jobType` | Enum: `ingest` (consumed from the collector queue by this worker) or `aggregate` (consumed from the aggregator queue by `opex-aggregator-worker`; this worker only publishes it, chained after a successful ingest). A value other than `ingest` arriving on the collector queue rejects the message straight to the dead-letter queue. |
| `payloadString` | Stringified JSON with the collector's own payload. For GitHub it holds the repo URL (the field name `repoUrl` is illustrative until the spec defines it). |
| `periodStart` / `periodEnd` | ISO dates (`yyyy-MM-dd`), UTC. Both are **inclusive**, so a single day has the same start and end. Parse them as `LocalDate`. `periodEnd` must be before today (UTC) and the range at most 7 days long (the recovery window); otherwise the message is rejected. |

Message shapes are defined by the **AsyncAPI spec at the repo root** (`asyncapi.yaml`). It is the contract, and code must match it, not the other way round. It describes the collector channel (the ingest message, owned here) and the aggregator channel (the aggregate message, **owned by `opex-aggregator-worker`** and copied here; refresh the copy when the aggregator's changes, and contract tests check this worker's aggregate records against it). Channels are transport-neutral, and each host's transport (SQS for AWS) is described as a binding. Message classes are hand-written Java records (no code generation). Tests assert that the classes and the spec stay in sync, so they can't drift.

The host entry point (on AWS, `LambdaEntryPoint` in the `aws` module) recognises the event (an SQS event, or a `{"mode": ...}` payload: `fan-out` from the schedule, or `health-check`) and calls the host-neutral inbound dispatcher in `core`: schedule tick, work item or health check. For an SQS event it hands the message to the dispatcher with its message ID, delivery attempt number (`ApproximateReceiveCount`) and lease. The dispatcher maps the message to a command, calls the ingest use case, and returns *succeeded*, *failed* or *rejected*:

| Outcome | What the host does |
|---|---|
| *succeeded* | Reports success, so the event source mapping deletes the message |
| *failed* | The dispatcher has already set a short retry delay through `WorkItemLease`; the host reports a batch item failure, so the message comes back after the delay |
| *rejected* | Sends the message to the dead-letter queue with its reason, then reports success so the original is deleted |

Neither the entry point nor the dispatcher holds business logic. See **Architecture** below.

## Tech stack

| Area | Choice |
|---|---|
| Language | Java 17 (Lambda `java17` runtime) |
| Build | Gradle with Kotlin DSL, using the wrapper (`./gradlew`); multi-module: `core`, `aws`. The Gradle daemon runs on Temurin JDK 17 everywhere (`gradle/gradle-daemon-jvm.properties`; Gradle downloads it if missing), so local and CI builds format and test identically |
| Packaging | One deployment artifact per host. AWS: a zip with a shaded JAR (zip, not a container image, so SnapStart works) |
| Base package | `com.sawsonh.opex.collector` |
| Secrets | Read through the `SecretProvider` interface. AWS host: AWS Secrets Manager holds the GitHub token (one shared PAT for all tenants, stored as plaintext, secret named by `OPEX_GITHUB_TOKEN_SECRET_NAME`), `opex/<env>/shared/mongodb` (a key-value secret with `mongodb-uri`, `mongodb-user`, `mongodb-pass` and `mongodb-database`: the environment's Atlas connection string, database user and database name, one secret shared by every opex service that uses Atlas; `<env>` is `local`, `qa` or `prod`) and future source credentials |
| Data access | Storage-neutral repository ports, implemented in `infrastructure/persistence/mongodb/` with the MongoDB Java driver (sync), connecting to Atlas directly |
| JSON | Jackson |
| Logging | SLF4J API in `core`. Each host binds it (AWS: Logback with JSON output to stdout, collected by CloudWatch Logs). Work-item log lines carry `tenantId`, `correlationId` and `messageId` as structured fields through the logging context (MDC) |
| AWS host libs (`aws` module only) | `aws-lambda-java-core`; AWS SDK for Java v2, latest release (never v1): SQS, Secrets Manager |
| Tests | JUnit 5, AssertJ, Mockito; WireMock for external HTTP APIs |
| Integration tests | Testcontainers: MongoDB for the persistence adapter in `core`; MiniStack for SQS/Secrets Manager in the `aws` module |
| Architecture tests | ArchUnit (layer dependencies, MongoDB containment and vendor-neutral naming inside `core`) |
| Dependency injection | Constructor injection, wired by hand in the composition roots (no Spring) |
| Formatting | Spotless with google-java-format 1.28.0 (pinned; the last version that runs on JDK 17) |
| Infra as code | None in this repo. `opex-infra-cdk` provisions all cloud resources with CDK, including the IAM roles GitHub Actions assumes |
| CI/CD | GitHub Actions in `.github/workflows/`: Build → Test → Deploy → Smoke Test → Promote. PR commits → QA; commits to `main` → PROD |

## Architecture: Clean Architecture + DDD

The code follows Clean Architecture with Domain-Driven Design, SOLID and DRY. Host-neutral code lives in the `core` module, and cloud-specific code lives in one module per host. **Dependencies point inward only**:

```
aws (host)  ──▶  core wiring     ──▶  infrastructure  ──▶  application  ──▶  domain
(entry point,    (CoreWiring,         (neutral adapters,   (use cases,       (business model,
 cloud adapters,  AppConfig)           inbound dispatcher)  ports)            pure logic)
 AwsWiring)
```

| Layer | What lives here | May depend on |
|---|---|---|
| **domain** (`core`) | Entities, value objects and domain services: `TenantId`, `Period`, `PullRequest`. Pure Java, no I/O. | Nothing (JDK only) |
| **application** (`core`) | Use cases (`FanOutUseCase`, `IngestUseCase`), `JobExecutionRecorder`, and **ports**: the interfaces the use cases need, such as `SourceConfigRepository`, `GitHubPullRequestSource`, `GitHubPullRequestRepository`, `JobExecutionRepository`, `WorkItemPublisher`. | domain |
| **infrastructure** (`core`) | Host-neutral **adapters**: GitHub API client, the persistence adapter (MongoDB repositories, `DataStoreHealth`), the envelope DTOs and mappers, the inbound dispatcher (including correlation ID resolution and the logging context), the `WorkItemLease` interface, and the `SecretProvider` interface with its caching decorator. Each adapter has its own DTOs and mappers. | application, domain |
| **wiring** (`core`) | `AppConfig` (profile resolution) and `CoreWiring`, which builds every neutral adapter and use case from plain config values, a `SecretProvider` and a `WorkItemPublisher`. | everything in `core` |
| **host module** (`aws`) | The Lambda entry point and event recognition, SQS batch responses, cloud adapters that implement core interfaces (`SqsWorkItemPublisher`, which picks the collector or aggregator queue by job type; `SqsWorkItemLease`; `AwsSecretsManagerSecretProvider`), SnapStart restore handling, and the host composition root (`AwsWiring`), which builds cloud SDK clients and calls `CoreWiring`. | `core`, that cloud's SDKs |

### Layout

```
asyncapi.yaml                         # Work-item contract: collector channel (owned) + aggregator channel (copy); SQS as the AWS binding
settings.gradle.kts                   # includes :core and :aws
core/
  src/main/java/com/sawsonh/opex/collector/
    domain/
      model/        # Entities + value objects (TenantId, Repo, Period, PullRequest)
    application/
      port/in/      # Use case interfaces (FanOutUseCase, IngestUseCase)
      port/out/     # Interfaces the use cases need (GitHubPullRequestSource, *Repository, WorkItemPublisher)
      usecase/      # Use case implementations; collector-specific steps behind interfaces
      execution/    # JobExecutionRecorder
    infrastructure/
      inbound/      # Host-neutral dispatcher: schedule tick, work item (correlation ID, outcome, retry delay), health check; WorkItemLease
      messaging/    # Envelope DTOs and envelope<->command mappers (transport-neutral)
      github/       # GitHub adapter: client, dto/, mapper/; implements GitHubPullRequestSource
      persistence/  # The only place that knows the data is in MongoDB
        DataStoreHealth.java  # Neutral: check health (used by the health check)
        mongodb/      # Repositories implementing the storage ports (Java driver), document/ (DTOs), mapper/,
                      # collection names, lazily created MongoClient
      secrets/      # SecretProvider interface + caching decorator (no vendor SDK)
    wiring/
      AppConfig.java          # Typed config for the active profile (LOCAL/QA/PROD)
      CoreWiring.java         # Builds neutral adapters and use cases
  src/main/resources/config/  # application-local.yaml, application-qa.yaml, application-prod.yaml
  src/test/java/...           # Mirrors main, plus ArchUnit layer and naming tests
  src/test/resources/fixtures/ # Recorded API responses per source
aws/
  src/main/java/com/sawsonh/opex/collector/aws/
    LambdaEntryPoint.java     # Handler: recognises SQS events and mode payloads (fan-out, health-check), calls the dispatcher, builds batch responses
    LocalPoller.java          # LOCAL only: drives LambdaEntryPoint from MiniStack's collector queue (poll) or runs one fan-out (fan-out)
    messaging/                # SqsWorkItemPublisher (queue by job type), SqsWorkItemLease (retry delay), dead-letter send
    secrets/                  # AwsSecretsManagerSecretProvider
    AwsWiring.java            # Host composition root: AWS SDK clients, endpoint override, calls CoreWiring once per environment
  src/main/resources/config/  # aws-local.yaml, aws-qa.yaml, aws-prod.yaml (host-only settings such as the endpoint override; no queue URLs or secret names)
  src/test/java/...
.github/workflows/
  pull-request.yml            # PR commits: build, test, deploy QA, smoke test, promote QA
  main.yml                    # Commits to main: build, test, deploy PROD, smoke test, promote PROD
  deploy-aws-lambda.yml       # Reusable: code upload, version publish, smoke test, alias promotion
```

Adding Jira later means a new `core/.../infrastructure/jira/` adapter, possibly a new port in `application/port/out/`, its `raw_jira_tickets` document shape, and a line in `CoreWiring`. Domain and use case code shouldn't need to change, except to add genuinely new business concepts. The matching metrics are a change in `opex-aggregator-worker`.

Replacing MongoDB, or reaching it another way (for example through a System API), means a new set of repositories implementing the same ports, chosen in `CoreWiring`. Ports, use cases and domain don't change.

Adding another host later means a new module with its own entry point, queue trigger handling, cloud adapters (for example a Service Bus `WorkItemPublisher` and a Key Vault `SecretProvider`), wiring class, AsyncAPI binding and deploy workflow. `core` doesn't change.

### Architecture rules

- **Dependency rule.** `domain` imports nothing from the other layers and no framework classes (no cloud SDK, MongoDB, Jackson or host types). `application` imports only `domain`. ArchUnit tests enforce this, and a failing ArchUnit test is a real failure.
- **Core is host-neutral.** `core` has no dependency on any cloud SDK or host library (`software.amazon..`, `com.amazonaws..`, `com.azure..`, `com.microsoft.azure..`). Gradle module boundaries make this a compile error, and ArchUnit checks it as well. The MongoDB Java driver is not a cloud SDK and belongs in `core`, inside the persistence adapter.
- **Storage stays in the persistence adapter.** Nothing outside `infrastructure/persistence/` (except `CoreWiring`) references MongoDB driver or BSON types, or knows about collections, documents or filters. Repository ports take and return domain types only, and their names and methods describe what's stored, not how (`latestSucceededPeriodEnds(...)`, not `find(filter)`). ArchUnit enforces this.
- **Name interfaces for their role, not a vendor.** Interfaces, ports and the packages that hold them in `core` describe what they do (`SecretProvider`, `WorkItemPublisher`, `WorkItemLease`, `JobExecutionRepository`), never the technology behind them (no `SecretsManager*`, `Sqs*`, `Lambda*`, `EventBridge*`, `Mongo*` or `Azure*` interfaces). Only concrete implementations and their adapter packages carry the technology name (`AwsSecretsManagerSecretProvider`, `SqsWorkItemPublisher`, `MongoJobExecutionRepository` in `persistence/mongodb/`). ArchUnit enforces this for interfaces in `core`. GitHub, Jira and similar names are allowed in collector-specific ports, adapters and payloads (`GitHubPullRequestRepository`, `GitHubPullRequestSource`), because they name business data sources, not hosting or storage. The domain model they return (`PullRequest`) stays source-neutral, so another code host could reuse it.
- **Depend on interfaces.** Use cases depend on ports, never on concrete adapters. Adapters implement ports.
- **Constructor injection only.** Dependencies arrive through constructors as `final` fields. No `new` of collaborators inside business code, no static singletons, no service locators. Wiring happens only in the composition roots (`CoreWiring` and the host's wiring class). It's plain hand-written Java, with no reflection-based DI container such as Spring, to keep startup fast. If wiring outgrows that, Dagger 2 (compile-time) is the allowed upgrade.
- **Credentials and config only enter through the composition roots.** The host wiring (`AwsWiring`) reads `AppConfig`, its host config and the host's environment variables (secret names, queue URLs), builds the host's `SecretProvider`, and passes it and the secret names to `CoreWiring`. `CoreWiring` resolves secrets (the GitHub token from the secret named by `OPEX_GITHUB_TOKEN_SECRET_NAME`, and `mongodb-uri`, `mongodb-user`, `mongodb-pass`, `mongodb-database` from the secret named by `OPEX_MONGODB_SECRET_NAME`) and passes them as constructor parameters to the clients that need them. `SecretProvider` is used only by composition roots. Use cases and adapters never see it. Nothing else reads environment variables or the secret store.
- **Build once per execution environment, connect after restore.** The object graph is built once per Lambda execution environment and reused across invocations. Under SnapStart, secrets are resolved and the MongoDB client is created lazily on first use after restore, never during snapshot initialisation.
- **DTOs stay in their adapter.** GitHub JSON shapes, MongoDB documents, the message envelope and host event types are DTOs inside their adapter package. Mappers in that adapter convert DTO ⇄ domain at the boundary. A DTO never appears in a port signature or a domain/application class.
- **Rich domain, thin edges.** Validation and invariants live in value objects and entities (for example, `Period` rejects end before start). The entry point, inbound dispatcher and adapters hold no business rules.
- **SOLID.** One reason to change per class. New collectors are added by new implementations, not by growing `switch` statements in use cases (a single routing map in the inbound dispatcher is fine). Keep interfaces small and specific to the consumer.
- **DRY, but not across boundaries.** Share code within a layer (for example a common retry/backoff helper in infrastructure, a shared range-replace helper in `persistence/mongodb/`). Don't reuse a DTO as a domain model just to avoid a mapper. That duplication is intentional. Don't share code with `opex-aggregator-worker` through a library either; the two repos meet only at the message contract and the stored-data contract.

### Testing by layer

- **domain:** plain unit tests, no mocks needed.
- **application:** use cases tested with in-memory fakes of the ports.
- **infrastructure (`core`):** GitHub adapter tests against WireMock; MongoDB repository tests against a MongoDB Testcontainer; mapper tests. The inbound dispatcher is tested with fakes of the use cases.
- **host (`aws`):** entry-point tests (event recognition, outcomes → success / batch item failure / dead-letter send), adapter tests against MiniStack (SQS, Secrets Manager) via Testcontainers, including that each job type goes to its queue.
- **architecture:** ArchUnit tests for the dependency rule, host neutrality, MongoDB containment, vendor-neutral interface naming and DTO containment.
- **contract:** envelope and payload records validated against `asyncapi.yaml`, for both the ingest message and the copied aggregate message.

## CI/CD

GitHub Actions runs every pipeline. Each run goes **Build → Test → Deploy → Smoke Test → Promote**. This repo deploys only the collector function; `opex-aggregator-worker` deploys the aggregator from its own repo.

| Trigger | Workflow | Deploys to |
|---|---|---|
| Commits on a pull request | `pull-request.yml` | QA (shared) |
| Commits to `main` (squash-merged PRs) | `main.yml` | PROD (automatic, no approval gate) |

- **Build:** compile, Spotless check, build the deployment zip.
- **Test:** unit, architecture, contract and Testcontainers integration tests (Docker is available on GitHub-hosted runners).
- **Deploy (AWS):** authenticate with **GitHub OIDC**, assuming the environment's IAM role. No long-lived AWS keys are stored in GitHub. Upload the zip as the function's code and publish a new version. Never change the function's configuration (memory, timeout, environment variables, role) in the pipeline: `opex-infra-cdk` owns it, and each published version picks up its current values.
- **Smoke test:** invoke the new version with `{"mode": "health-check"}`.
- **Promote:** only if the smoke test passed, point the `live` alias at the new version. If it failed, `live` stays where it was and the run fails. The schedule and the event source mapping invoke `live` only.
- **Shared QA:** all PRs deploy to the same QA environment, so the latest PR deploy wins. A per-environment `concurrency` group queues deploys so they never overlap.
- **Fork PRs** get no OIDC token, so they run Build and Test only and skip Deploy, Smoke Test and Promote.
- Per-environment values (role ARN, region, function name) are stored as GitHub Environment variables (`qa`, `prod`), set to match what `opex-infra-cdk` provisions. Never hard-code them in workflows.

### Branching and merging

- **No direct commits to `main`.** Every change reaches `main` through a pull request. Branch protection on `main` requires a PR and passing checks.
- **Squash merge only.** Each PR lands on `main` as a single commit, so each commit to `main` (and each PROD deploy) corresponds to one PR. Merge commits and rebase merges are disabled.
- **Branch names:** `feature/<short-description>`, where the description is lowercase kebab-case (for example `feature/cloud-agnostic-host-and-github-actions`). Use this prefix for every change, including fixes and docs.
- The squash commit title is the PR title, so write PR titles as clear one-line summaries of the change.

## Commands

```bash
./gradlew build             # compile, unit tests, format check (all modules)
./gradlew test              # unit tests only
./gradlew spotlessApply     # auto-format
./gradlew integrationTest   # Testcontainers tests with MongoDB and MiniStack (needs Docker)
./gradlew :aws:lambdaZip    # deployment zip for the AWS host
```

Keep this section accurate as tasks are added.

## Rules for agents

**Never**
- Deploy from your session. Don't run `cdk deploy`, `aws lambda update-function-code`, `aws lambda invoke` against a real account or similar, and don't call real cloud accounts. Deployment happens only through the GitHub Actions workflows.
- Add CDK stacks or other provisioning code here. Infrastructure belongs in `opex-infra-cdk`. If a change needs new cloud resources, IAM permissions, OIDC trust, GitHub Environment variables or function environment variables, say so in the PR so `opex-infra-cdk` and GitHub settings can be updated.
- Call live external APIs (GitHub, Jira, etc.) or a real Atlas cluster from unit or integration tests. Use WireMock with recorded fixtures and the MongoDB Testcontainer.
- Let MongoDB leak out of `infrastructure/persistence/`: no MongoDB driver or BSON types, collection names or query shapes in ports, use cases, domain or other adapters.
- Commit secrets, tokens, connection strings or tenant data. The GitHub PAT, the Atlas connection string and other credentials are predefined in the host's secret store and are read at runtime only. Cache them in memory for the life of the execution environment, never on disk, in environment variables or in a SnapStart snapshot.
- Write to the tenant configuration collection or `tenants`. `opex-web-api` owns both.
- Read `tenants`, or filter work by a tenant's `type`. Every tenant with configured source units is collected the same way.
- Compute metrics, or write `daily_metrics`. `opex-aggregator-worker` owns both.
- Log tokens, connection strings, request headers with auth, or raw payloads that may contain personal data.
- Commit or push to `main` directly. Every change reaches `main` through a pull request from a `feature/<kebab-case-description>` branch, merged with **squash merge** only (see **Branching and merging**).
- Change the AsyncAPI contract in a breaking way. Add new fields as optional, or add a new message version. Change the aggregate message only by copying the aggregator's version.
- Change a shared shape (`raw_*` and `job_executions` document shapes) in a breaking way. Add fields; don't rename, remove or retype them.
- Import a cloud SDK or host library into `core`, or name a `core` interface after a vendor technology.

**Always**
- **Make processing idempotent by replacing the range.** Queues deliver at least once, and a range may be re-run, so processing the same message twice must leave the data exactly as processing it once. `raw_*` are time-series collections, which support neither upserts nor unique indexes: a work item deletes the tenant's items for its source unit and date range, then inserts the curated items. Never insert into `raw_*` without first deleting the range. Job executions use conditional updates on the correlation ID.
- **Report per-message outcomes.** The inbound dispatcher returns *succeeded*, *failed* (transient: set a short retry delay and retry, up to 3 retries) or *rejected* (can never succeed: send straight to the dead-letter queue without retrying) for each message, and the host acts on it (on AWS: success, batch item failure, or dead-letter send then success).
- **Respect the concurrency limit.** At most 5 ingest work items run at once, enforced by the collector queue's event source mapping with maximum concurrency 5 and batch size 1. Never raise it, and never process more than one work item per invocation.
- **Keep work inside the function timeout.** A work item must finish well within the function timeout, and the queue's visibility timeout stays above it, so there's no lease heartbeat. Prefer smaller work items over long-running ones.
- **Keep tenants isolated.** Every query, write, cache key and log line carries the tenant ID. Never mix tenants in one work item.
- **Respect source rate limits.** Handle GitHub's rate-limit headers and 403/429 with exponential backoff, capped at about 10 seconds of total waiting per work item. If the request still fails, fail the work item so the queue redelivers it. Never sleep until a rate limit resets.
- **Carry the correlation ID.** Fan-out generates one per published ingest work item; ingest copies it onto the chained aggregate; a work item received without one gets one derived from its message ID before anything else. The inbound dispatcher puts the tenant ID, correlation ID and message ID in the SLF4J MDC for the duration of the work item and clears them afterwards, so every log line includes them in the JSON output. Use cases and adapters don't pass them around for logging. Create correlation IDs per work item, never during SnapStart initialisation.
- **Record job executions.** Each work-item chain has one shared job execution document keyed by its correlation ID, holding tenant, collector, source unit, `periodStart`, `periodEnd`, `status`, `collectedAt` and `aggregatedAt`. This worker creates it and writes only the collection fields: `COLLECTING`, `COLLECTION_FAILED`, `COLLECTION_REJECTED`, `COLLECTED`, and `collectedAt` (set once, before publishing the chained aggregate). Statuses only move forward: never overwrite `COLLECTED` with a collection status, or any aggregation status. If `collectedAt` is already set, skip collection and only publish the chained aggregate. The record is otherwise informational. Never use it to lock or gate execution.
- **Document the shared shapes.** The `raw_*` document shapes the aggregator reads, and the shared `job_executions` document, are documented in the persistence design. Changes to them are flagged in the PR for a matching change in `opex-aggregator-worker`.
- **Use UTC** everywhere for timestamps and time windows (`Instant`, never `LocalDateTime` for event times).
- **Add a new source the same way as GitHub:** an adapter in `core/.../infrastructure/<source>/` with its own DTOs and mappers, implementing an application port; a `collector` enum value and payload in the AsyncAPI spec; its `raw_<vendor>_<vendor events>` document shape documented in the persistence design; wiring in `CoreWiring`; and fixture-based tests.
- **Add a new host the same way as AWS:** a new module with its entry point, queue trigger handling, cloud adapters implementing `core` interfaces, a host composition root that calls `CoreWiring`, an AsyncAPI binding and a deploy workflow. No changes to `core`.
- Run `./gradlew build` before saying a change is done, and report failures honestly.

## Environments and profiles

The app runs under one of three profiles, chosen by the `OPEX_PROFILE` environment variable (`LOCAL`, `QA` or `PROD`). Each profile loads its own core config file from `core/src/main/resources/config/`, and the host loads its matching host config file.

| Profile | Where it runs | Config | Database |
|---|---|---|---|
| `LOCAL` | Your machine, with MiniStack and the Atlas free-tier cluster | `application-local.yaml` + `aws-local.yaml` | `opex_local` |
| `QA` | QA environment (AWS today), deployed by PR workflows | `application-qa.yaml` + `aws-qa.yaml` | `opex_qa` |
| `PROD` | PROD environment (AWS today), deployed by `main` workflow | `application-prod.yaml` + `aws-prod.yaml` | `opex_prod` |

- **Profile handling lives only in the composition roots.** `AppConfig` resolves the profile once and loads that profile's file. The wiring classes pass plain values (secret names, endpoints) to the adapters. Domain, application and adapter code never check which profile is active.
- **Fail fast.** A missing or unknown `OPEX_PROFILE`, or a missing required setting, stops startup with a clear error. There's no silent default to PROD.
- **Each environment has its own database** on the one Atlas cluster: `opex_local`, `opex_qa` or `opex_prod`, named by `mongodb-database` in the environment's MongoDB secret. No environment variable or config file names it. Collection names are the same in every environment and carry no environment prefix, for example `raw_github_prs` in `opex_qa`. Ingest writes curated source data to `raw_<vendor>_<vendor events>` (`raw_github_prs`, `raw_sonarqube_projects`, `raw_pagerduty_incidents`, `raw_jira_tickets`), and job executions go to `job_executions`. The MongoDB client is bound to that database in one place in the persistence adapter; any database name in `mongodb-uri` is ignored. The aggregator uses the same database, so both workers in one environment see the same collections, including the shared `job_executions`.
- **Environment variables.** Every profile reads the same variables; a missing one stops startup:

  | Variable | Holds |
  |---|---|
  | `OPEX_PROFILE` | `LOCAL`, `QA` or `PROD` |
  | `OPEX_MONGODB_SECRET_NAME` | Name of the shared MongoDB secret (by convention `opex/<env>/shared/mongodb`) |
  | `OPEX_GITHUB_TOKEN_SECRET_NAME` | Name of the GitHub token secret |
  | `OPEX_COLLECTOR_QUEUE_URL` | Collector queue |
  | `OPEX_COLLECTOR_DLQ_URL` | Collector dead-letter queue (explicit dead-letter sends) |
  | `OPEX_AGGREGATOR_QUEUE_URL` | Aggregator queue (chained aggregate work items) |

  `opex-infra-cdk` sets them in QA and PROD. For LOCAL, `opex-infra-cdk`'s `local/start.sh up` provisions MiniStack, builds this repo and runs `LocalPoller poll` with them set; `local/start.sh collect` there runs a fan-out.
- **Queue addresses** are host configuration: `AwsWiring` reads them from the environment variables above and gives them to `SqsWorkItemPublisher` and the dead-letter sender. LOCAL creates all three queues in MiniStack.
- **Config files hold no secrets.** Credentials always come from the host's secret store through `SecretProvider` (the GitHub token, `opex/<env>/shared/mongodb`), in every profile:
  - **QA / PROD (AWS):** real AWS Secrets Manager in that environment's account. `opex/<env>/shared/mongodb` is the environment's one shared Atlas secret, used by every opex service that reaches Atlas.
  - **LOCAL:** **MiniStack** running as a local Docker container emulates Secrets Manager and SQS. `aws-local.yaml` sets the AWS endpoint override to MiniStack, and `AwsWiring` applies it to every AWS SDK client; the region is `AWS_REGION`, as in QA and PROD. No other code knows it's talking to MiniStack. `opex-infra-cdk` provisions the local queues and secrets (including `opex/local/shared/mongodb` with its four keys for the Atlas free-tier cluster, `mongodb-database` set to `opex_local`) from its git-ignored `.env`; never commit their values. LOCAL uses the `opex_local` database, so it never touches QA or PROD data.
- Cloud accounts, regions, and the Atlas cluster, databases, users and network access are set outside this repo (`opex-infra-cdk` and the Atlas project). Never guess or hard-code them here.

## Decided

- Base package: `com.sawsonh.opex.collector`
- Build: Gradle (Kotlin DSL), multi-module: host-neutral `core` plus one module per cloud host (`aws` today)
- Host neutrality: `core` has no cloud SDK or host-library dependency; interfaces are named for roles, implementations for technologies
- Split: ingest runs here; aggregate runs in `opex-aggregator-worker`. Each has its own function, queue, dead-letter queue, concurrency cap of 5 and pipeline
- Hosting (AWS): one Lambda function outside any VPC, Java 17, zip packaging, SnapStart on published versions
- Triggers: EventBridge Scheduler (fan-out), SQS event source mapping on the collector queue (ingest work items), direct invocation by the pipeline (health check), all on the `live` alias except pipeline invocations of the new version
- Data access: storage-neutral repository ports; MongoDB only inside the persistence adapter, which uses the MongoDB Java driver against Atlas directly
- Atlas network access: IP access list open to all addresses; TLS plus the environment's database user; connection string, user and database name in the secret store as `opex/<env>/shared/mongodb` (`mongodb-uri`, `mongodb-user`, `mongodb-pass`, `mongodb-database`), one secret per environment shared by every opex service
- Infrastructure: provisioned with CDK in `opex-infra-cdk`, not this repo
- Profiles: `LOCAL`, `QA`, `PROD` via `OPEX_PROFILE`; one database per environment on one cluster (`opex_local`, `opex_qa`, `opex_prod`), with the same collection names in each
- Collection naming: ingest → `raw_<vendor>_<vendor events>`; job executions → `job_executions`; no environment prefix
- Collection ownership: this worker owns the `raw_*` document shapes; the `job_executions` document is shared and defined identically in both repos; the aggregator owns `daily_metrics`.
- Shared shapes: envelope (each queue's consumer owns its contract), `raw_*` documents (owned here), job execution document (identical in both repos); each repo has its own copy with contract tests; additive changes only
- Tenant source configuration: MongoDB Atlas, owned and written by `opex-web-api` (read-only here)
- Tenant IDs: the tenant's `ObjectId` (its `_id` in `tenants`, owned by `opex-web-api`); 24 lowercase hex characters in messages, logs and `prKey`, stored as `ObjectId`
- GitHub auth: one shared PAT stored as plaintext in the host's secret store (AWS Secrets Manager on AWS, named by `OPEX_GITHUB_TOKEN_SECRET_NAME`), read through `SecretProvider`. Tenants never see it.
- Secrets: `SecretProvider` is a neutral interface in `core`, used only by composition roots
- Raw data: `raw_*` are time-series collections, created outside this repo; one document per finished item, time field = when it finished, meta field = tenant + source unit
- Idempotency: each work item replaces its range in `raw_*` (delete, then insert); no upserts, no unique indexes, no separate idempotency store
- AsyncAPI spec: `asyncapi.yaml` at the repo root, transport-neutral channels with SQS as the AWS binding; the consumer owns each message (ingest here, aggregate in `opex-aggregator-worker`, copied here); message classes written by hand, with sync tests
- Ingest: pulls and curates a UTC date range, then publishes a chained aggregate work item for it, with the same correlation ID, to the aggregator queue
- Correlation ID: `correlationId` in the envelope (optional), created by fan-out per work item, carried from ingest to its chained aggregate, derived from the message ID on receipt when missing or malformed, the job execution's key and logged on every work-item line (MDC)
- Job executions: `job_executions` collection, one document per work-item chain keyed by correlation ID, with forward-only `status`, `collectedAt` (set once; the success signal) and `aggregatedAt` (the aggregator's)
- Recovery: daily fan-out publishes per tenant × repo one ingest range, from the day after the latest collected `periodEnd` to yesterday, capped by the recovery window. It publishes no aggregate work; aggregates are chained only from successful ingests, and a failed aggregate is recovered from the aggregator's dead-letter queue. The aggregator has no schedule
- Rate limits: exponential backoff capped at ~10 s, then fail the work item for redelivery
- Concurrency: at most 5 concurrent ingest work items: event source mapping with batch size 1 and maximum concurrency 5 (the aggregator's 5 is separate)
- Retries: up to 3 retries for transient failures (4 attempts total; SQS `maxReceiveCount` 4), each after a short retry delay set by the worker; work items that can never succeed go straight to the dead-letter queue
- Lease: no heartbeat; queue visibility timeout 6 × the function timeout
- Recovery window: 7 days (per-profile setting)
- Consumers of the stored data, other than the aggregator, are out of scope
- CI/CD: GitHub Actions, Build → Test → Deploy → Smoke Test → Promote; PR commits → shared QA, commits to `main` → PROD automatically
- Branching: no direct commits to `main`; PRs from `feature/<kebab-case-description>` branches, squash merge only
- Deploy (AWS): GitHub OIDC role per environment; upload code, publish a version, smoke-test that version, then move the `live` alias to it
- Ownership: `opex-infra-cdk` owns the function's configuration, alias, event source mapping and schedule; the pipeline owns the code, versions and the alias's target
- Smoke test: health-check invocation that reaches Atlas and touches no data
- Process: spec-driven development with the `linked-intent-dev` skill (mandatory)

## LID
- Mode: Full
- Version: 1.3.0

## Linked-Intent Development (MANDATORY)

**Consult the `linked-intent-dev` skill for ALL code changes.** All changes flow through the arrow of intent in one direction:

```
HLD → LLDs → EARS → Tests → Code
```

- **New features and refactors**: full six-phase workflow (HLD check → LLD check/draft → EARS → intent-narrowing edge audit → tests-first → code).
- **Bug fixes**: walk the arrow like any other change — find where behavior diverged from intent and cascade from there. No short-circuit.
- **If unsure**: use the full workflow.

Stop after each phase for user review. **Docs carry current intent, written to be read cold** — write each doc as if authored fresh today, from current intent alone: no narration of how it changed, no meaning that needs the conversation that produced it, no rebuttals to questions only a past discussion raised. Rationale, considered alternatives, and constraints a fresh author would independently write stay; record rejected alternatives and why in the LLD's Decisions & Alternatives table, not as asides in body prose.

**Memory vs. intent.** Before saving durable project knowledge to agent or tool memory, test whether it is project *intent* — would a fresh agent, in any tool, next session, need it to build this system correctly? If yes, record it in the arrow (HLD / LLD / EARS / decision doc), which travels and cascades — not in private, per-tool memory, where intent escapes the arrow. Knowledge about the user or how they like to work stays in memory.

### Navigation

| What you need | Where to look |
|---|---|
| High-level design | `docs/high-level-design.md` |
| Design tree (sub-HLDs, LLDs, their specs) | `docs/intent/` — one folder per node |
| EARS specs | beside each design doc as `{node}-specs.md` in the node's folder under `docs/intent/` |
| Decision docs | `docs/decisions/` (project-level) and `docs/intent/<segment>/decisions/` |

### Terminology

- **HLD**: High-Level Design — single project-level doc at `docs/high-level-design.md`.
- **LLD**: Low-Level Design — detailed component design doc in `docs/intent/`. The design layer is a recursive tree: the root is the HLD, leaf LLDs own EARS, and a component deep enough to outgrow one doc becomes a sub-HLD (HLD-shaped, owns no EARS) with children beneath it. "HLD" and "LLD" are roles by position; depth-2 (one HLD over flat leaf LLDs) is the default.
- **EARS**: Easy Approach to Requirements Syntax — structured one-line requirements beside each design doc as `{node}-specs.md` in the node's folder under `docs/intent/`. IDs are path-concatenated — the root-to-leaf path of the owning segment plus a number — so a prefix grep gathers a subtree. Markers: `[x]` implemented, `[ ]` active gap, `[D]` deferred.
- **Arrow**: the unidirectional chain from vision to code (HLD → LLDs → EARS → Tests → Code). Strictly a DAG of intent.
- **Arrow segment**: the territory owned by one leaf LLD — the LLD itself plus the specs, tests, and code that cite its EARS IDs. The boundary is the leaf prefix. Within-segment cascade is free; across-segment cascade pauses.
- **Cascade**: propagating a change downstream through the arrow so adjacent levels stay coherent.

### Code annotations

Annotate code and tests with `@spec` comments citing EARS IDs:

```
// @spec AUTH-UI-001, AUTH-UI-002
```

Place the annotation at the *entry point of the behavior's implementation graph* — the topmost function or module owning the specified behavior, not every helper. When a behavior spans multiple subsystems (UI + API + database, for example), annotate at the entry point in each subsystem. Tests follow the same rule: annotate the test that directly exercises the spec, not every inner assertion.
