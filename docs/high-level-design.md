# High-Level Design: opex-collector-worker

## Problem

Engineering leaders want operational excellence reporting (PR cycle time, time to first engagement, PR complexity and similar measures) across the tools their teams already use. The raw data is spread across external systems (GitHub first, then Jira, SonarQube, PagerDuty), each with its own API, rate limits and data shapes. Someone has to pull that data on a schedule, curate it, and turn it into a consistent analytical model per tenant.

## Approach

Operational excellence data flows through two workers, each with its own repo, function, queue and concurrency limit:

| Worker | Repo | Jobs | Listens on |
|---|---|---|---|
| Collector | `opex-collector-worker` (this repo) | Daily fan-out; **ingest**: pull from the source, curate, store | Collector queue |
| Aggregator | `opex-aggregator-worker` | **Aggregate**: compute daily metrics from curated data | Aggregator queue |

This repo is the collector. It packages one AWS Lambda function that runs a daily fan-out and one kind of job, **ingest**:

- **Fan-out:** a daily schedule reads every tenant's source configuration (owned and written by `opex-web-api`, read-only here) and the job execution history of both workers. It then publishes, per *tenant × source unit* that still needs work, an **ingest** work item to the collector queue and, when an ingest succeeded but its aggregate didn't, an **aggregate-only recovery** work item to the aggregator queue. Each covers an inclusive UTC date range and gets its own new **correlation ID**. A source unit is one repo for GitHub.
- **Ingest:** for one work item, pull from the source everything in its date range (for GitHub, the PRs merged in that UTC range, with their reviews, comments, commits and size), curate it, and upsert it. When it succeeds, ingest publishes a **chained aggregate** work item for the same tenant, source unit, date range and correlation ID to the aggregator queue.

The collector is therefore the only producer of aggregate work items and the one component that decides what needs doing. It never computes metrics: `opex-aggregator-worker` consumes the aggregator queue, computes daily metrics and publishes nothing.

Each worker has its own scaling limit: up to 5 ingest work items and up to 5 aggregate work items run at the same time, and a backlog in one never holds up the other.

### Where it runs and how it reaches its data

The collector is a **Lambda function outside any VPC**. Lambda's own network gives it outbound internet access, so it reaches GitHub and future sources, the AWS APIs it calls (SQS, Secrets Manager), and **MongoDB Atlas** directly with the MongoDB Java driver over TLS. Only AWS services and the deploy pipeline invoke it.

Lambda outside a VPC has no fixed outbound IP address, so the Atlas project's IP access list allows all addresses (`0.0.0.0/0`). Access is protected by TLS and by the environment's database user. The environment's connection string, including that user's credentials, is a single `mongodb-uri` secret per environment, shared by every opex service that uses Atlas.

### One function, four triggers

| Mode | Invoked by | What it does |
|---|---|---|
| Fan-out | EventBridge Scheduler, daily | Publishes the day's ingest work items to the collector queue and aggregate-only recovery work items to the aggregator queue, then returns |
| Work item | The SQS event source mapping on the collector queue | Processes one ingest work item |
| Bootstrap | The deploy pipeline, by direct invocation | Creates the collections and indexes this worker declares, if they're missing |
| Health check | The deploy pipeline, by direct invocation | Confirms the new version can start, read its secrets and reach Atlas |

The entry point recognises the event shape (scheduler event, SQS event, or a `{"mode": ...}` payload) and calls the matching host-neutral dispatcher operation. Nothing runs between invocations, and Lambda scales to zero by itself.

### Date ranges

Each work item covers an inclusive UTC date range (`periodStart`..`periodEnd`). On a healthy run that range is a single day: yesterday. The "delta" for a source unit is the range from the day after its last successfully ingested date up to yesterday. It isn't a timestamp watermark. A work item's result depends only on its inputs (tenant, source unit, date range), so any range can be re-run at any time and produces the same stored result. Overlapping ranges are safe because stored data is keyed per PR and per metric-day, not per range.

### Correlation IDs

Every work-item chain carries a **correlation ID** (`correlationId`, a UUID), so one tenant × source unit × date range can be traced end to end across both workers, in job executions and in logs.

- **Created at fan-out.** The fan-out creates a new correlation ID for each work item it publishes: each ingest, and each aggregate-only recovery item. Work items from the same fan-out run don't share one.
- **Carried into the chained aggregate.** Ingest copies its work item's correlation ID onto the chained aggregate work item it publishes, so the ingest and the aggregate of a range share one ID. The aggregator keeps it.
- **Stable across delivery.** Retries and redeliveries of a message keep its correlation ID, because the ID is part of the message. A range re-published by a later fan-out (because it failed) is a new work item and gets a new correlation ID.
- **Supplied when missing.** A message without a correlation ID (for example one published by hand) is still valid. The worker generates a new one at the start of processing and uses it for that work item and for the chained aggregate it leads to.
- **Recorded and logged.** The correlation ID is stored on the work item's job execution and appears on every log line written for the work item (see **Logging**). Fan-out logs each work item it publishes with its correlation ID.

A message whose envelope can't be parsed has no readable correlation ID, so it's logged with its message ID only.

The correlation ID is for tracing only. Nothing uses it to decide, lock or deduplicate work: idempotency comes from natural-key upserts, and fan-out decides from `SUCCEEDED` periods.

### Job executions and recovery

Both workers record every work item they process as a **job execution** in one shared collection. There's one record per queue message, holding:

