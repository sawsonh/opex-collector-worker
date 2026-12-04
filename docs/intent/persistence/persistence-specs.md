# Persistence — EARS specs

Design: `persistence-design.md` (prefix `PER`).

The **persistence adapter** is `core/.../infrastructure/persistence/`, the only code that knows the data is in MongoDB. A *period* `periodStart`..`periodEnd` (inclusive days) covers `mergedAt` ≥ `periodStart`T00:00Z and < (`periodEnd` + 1 day)T00:00Z.

## Connection

- [x] **PER-CON-001**: `MongoClientHolder` shall create one `MongoClient` on its first use, thread-safely, and reuse it for the life of the execution environment.
- [x] **PER-CON-002**: `MongoClientHolder` shall build the client from `mongodb-uri`, with `mongodb-user` and `mongodb-pass` as a SCRAM credential on the `admin` authentication database.
- [x] **PER-CON-003**: `MongoClientHolder` shall configure the client with application name `opex-collector-worker`, `maxPoolSize` 2, `minPoolSize` 0, `maxConnectionIdleTime` 60 s, `serverSelectionTimeout` 5 s, `connectTimeout` 5 s, `socketTimeout` 30 s, and retryable reads and writes.
- [x] **PER-CON-004**: `MongoClientHolder` shall hand out the database named by `mongodb-database`, ignoring any database named in `mongodb-uri`, and no other persistence code shall call `getDatabase`.
- [x] **PER-CON-005**: The persistence adapter shall take every collection name from the `CollectionNames` constants (`raw_github_prs`, `job_executions`, `tenant_configurations`).

## Health check

- [x] **PER-HLT-001**: When `DataStoreHealth.checkHealth()` is called, the persistence adapter shall run the `ping` command against the configured database, reading and writing no data.

## Curated PR documents

- [x] **PER-PR-001**: The persistence adapter shall write each curated PR to `raw_github_prs` with `mergedAt` (date), `meta.tenantId` (ObjectId), `meta.repo` (the lowercase source unit), `prKey`, `number` (int32), `author.id` (int64 or null), `author.isBot`, `createdAt`, `readyForReviewAt` (date or null), `size.additions`, `size.deletions`, `size.changedFiles`, `size.files.added`, `.removed`, `.modified` and `.renamed` (int32), `commits.count` (int32), `commits.firstCommittedAt` and `commits.lastCommittedAt` (date or null), `reviews`, `comments` and `ingestedAt`.
- [x] **PER-PR-002**: The persistence adapter shall write each entry of a curated PR's `reviews` as `{reviewerId (int64 or null), reviewerIsBot, state, submittedAt}`, and each entry of `comments` as `{authorId (int64 or null), authorIsBot, kind ("ISSUE" or "REVIEW"), createdAt}`.
- [x] **PER-PR-003**: The persistence adapter shall write a curated PR's `prKey` as `<tenantId>:<repo>:<number>`, with the tenant ID as 24 lowercase hexadecimal characters and the repo as the lowercase source unit.
- [x] **PER-PR-004**: The persistence adapter shall store no PR title, body, comment text, login, email or file name in `raw_github_prs`.

## Range replacement

- [x] **PER-RNG-001**: When `GitHubPullRequestRepository.replaceRange(tenant, repo, period, prs)` is called, the persistence adapter shall first delete every `raw_github_prs` document with that `meta.tenantId`, that `meta.repo` and `mergedAt` within the period.
- [x] **PER-RNG-002**: When the delete in `replaceRange` succeeds, the persistence adapter shall insert the given PRs with unordered inserts in batches of at most 500.
- [x] **PER-RNG-003**: When `replaceRange` is called with no PRs, the persistence adapter shall still delete the range.
- [x] **PER-RNG-004**: If an insert in `replaceRange` fails, then the persistence adapter shall throw, so the work item fails and its retry replaces the range again.

## Job execution writes and reads

- [x] **PER-JE-001**: The persistence adapter shall write each job execution change as one atomic `findOneAndUpdate` or `updateOne` on `_id` = correlation ID, using an update pipeline.
- [x] **PER-JE-002**: When `recordCollecting` is called, the persistence adapter shall upsert the job execution, write the identity fields only on insert, and return the resulting document's `collectedAt` and identity.
- [x] **PER-JE-003**: The persistence adapter shall write a job execution's collection `status` with a `$cond` that keeps `COLLECTED` and any aggregation status unchanged.
- [x] **PER-JE-004**: The persistence adapter shall write a job execution's `collectedAt` with `$ifNull` on itself, so it's set once.
- [x] **PER-JE-005**: When `latestCollectedPeriodEnds(tenant, collector, sourceUnits)` is called, the persistence adapter shall run one aggregation: `$match` on tenant, collector, `sourceUnit $in` and `collectedAt` existing, then `$sort` by `periodEnd` descending, then `$group` by source unit taking the first `periodEnd`.
- [x] **PER-TEN-001**: The persistence adapter shall write and filter tenant IDs as ObjectIds, never strings, in `raw_github_prs` and `job_executions`.

## Tenant source configuration

- [x] **PER-CFG-001**: The persistence adapter's `SourceConfigRepository` shall only read `tenant_configurations`, and never read `tenants`.
- [x] **PER-CFG-002**: When reading the tenant source configuration, the persistence adapter shall map each `github.items[].key` (`owner/name`) to a `(tenant, github, source unit, target)` entry, with the source unit its lowercase form and the target the repo in its configured casing.
- [x] **PER-CFG-003**: The persistence adapter shall ignore tenant configuration sections for collectors that aren't registered, and fields it doesn't know.
- [x] **PER-CFG-004**: If a tenant configuration entry can't be mapped, then the persistence adapter shall skip it and log a `WARN` naming the tenant.

## Errors

- [x] **PER-ERR-001**: If a driver operation fails because the store couldn't be reached (timeout, server selection, socket or network error, not-primary), then the persistence adapter shall throw `DataStoreUnavailableException`.
- [x] **PER-ERR-002**: The persistence adapter shall let no MongoDB driver or BSON type cross its boundary.

## Fixtures

- [x] **PER-FIX-001**: The persistence tests shall generate the `raw_github_prs` fixtures in `core/src/test/resources/fixtures/persistence/raw_github_prs/` from the documents they write.