- the message ID;
- the correlation ID;
- the message's tenant, collector, job type, source unit and period;
- a **top-level status**;
- a list of attempts, each with a start time, end time and status.

The collector writes only records with job type `ingest`. The aggregator writes only `aggregate` records. The top-level status **never downgrades**. Once it's `SUCCEEDED`, nothing changes it, including a late or duplicate attempt that fails. `SUCCEEDED` is the only status anything relies on. Every other status reflects the latest attempt and is informational. Job executions never lock, gate or control a running job.

**Recovery is decided by the collector's fan-out.** For each tenant × collector × source unit, it finds the latest `periodEnd` among `SUCCEEDED` ingest executions and among `SUCCEEDED` aggregate executions, and publishes at most two work items:

- **ingest**, to the collector queue, for the range from the day after the latest ingested date up to and including yesterday, if that range isn't empty. On a healthy run this is just yesterday.
- **aggregate-only recovery**, to the aggregator queue, for the range from the day after the latest aggregated date up to the latest ingested date, if that range isn't empty. This happens only when an ingest succeeded but its chained aggregate didn't.

The range start never reaches back further than the **recovery window**, which is as far back as data is ever pulled. The window is a per-profile setting with a default of **7 days**. A source unit with no `SUCCEEDED` ingest yet, such as a newly configured repo, gets one ingest work item covering the whole window.

Because a whole range succeeds or fails together, a failed run is simply folded into the next day's range. If yesterday's ingest fails all its attempts, tomorrow's fan-out publishes a two-day range. No manual queue redrive is needed, and a day is never left behind by a later day succeeding. Only a source unit that fails for longer than the window loses its oldest days, and those need a manually published work item.

The aggregator's job execution records are part of the interface between the two workers: an aggregate only counts as done once the aggregator has recorded it `SUCCEEDED` with the right tenant, collector, source unit and period.

A range whose message is still waiting in a queue, or still running, when fan-out runs may be published again. That's harmless because processing is idempotent, and it's rare because a backlog normally clears well within a day.

### Concurrency, retries and dead-lettering

- **At most 5 ingest work items run at once.** The SQS event source mapping on the collector queue uses a batch size of 1 and a **maximum concurrency of 5**. Lambda's pollers stop taking messages from the queue while 5 invocations are running, so extra messages wait in the queue without being received and without using up their retries. This limit, together with the backoff below, keeps the shared GitHub budget under control. It's independent of the aggregator's own limit of 5, which doesn't touch GitHub. Fan-out and pipeline invocations don't count towards it.
- **No heartbeat.** A work item can never run longer than the function timeout, and the queue's visibility timeout is set above that timeout, so a message can't reappear while its invocation is still running. Extending the lease while working would add nothing.
- **Retries.** A work item that fails with a transient error (rate limit after backoff, network error, timeout, Atlas unavailable, the chained aggregate couldn't be published) is retried up to 3 times, so 4 attempts in all. Before reporting the failure, the worker sets the message's remaining lease to a short **retry delay** that grows with the attempt number, so the retry comes back in minutes rather than after the full visibility timeout. After the fourth attempt the queue moves the message to the collector's dead-letter queue. A work item whose invocation crashes or times out can't set its delay, so it comes back after the visibility timeout instead.
- **Explicit dead-lettering.** A work item that can never succeed (envelope can't be parsed, unknown `collector`, a `jobType` other than `ingest`, invalid payload or period, or a permanent source error such as a missing repo) is sent straight to the dead-letter queue with its rejection reason, without using up retries. The dispatcher reports it as *rejected*, which is different from *failed*. The host sends it to the dead-letter queue and reports success, so the event source mapping deletes the original message.

### Respecting source rate limits

All tenants share one GitHub PAT, so the GitHub rate limits are a shared budget. When GitHub signals a rate limit (403 or 429, primary or secondary), the GitHub adapter retries with exponential backoff, capped at about 10 seconds of total waiting per work item. If the request still fails, the work item fails and the queue redelivers it later. An invocation never sleeps for long stretches waiting for a limit to reset. Work items are small (one repo, normally one day, at most the 7-day window).

### Fast cold starts

Each published function version uses **Lambda SnapStart**: Lambda snapshots the initialised JVM and object graph and restores it on a cold start, which takes Java start-up from seconds to well under a second. SnapStart is free for Java. Anything that must not be frozen into a snapshot (the MongoDB connection pool, secrets, random seeds) is created lazily on the first invocation after a restore. Correlation IDs are generated per work item, never during initialisation.

### Host-neutral core

All business logic and every non-cloud adapter (GitHub, MongoDB) live in a **host-neutral `core` module**. Each cloud host lives in its own module (`aws` today, another cloud possible later) that contains only:

- the entry point, which turns host events into core calls and core outcomes back into host actions;
- adapters for that cloud's services (queue publisher, queue retry delay, secret store);
- the host's composition root, which builds the cloud clients and hands them to the core wiring.

Core interfaces are named for the **role** they play (`SecretProvider`, `WorkItemPublisher`, `WorkItemLease`), never for a vendor technology. Implementations in host modules carry the technology name (`AwsSecretsManagerSecretProvider`, `SqsWorkItemPublisher`, `SqsWorkItemLease`).

`WorkItemPublisher` takes a work item and the host adapter chooses its queue by job type: ingest work items go to the collector queue, aggregate work items to the aggregator queue. The queue addresses are host configuration; core never sees them.

### Storage-neutral business logic

The domain and the use cases don't know the data lives in MongoDB. They depend on repository ports named for what they store (`SourceConfigRepository`, `GitHubPullRequestRepository`, `JobExecutionRepository`) and deal only in domain types. A port may name its business data source (GitHub, Jira) when the data it holds is that source's, but never the storage technology. Collections, documents, filters, upserts and indexes exist only inside the **persistence adapter**, which implements the ports with the MongoDB Java driver.

The ports are the swap point. Reaching MongoDB another way (for example through a System API) or using another store means a new set of repositories implementing the same ports, chosen in the wiring. Ports, use cases and domain don't change.

The bootstrap and health-check operations reach the store through a neutral `DataStoreAdmin` interface (provision, check health), so they don't know the store either.

### Shared shapes across repos

The two workers share three shapes: the work-item envelope, the curated raw documents (`raw_*` collections), and the job execution document. Each repo hand-writes its own records, DTOs and mappers for them, and no library is shared between the repos. Each shape has a defined owner, and the other repo follows that definition and checks it with contract tests:

| Shape | Owner | The collector's side |
|---|---|---|
| Ingest work-item envelope (the collector queue's channel) | This repo's `asyncapi.yaml` | Consumer, and the fan-out publishes to it |
| Aggregate work-item envelope (the aggregator queue's channel) | `opex-aggregator-worker`'s `asyncapi.yaml` | Producer (chained and recovery); this repo's `asyncapi.yaml` carries a copy |
| Curated raw documents (`raw_github_prs`, future `raw_*`) | This repo | Writer; declares the collections and their indexes, including the index the aggregator reads by |
| Job execution document and its indexes | Defined identically in both repos | Writes `ingest` records; reads both job types for recovery; declares the same collection and indexes |

Changes to any shared shape are additive only (new optional fields, new indexes), so either worker can deploy first.

### Delivery pipeline

GitHub Actions builds, tests, deploys and smoke-tests every change. Changes reach `main` only through pull requests from `feature/*` branches, merged by squash merge, so each commit on `main` is one reviewed PR. Pull request commits go to the shared QA environment, and commits to `main` go to PROD. Both deploy automatically. A new version only goes live after its smoke test passes, so a failed deploy never reaches the schedule or the queue. The collector and the aggregator deploy independently from their own repos.

## Target Users

- **The engineering organisations (tenants)** whose data is collected. They configure sources through `opex-web-api` and never interact with this worker directly.
- **The aggregator** (`opex-aggregator-worker`), which consumes the aggregate work items this worker publishes and reads its curated data.
- **The maintainer** of this demo project, who needs it cheap to run, easy to change, and safe to deploy on every merge.

## Goals

- Collect merged-PR data from GitHub for every configured tenant repo, every day, and hand each successfully ingested range to the aggregator.
- Recover from a failed ingest or a failed aggregate automatically on the next daily run, within the recovery window, with no manual steps.
- Make the state of every work item visible from the job executions: what ran, when, for whom, and with what result.
- Trace any work-item chain across both workers by its correlation ID, in job executions and in logs.
- Scale, deploy and roll back ingest independently of aggregate.
- Add a new source (Jira, SonarQube, PagerDuty) without changing domain or use-case code beyond genuinely new business concepts.
- Replace the cloud host by adding a host module, and the storage by adding a persistence adapter, without changing business logic.
- Reprocess any message or day any number of times and get the same stored result as processing it once.
- Run nothing between invocations, and keep monthly cost to about a dollar.

## Non-Goals

- Computing metrics, or writing `daily_metrics`. `opex-aggregator-worker` does that.
- Serving or visualising the stored data. Consumers are out of scope.
- Writing tenant source configuration. `opex-web-api` owns it.
- Provisioning cloud resources or Atlas clusters, users and network access. `opex-infra-cdk` and the Atlas project settings do that.
- Private network access to Atlas (VPC, NAT gateway, PrivateLink).
- Running on several clouds at once. The design makes the host swappable. It doesn't run multiple hosts side by side.
- Real-time or sub-daily collection.
- Picking up activity on a PR after the day it merged (for example a late review comment), unless a range covering that day is re-run.
- Automatic recovery of days older than the recovery window. Those need a manually published work item.
- Recording work items whose envelope can't be parsed. They have no valid identity, so they're sent only to the dead-letter queue.

## Tenets

Ordered. When two conflict, the higher one wins.

- **Business logic names roles, not technologies.** When an interface, type or package in `core` could be named after a technology (a cloud service, a database) or after what it does, name it after what it does. Technology names belong only in host modules and in the names of concrete adapters.
- **Lowest cost over operational polish.** When a managed feature would improve operations but costs money (a NAT gateway, a VPC endpoint, PrivateLink, provisioned concurrency, per-PR environments, a separate idempotency store, a secret per service), go without it and accept the documented trade-off.
- **Independent repos over shared code.** When code could be shared with the aggregator through a library, write this repo's own copy and guard the shared shape with contract tests, so either worker can change and deploy without releasing the other.
- **Hand-wired over frameworks.** When a framework would remove boilerplate (DI containers, application frameworks), prefer plain constructor wiring for startup speed and transparency, as long as the wiring stays readable.
- **Contract first.** When code disagrees with a contract it implements (`asyncapi.yaml`, a shared document shape), the contract wins and the code changes.

## System Design

### Placement

```mermaid
flowchart LR
  SCHED["EventBridge Scheduler<br/>daily"]
  subgraph AWS["AWS (no VPC)"]
    FN["opex-collector-worker<br/>Lambda, alias live"]
    CQ["SQS collector queue<br/>+ dead-letter queue"]
    AQ["SQS aggregator queue<br/>(consumed by opex-aggregator-worker)"]
    SM["Secrets Manager<br/>(github-token, shared mongodb-uri)"]
  end
  CI["GitHub Actions<br/>(OIDC)"]
  GH["GitHub API"]
  ATLAS["MongoDB Atlas<br/>(TLS, IP access list 0.0.0.0/0)"]

  SCHED -- "invoke (async)" --> FN
  CQ -- "event source mapping<br/>batch 1, max concurrency 5" --> FN
  FN -- "publish ingest / retry delay / DLQ send" --> CQ
  FN -- "publish aggregate<br/>(chained + recovery)" --> AQ
  FN -- "github-token, mongodb-uri" --> SM
  FN --> GH
  FN -- "MongoDB Java driver" --> ATLAS
  CI -- "deploy, bootstrap, health check" --> FN
```

### Modules and layers

```mermaid
flowchart LR
  subgraph host_aws["aws module (Lambda host)"]
    EP["LambdaEntryPoint<br/>scheduler / SQS / mode payload"]
    SQSP["SqsWorkItemPublisher"]
    SQSL["SqsWorkItemLease"]
    ASM["AwsSecretsManagerSecretProvider"]
    AW["AwsWiring (composition root)"]
  end
  subgraph core["core module (host-neutral)"]
    IN["Inbound dispatcher<br/>(schedule tick, work item, bootstrap, health check)"]
    UC["Use cases<br/>FanOut / Ingest"]
    D["Domain model"]
    GHA["GitHub adapter"]
    PER["Persistence adapter<br/>MongoDB repositories (Java driver)"]
    CWR["CoreWiring"]
    PORTS["Ports + SecretProvider + WorkItemLease + DataStoreAdmin"]
  end
  EP --> IN --> UC --> D
  UC --> PORTS
  GHA -. implements .-> PORTS
  PER -. implements .-> PORTS
  SQSP -. implements .-> PORTS
  SQSL -. implements .-> PORTS
  ASM -. implements .-> PORTS
  AW --> CWR
```

Layer dependencies point inward: host module → core bootstrap → infrastructure → application → domain. `core` has no compile-time dependency on any cloud SDK or host library, and Gradle module boundaries enforce that. ArchUnit enforces the layer rules inside `core`, and also keeps MongoDB inside the persistence adapter: nothing outside it may reference MongoDB driver or BSON types. The MongoDB Java driver isn't a cloud SDK (it talks to a host name), so the persistence adapter lives in `core`.

The inbound dispatcher exposes four host-neutral operations:

1. **Schedule tick** → fan-out use case.
2. **Work item** (envelope string, message ID, delivery attempt number, lease) → ingest use case, returning *succeeded*, *failed* or *rejected*. It resolves the correlation ID (from the envelope, or newly generated) before anything else, so every log line and the job execution carry it. A `jobType` other than `ingest` is *rejected*. On *failed*, the dispatcher sets the retry delay through the lease. The host reports success for *succeeded*, reports a batch item failure for *failed*, and sends to the dead-letter queue then reports success for *rejected*.
3. **Bootstrap** → asks the data store, through `DataStoreAdmin`, to create the collections and indexes this worker declares, where they're missing. It's idempotent, and the deploy pipeline runs it on every deploy.
4. **Health check** → confirms the new version started, resolved its configuration and secrets, and got an answer from the data store through `DataStoreAdmin`. It reads and writes no stored data and calls no external sources. The post-deploy smoke test uses it.

### Data flow

```mermaid
sequenceDiagram
  participant S as Scheduler
  participant F as Collector (fan-out)
  participant DB as MongoDB Atlas
  participant CQ as Collector queue
  participant W as Collector (ingest)
  participant GH as GitHub
  participant AQ as Aggregator queue
  S->>F: invoke (daily)
  F->>DB: read source configs + ingest and aggregate job executions (recovery window)
  F->>CQ: publish ingest work items (new correlationId each)
  F->>AQ: publish aggregate-only recovery work items (new correlationId each)
  CQ->>W: ingest (tenant, repo, date range, correlationId)
  W->>W: resolve correlationId (envelope or new)
  W->>DB: record attempt started (by message ID, with correlationId)
  W->>GH: PRs merged in range + details (backoff ≤ ~10 s)
  W->>DB: bulk upsert curated PRs
  W->>AQ: publish chained aggregate (same tenant, repo, date range, correlationId)
  W->>DB: record attempt ended: SUCCEEDED / FAILED / REJECTED
```

From the aggregator queue onwards, `opex-aggregator-worker` takes over.

### Stored data

This section describes the persistence adapter's MongoDB layout. Nothing above the adapter sees it. All collections live in MongoDB Atlas and are prefixed with the environment (`local_`, `qa_`, `prod_`), for example `qa_raw_github_prs`. The prefix is applied in one place. The collector writes only `raw_*` collections, named `raw_<vendor>_<vendor events>`, and its own `ingest` records in `job_executions`.

| Collection | Writer | The collector | Natural key (upsert) |
|---|---|---|---|
| Tenant source configuration | `opex-web-api` | Fan-out reads it | n/a |
| `<env>_raw_github_prs` | Collector (ingest, GitHub) | Owns: declares, creates and writes; the aggregator reads by tenant + repo + merge date range | tenant + repo + PR number |
| `<env>_raw_sonarqube_projects` | Collector (ingest, SonarQube, future) | Owns | tenant + project key |
| `<env>_raw_pagerduty_incidents` | Collector (ingest, PagerDuty, future) | Owns | tenant + incident ID |
| `<env>_raw_jira_tickets` | Collector (ingest, Jira, future) | Owns | tenant + ticket key |
| `<env>_job_executions` (shared) | Collector (`ingest` records), aggregator (`aggregate` records) | Writes `ingest` records; fan-out reads both job types; declares the same collection and indexes as the aggregator | message ID (each attempt keyed by its delivery number) |
| `<env>_daily_metrics` (time-series) | Aggregator | Never touches it | tenant + source unit + metric + date |

A job execution document holds the message ID, correlation ID, tenant, collector, job type, source unit, period, top-level status (never downgrades from `SUCCEEDED`), and an array of attempts (started at, ended at, status, short failure reason).

Every document carries the tenant ID, and every index starts with it. Writes to `raw_*` are **bulk upserts**: each item filters on the natural key and sets the curated fields, so redelivered or re-run work items leave the data unchanged. Job execution writes are conditional updates: an attempt is added or updated by its delivery number, and the top-level status is set only where it isn't already `SUCCEEDED`. Old job executions expire through a TTL index.

The collector's bootstrap creates the `raw_*` collections with their indexes (including the index that serves reading a tenant's PRs by repo and merge date range) and the shared `job_executions` collection with its indexes (including the TTL index and a tenant + correlation ID index), each only where missing. The aggregator declares `job_executions` identically, so whichever worker bootstraps first in an environment creates it, and the other finds it in place. If the two declarations differ, the second bootstrap fails, which stops that deploy before promotion. The collector never creates `daily_metrics`.

An attempt's status is `RUNNING` while it's in progress, then `SUCCEEDED`, `FAILED` (transient, will be retried) or `REJECTED` (can never succeed, sent to the dead-letter queue). The document's top-level status follows its latest attempt until it becomes `SUCCEEDED`, then stays `SUCCEEDED` permanently. An attempt left `RUNNING` with no end time means the invocation crashed or timed out. That's informational only: the queue redelivers the message, and the redelivery is recorded as the next attempt on the same document. Failure reasons are short and categorised, and contain no tokens or personal data.

### Logging

Logs are JSON on stdout, collected by CloudWatch Logs. Every log line written while processing a work item carries the tenant ID, correlation ID and message ID as structured fields. The inbound dispatcher puts them in the logging context for the duration of the work item, so no use case or adapter passes them around for logging. A correlation ID found in job executions therefore finds the matching log lines in both workers' log groups, for example with CloudWatch Logs Insights. Logs never contain tokens, connection strings, request headers with auth, or raw payloads that may hold personal data.

### Components

Each component below gets its own low-level design under `docs/intent/`, which owns that component's EARS specs.

| Component | Scope | Spec prefix |
|---|---|---|
| Work-item contract | Envelope (including `correlationId`) and collector payloads, `asyncapi.yaml` (collector channel owned here, aggregator channel copied from `opex-aggregator-worker`), envelope ⇄ command mapping, sync tests | `MSG` |
| Inbound dispatch | Host-neutral dispatcher: schedule tick, work item with its outcome (succeeded / failed / rejected) and retry delay, correlation ID resolution and logging context, bootstrap, health check; routing by `collector`; rejection of any `jobType` other than `ingest` | `INB` |
| Fan-out | Selecting ingest and aggregate-only recovery work items from source configs and both job types' executions, recovery window, a correlation ID per work item, publishing to each job type's queue | `FAN` |
| Job executions | Per-message record with its attempts and correlation ID, written by ingest, in the shared collection declared identically to the aggregator's | `JOB` |
| GitHub ingest | Ingest use case for GitHub, GitHub adapter (search, details, pagination, rate-limit backoff), curation, publishing the chained aggregate with the same correlation ID | `GHI` |
| Persistence | MongoDB repositories implementing the storage ports with the Java driver, document mappers, collection naming, the declared collections and indexes (including the raw-data index the aggregator reads by), upsert strategy, `DataStoreAdmin`, connection handling under SnapStart | `PER` |
| Configuration and wiring | Profiles, `AppConfig`, `SecretProvider`, `CoreWiring` | `CFG` |
| AWS Lambda host | `LambdaEntryPoint` and event recognition, SQS batch responses, retry delay and explicit dead-letter send, SnapStart restore handling, `SqsWorkItemPublisher` (queue by job type), `SqsWorkItemLease`, `AwsSecretsManagerSecretProvider`, `AwsWiring` | `AWS` |
| Delivery pipeline | GitHub Actions workflows: build, test, code upload, version publish, bootstrap, smoke test, alias promotion | `CI` |

### Delivery pipeline

```mermaid
flowchart LR
  PR["PR commit"] --> B1[Build] --> T1[Test] --> D1["Publish QA version"] --> S1["Bootstrap + smoke test"] --> P1["Promote alias live (QA)"]
  M["Squash-merged PR on main"] --> B2[Build] --> T2[Test] --> D2["Publish PROD version"] --> S2["Bootstrap + smoke test"] --> P2["Promote alias live (PROD)"]
```

- **Build:** compile, format check, build the deployment zip (a shaded JAR).
- **Test:** unit, architecture, contract and integration tests.
- **Deploy (AWS host):** assume the environment's IAM role through GitHub OIDC, upload the zip as the function's code, and publish a new **version**. Publishing snapshots the function's current configuration with the new code, and SnapStart prepares the version's snapshot.
- **Bootstrap:** invoke the new version in bootstrap mode. It's additive and idempotent.
- **Smoke test:** invoke the new version in health-check mode. If it passes, point the `live` alias at the new version. If it fails, leave `live` where it is and fail the run.

The event source mapping and the schedule invoke the `live` alias, never `$LATEST` or a version number, so they only ever run a version that passed its smoke test. Rolling back means pointing `live` at an earlier version.

Function configuration and code have different owners:

| Owner | Owns |
|---|---|
| `opex-infra-cdk` | The function and its configuration: runtime, memory, timeout, environment variables, role, SnapStart setting; the alias; the collector queue and its event source mapping; the schedule |
| This repo's pipeline | The code, the published versions, and which version `live` points to |

A published version freezes both code and configuration, so an infra change (an environment variable, more memory) never rolls the code back. It takes effect on the next pipeline deploy, which publishes from the current configuration. Re-running the latest pipeline applies it sooner. CDK creates the function and the alias once with placeholder code and never changes the code or the alias's version afterwards.

- QA is one shared environment. A per-environment concurrency group queues deploys so they never overlap, but the most recent PR deploy wins.
- Pull requests from forks get no OIDC token, so they run Build and Test only.

### Expected cost

Indicative us-east-1 list prices, for this worker alone.

| Item | Per month |
|---|---|
| Lambda requests and compute (1 GB, a few minutes a day; within the free tier) | $0 |
| SnapStart for Java | $0 |
| SQS, EventBridge Scheduler, CloudWatch Logs | $0 (free tiers) |
| Secrets Manager: `github-token` ($0.40), and the shared `mongodb-uri` ($0.40, paid once for every opex service) | ~$0.80 |
| **Total** | **≈ $0.80** |

The Atlas clusters are provisioned and paid for outside this repo.

## Key Design Decisions

| Decision | Alternatives considered | Rationale |
|---|---|---|
| Ingest and aggregate run as two workers, each with its own repo, function, queue and concurrency limit of 5 | One function handling both job types on one queue, sharing one limit of 5 | Each job type scales independently: a GitHub-bound ingest backlog never delays aggregation, or the reverse, and each worker deploys and rolls back on its own. The GitHub budget is still governed only by the collector's limit. |
| The collector publishes every aggregate work item (chained and recovery); the aggregator has no schedule | The aggregator runs its own daily catch-up schedule | One component decides what needs doing, from one view of job executions. The aggregator stays a pure queue consumer with no scheduling logic. |
| One shared `job_executions` collection, declared identically in both repos | A job execution collection per worker; the collector alone declares it | Fan-out reads ingest and aggregate records together, and a correlation ID resolves to one chain in one place. Declaring it in both repos lets either worker bootstrap first, and a mismatch fails bootstrap loudly instead of drifting silently. |
| A correlation ID per work-item chain, created by fan-out for each work item and carried from ingest into its chained aggregate | One ID per fan-out run; the Lambda request ID or an X-Ray trace ID; no correlation ID | One ID traces one tenant × source unit × range across both workers, in job executions and in logs. A run-wide ID couldn't tell one repo's chain from another. Request and trace IDs change at every invocation and queue hop, and X-Ray is AWS-specific and costs money. In the envelope, the ID is transport-neutral and covered by the contract. |
| A missing correlation ID is generated, not rejected | Reject messages without one | Keeps `correlationId` optional in the contract, so hand-published and older messages still process and are traceable from the point they're received. |
| Correlation ID, tenant ID and message ID are set in the logging context by the inbound dispatcher | Pass them as parameters to every use case and adapter that logs | Every log line carries them without business code knowing about logging fields. |
| One `mongodb-uri` secret and database user per environment, shared by every opex service | A secret and least-privilege user per service | Lowest cost and one credential to rotate per environment. The shared user can write collections this worker never writes, which is accepted. |
| Each repo writes its own copy of the shared shapes, guarded by contract tests | A shared library published to a package registry | Either worker can change and deploy without releasing the other. Duplication across the repo boundary is cheap and intentional. |
| The consumer's `asyncapi.yaml` owns each queue's message; the producer carries a copy | The producer owns it; a separate shared contract repo | The consumer is the one that breaks if the shape is wrong. A copy checked by contract tests keeps each repo standalone without a third repo to version. |
| `WorkItemPublisher` routes by job type to a queue chosen in host configuration | A publisher port per queue | Use cases publish work items without knowing where each job type is consumed; moving a job type to another queue is a host configuration change. |
| AWS Lambda outside any VPC | ECS Fargate task in a public subnet; Lambda in a VPC with a NAT gateway | Lambda gives scale-to-zero, a native SQS trigger with a concurrency cap, and native retries without building a poller or scaling alarms. Outside a VPC it reaches GitHub, AWS APIs and Atlas over the internet with no NAT gateway. |
| Direct MongoDB Java driver to Atlas | Through a System API in front of Atlas | One fewer service to build and run, and no cold start of a second service. The repository ports keep the choice swappable. |
| Atlas IP access list open to all addresses, protected by TLS and the environment's database user | NAT gateway with a fixed IP (~$33/month per AZ); Atlas PrivateLink (needs a dedicated tier and a VPC) | Lambda outside a VPC has no fixed IP. Credentials and TLS are the protection that fits the cost target. |
| Storage-neutral repository ports; MongoDB only in the persistence adapter | Use cases calling the MongoDB driver; ports shaped like MongoDB operations | Keeps domain and use cases testable with in-memory fakes and independent of the store and of how it's reached. |
| Event source mapping with batch size 1 and maximum concurrency 5 | Reserved concurrency of 5; a larger batch | Maximum concurrency stops the pollers from receiving messages they can't process, so waiting messages don't burn retries the way throttled ones do under reserved concurrency. Batch size 1 keeps one work item per invocation, with its own outcome. |
| No visibility heartbeat; visibility timeout above the function timeout | Short lease extended while working | The function timeout caps every invocation, and the event source mapping requires the visibility timeout to be at least the function timeout, so a message can't reappear while it's still running. |
| Failed work items set a short, growing retry delay before reporting failure | Wait for the full visibility timeout | Retries come back in minutes. A crash or timeout still falls back to the visibility timeout. |
| One function with four triggers | A function per mode | One artifact to build, test, version and roll back. Modes differ only in which dispatcher operation the entry point calls. The concurrency cap applies only to the event source mapping, so fan-out and pipeline invocations aren't limited by it. |
| SnapStart on published versions | Plain cold starts; provisioned concurrency | Sub-second cold starts for Java at no cost. Provisioned concurrency costs money while idle. |
| Pipeline publishes a version and moves the `live` alias only after the smoke test passes | Update `$LATEST` in place; roll back after a failed smoke test | A bad version never serves the schedule or the queue, so there's nothing to roll back. |
| CDK owns the function's configuration; the pipeline owns code, versions and the alias's target | CDK deploys code too (every release is an infra PR); the pipeline owns configuration too | Published versions freeze configuration and code together, so neither side's deploy can undo the other's. |
| Ingest publishes the chained aggregate work item when it succeeds | Fan-out publishes ingest and aggregate together; a second daily schedule for aggregate | Aggregate always runs on complete curated data for its range, and re-running ingest re-runs aggregate. Publishing both at fan-out time could aggregate before ingest finishes. A second schedule relies on ingest finishing within a fixed gap. |
| One work item per tenant × source unit covering a UTC date range from the day after the last `SUCCEEDED` `periodEnd` to yesterday | One work item per day; a "last ingested at" timestamp watermark | A failed run folds into the next day's range, so no day is stranded behind a later success. A healthy run is still one day. Results depend only on (tenant, source unit, range), so re-runs are deterministic. Job executions double as the status report, so there's no separate watermark state. |
| Job executions are informational, one record per queue message with its attempts | One status record per tenant × source unit × day that also gates execution (locks, staleness rules) | The queue already owns delivery, retries and redelivery. Keeping the record descriptive avoids a second, competing control mechanism. Fan-out only asks "what's the latest date that succeeded?". |
| Range start capped by a 7-day recovery window | Manual dead-letter-queue redrive; unlimited lookback | Failed runs heal on the next daily run with no operator action. The window bounds the GitHub calls a long outage or a new repo can trigger against the shared PAT. |
| Top-level execution status never downgrades from `SUCCEEDED` | Status always mirrors the latest attempt | Duplicate or late deliveries can fail after a success. A sticky `SUCCEEDED` keeps the one status fan-out relies on trustworthy. |
| Rate limits: exponential backoff capped at about 10 seconds, then fail the work item for redelivery | Fail immediately; sleep until the limit resets | Short backoff absorbs transient limits cheaply. Long waits would tie up one of the 5 concurrent slots and run up against the function timeout. |
| Work items that can never succeed, including any `jobType` other than `ingest`, are sent straight to the dead-letter queue | Let them use up their retries | Retrying a malformed, unroutable, misrouted or permanently failing message can't succeed. It only delays the signal and uses up concurrency. |
| Collections and indexes declared in the persistence adapter, created by a bootstrap invocation on every deploy | Created by hand; created lazily on first use | The worker knows which collections and indexes its queries need, so it declares them next to the code that uses them. Running bootstrap on each deploy keeps every environment in step with no manual step. |
| Multi-module Gradle: `core` plus one module per cloud host | Single module with package separation enforced by ArchUnit; a portable application framework | Module boundaries make vendor leakage a compile error rather than a test failure, and each host artifact ships only its own cloud SDK. A framework would conflict with hand-wired DI and trade one lock-in for another. |
| `SecretProvider` is a neutral interface in `core`, used only by composition roots | Application-layer port | Use cases never need secrets. Credentials are resolved at wiring time and passed into adapter constructors, so the interface belongs with wiring, not with use cases. |
| Idempotency comes from natural-key upserts | A separate idempotency store (for example a DynamoDB table) | Upserts already make reprocessing safe, and a separate store adds infrastructure and a second source of truth. |
| AsyncAPI channels are transport-neutral, with SQS described as the AWS binding | SQS-specific contract | The envelope format doesn't depend on the transport. Keeping the transport in a binding lets another host add its own binding without a breaking contract change. |
| GitHub Actions for CI/CD, defined in this repo, authenticating to AWS with GitHub OIDC | AWS CodeBuild/CodeDeploy defined in the infra repo; long-lived access keys in GitHub secrets | The pipeline lives next to the code it builds and costs nothing at this scale. OIDC gives each run short-lived credentials limited to this repo and environment, with nothing to rotate. |
| PRs deploy to a shared QA environment | Per-PR ephemeral environments | Lowest cost. Overlapping PRs can overwrite each other's QA deployment, which is accepted. |
| PROD deploys automatically on every merge to `main` | Manual approval gate on PROD | Keeps delivery continuous for a demo project. The smoke test gates the alias, so a bad version never goes live. |
| Smoke test is a health check that reaches Atlas but touches no data | Synthetic ingest for a dedicated smoke-test tenant | Proves the new version can reach its data store without writing to QA/PROD collections or calling live GitHub. |

## Requirements on `opex-infra-cdk`

- The collector Lambda function (Java 17 runtime, 1024 MB, 5-minute timeout, SnapStart on published versions) with placeholder code, never updated by CDK afterwards; its environment variables (`OPEX_PROFILE`, the collector queue, collector dead-letter queue and aggregator queue URLs, secret names); and a `live` alias, whose version CDK sets only at creation.
- The SQS **collector queue** with a visibility timeout of 6 × the function timeout (30 minutes), a redrive policy to its own dead-letter queue with `maxReceiveCount` 4, and the dead-letter queue itself.
- An SQS event source mapping from the collector queue to the collector's `live` alias with batch size 1, maximum concurrency 5 and `ReportBatchItemFailures`.
- An EventBridge Scheduler job that invokes the collector's `live` alias daily, with 2 retry attempts.
- The **aggregator queue** and its consumer are provisioned for `opex-aggregator-worker`; the collector only needs its URL and permission to send to it.
- Secrets Manager secrets `github-token` and the environment's shared `mongodb-uri` (values set outside CDK).
- IAM:
  - The collector's function role can receive, delete and change visibility on the collector queue; send to the collector queue, its dead-letter queue and the aggregator queue; read `github-token` and the shared `mongodb-uri`; and write its logs.
  - The GitHub Actions OIDC provider, and a role per environment that only this repo's matching GitHub Environment can assume. It can update the collector function's code, publish versions, invoke the function, and update its `live` alias.
- GitHub Environment variables (`qa`, `prod`) for the role ARN, region and function name.
- Outside CDK: the environment's shared Atlas database user, which needs at least read on the tenant configuration collection and read/write on `raw_*` and `job_executions` (including creating them and their indexes), and the Atlas project's IP access list allowing `0.0.0.0/0`.

## Requirements on `opex-aggregator-worker`

- Consume aggregate work items (chained and recovery) from the aggregator queue, as defined in its `asyncapi.yaml`, and publish no work items.
- Keep the correlation ID an aggregate work item arrives with, generate one when a message has none, store it on job executions, and log it on every work-item log line.
- Record every aggregate work item in the shared `job_executions` with job type `aggregate` and the work item's tenant, collector, source unit and period, so fan-out's recovery can rely on its `SUCCEEDED` records.
- Declare `job_executions` and its indexes identically to this repo, including the TTL index and the tenant + correlation ID index.
- Read `raw_*` collections only, through the documented raw document shape and the index this repo declares for it.

## Success Metrics

- Every configured tenant repo has curated PR data for every UTC day once the daily run has finished, and an aggregate work item was published for every successfully ingested range. A gap that a re-run doesn't fill indicates a defect.
- A day whose ingest or aggregate fails has a `SUCCEEDED` record of that job type in job executions after a later daily run within the recovery window, with no manual steps. A day that still has no successful attempt at the edge of the window is the signal to investigate.
- Every job execution and every log line written while handling a work item carries a correlation ID, and searching one correlation ID finds both the ingest and the chained aggregate of that range, in job executions and in both workers' logs.
- Re-running a day leaves document counts unchanged.
- Never more than 5 ingest invocations run at once, regardless of how many aggregate work items are running.
- `core` builds and passes all tests with no cloud SDK on its classpath, and no class outside the persistence adapter references MongoDB types.
- A merge to `main` reaches PROD without manual steps, and a failed smoke test leaves `live` on the previous version.
- Monthly cloud spend for this worker stays around a dollar.

## Risks and Open Questions

- **Atlas open to all IPs, with one shared user.** Security rests on TLS and the database user's credentials. A leaked connection string is usable from anywhere, with every service's privileges, until it's rotated.
- **Atlas connection limits.** Each warm Lambda environment keeps its own connection pool. With up to 5 collector and 5 aggregator work-item invocations plus fan-out, small pools stay far below the free and shared tier limits.
- **Cross-repo shape drift.** The envelope, raw documents and job execution document are written separately in each repo. Contract tests in each repo check against the owner's definition, but a change in one repo still needs a matching change in the other. Bootstrap catches index-declaration drift on `job_executions`. It doesn't catch document-field drift.
- **Cutover ordering.** The aggregator and its queue must be in place before the collector starts publishing to it. Any aggregate lost around the cutover is picked up by fan-out's aggregate-only recovery within the recovery window.
- **SnapStart and connections.** Connections or secrets created during initialisation would be frozen into the snapshot. The persistence design has to create the MongoDB client lazily after restore.
- **Lambda recursive loop detection.** Lambda stops functions that keep triggering each other through SQS. The chain is fan-out → ingest → aggregate, and the aggregator publishes nothing, so it stays well under the detection threshold. No new chaining should be added without checking it.

## References

- `AGENTS.md`: agent rules, layout, tech stack, environments
- `asyncapi.yaml`: work-item message contract (source of truth for the collector queue; copy of the aggregator queue's contract)
- `opex-aggregator-worker`: consumes the aggregator queue, computes daily metrics, shares `job_executions`; owns the aggregator queue's contract and `daily_metrics`
- `opex-web-api`: owns and writes the tenant source configuration this worker reads
- `opex-infra-cdk`: CDK provisioning of cloud resources and the IAM roles for GitHub OIDC
