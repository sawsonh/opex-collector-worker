---
parent: high-level-design
prefix: PER
---

# Persistence

## Context and Design Philosophy

The persistence adapter is the only part of the collector that knows the data is in MongoDB. It implements the storage-neutral ports with the MongoDB Java driver (sync) against Atlas, and it owns:

- collection naming;
- the indexes its queries rely on, documented as requirements on the data store's owner;
- the document DTOs and their mappers;
- upsert mechanics;
- connection handling under SnapStart;
- `DataStoreHealth` (the health check).

Everything above it deals in domain types and the neutral `DataStoreUnavailableException`.

It lives in `core/.../infrastructure/persistence/`. `DataStoreHealth` sits in that package, and everything MongoDB-specific sits in `persistence/mongodb/`.

## Connection

`MongoClientHolder` creates one `MongoClient` lazily, on first use, and reuses it for the life of the execution environment. Creation is thread-safe; first use is always inside an invocation. Building the object graph during SnapStart initialisation therefore never opens a connection or reads `opex/<env>/shared/mongodb`, and the snapshot holds no connection or secret.

`CoreWiring` passes the holder a memoised supplier of the MongoDB settings. On first call it reads, through `SecretProvider`, the secret named by `OPEX_MONGODB_SECRET_NAME` (by convention `opex/<env>/shared/mongodb`), which `AwsWiring` passes in as a plain value, and takes `mongodb-uri`, `mongodb-user` and `mongodb-pass` from it. The client is built from `mongodb-uri`, with `mongodb-user` and `mongodb-pass` applied as the credential (SCRAM, authentication database `admin`), so credentials never need to be embedded in the URI.

| Driver setting | Value | Why |
|---|---|---|
| `applicationName` | `opex-collector-worker` | Identifies this worker in Atlas metrics and logs |
| `maxPoolSize` | 2 | One work item per invocation; fan-out runs sequentially. Keeps total connections far below Atlas tier limits |
| `minPoolSize` | 0 | Opens no connections while idle |
| `maxConnectionIdleTime` | 60 s | Drops connections an idle or frozen environment no longer needs |
| `serverSelectionTimeout` | 5 s | Fails fast into a transient failure, instead of burning the function timeout |
| `connectTimeout` | 5 s | As above |
| `socketTimeout` | 30 s | Bounds a single operation |
| `retryWrites`, `retryReads` | true | Absorbs Atlas primary elections |

The database name is the per-profile setting `dataStore.database` (default `opex`). It's the same for every opex service in an environment.

## Collection naming

`CollectionNames`, built from `AppConfig`, is the only place a collection name is built:

- the name is `<prefix><base>`, where the prefix is the lowercase profile plus `_` (`local_`, `qa_`, `prod_`);
- the base names are `raw_github_prs`, `job_executions` and the tenant source configuration collection (see **Tenant source configuration**).

## Collections and indexes

This worker never creates collections or indexes and sets no retention policy. The data store's owner manages them, outside this repo. MongoDB creates a collection on its first write, so a missing collection never fails a work item. A missing index only slows queries, except the `natural_key` unique index, which also prevents duplicate PRs under concurrent deliveries.

The indexes this worker's reads and writes rely on are listed with each collection below and in the job executions design. They're requirements on the data store's owner, collected in the HLD.

## Health check

`DataStoreHealth.checkHealth()` runs the `ping` command against the configured database, bounded by `serverSelectionTimeout`. It reads and writes no data.

## Curated PR document

Collection: `<env>_raw_github_prs`. One document per merged PR. This shape is the stored-data contract `opex-aggregator-worker` reads. This repo owns it, and the aggregator copies the test fixtures in `core/src/test/resources/fixtures/persistence/raw_github_prs/` for its contract tests. The GitHub ingest design defines what each domain field means. This design defines how it's stored.

| Field | BSON type | Meaning |
|---|---|---|
| `_id` | ObjectId | Generated; nothing reads it |
| `tenantId` | string | Tenant UUID |
| `repo` | string | Source unit: lowercase `owner/repo` |
| `number` | int32 | PR number |
| `authorId` | int64 | GitHub numeric user ID of the PR author |
| `authorIsBot` | bool | Whether the author is a bot account |
| `openedAt` | date | When the PR was created |
| `mergedAt` | date | When the PR was merged |
| `mergedDate` | string | `yyyy-MM-dd` of `mergedAt` in UTC; the range key |
| `size.additions`, `size.deletions`, `size.changedFiles` | int32 | Size of the change |
| `commits.count` | int32 | Number of commits |
| `commits.firstCommittedAt` | date or null | Earliest commit's committer date |
| `reviews` | array | `{ reviewerId: int64, reviewerIsBot: bool, state: string, submittedAt: date }` |
| `comments` | array | `{ authorId: int64, authorIsBot: bool, kind: "ISSUE" or "REVIEW", createdAt: date }` |
| `ingestedAt` | date | When the PR was first stored |
| `updatedAt` | date | When the PR was last stored |

The document holds no titles, bodies, comment text, logins or emails. Engagement is carried as user IDs and timestamps only, which is everything the metrics need.

Indexes required on this collection (created by the data store's owner):

| Index name | Keys | Options | Serves |
|---|---|---|---|
| `natural_key` | `tenantId: 1, repo: 1, number: 1` | `unique: true` | Upserts; prevents duplicates under concurrent deliveries |
| `merged_date_range` | `tenantId: 1, repo: 1, mergedDate: 1` | — | The aggregator reading a tenant's PRs by repo and merge date range |

## Writes

- **Curated PRs.** One unordered `bulkWrite` of `UpdateOne` operations per batch of at most 500 PRs:
  - each operation filters on the natural key, with `upsert: true`;
  - it uses `$set` for every curated field and `updatedAt`, and `$setOnInsert` for `ingestedAt`;
  - arrays are replaced whole, so a re-run picks up late reviews and comments for a PR in its range, and processing twice leaves the same document.

  A duplicate-key error from two concurrent upserts of the same PR is retried once, because the driver doesn't retry it automatically in every case.
- **Job executions.** Each port method is one `findOneAndUpdate` (or `updateOne`) on `_id` = correlation ID, written as an **update pipeline** so each rule holds in one atomic statement:
  - `recordCollecting` upserts. It writes the identity fields only on insert, and returns the document so the recorder can see `collectedAt` and detect a correlation ID conflict;
  - `status` uses `$cond`, so a collection status never replaces `COLLECTED` or an aggregation status;
  - `collectedAt` uses `$ifNull` on itself, so it's set once.

## Reads

- **`latestCollectedPeriodEnds(tenant, collector, sourceUnits)`:** one aggregation per call:
  - `$match` on tenant, collector, `sourceUnit $in` and `collectedAt` existing;
  - then `$sort periodEnd: -1`;
  - then `$group` by source unit taking the `$first` `periodEnd`.

  It's served by `latest_collected`. Source units with no match are absent from the result.

## Tenant source configuration

Collection: `<env>_tenant_configurations`. `opex-web-api` owns and writes it. This worker only reads it, so it doesn't declare or create it.

There's one document per tenant. Each document has:

- a document ID, the tenant ID, and created and updated timestamps;
- one section per source, each present only when the tenant has configured that source:

| Section | Holds (at least) | Used by the collector |
|---|---|---|
| `github` | A page limit, and a list of repos | Yes: one source unit per repo |
| `jira` | A list of projects | Not yet (future collector) |
| `pagerduty` | A team ID | Not yet (future collector) |
| `sonarqube` | A list of projects | Not yet (future collector) |
| `dmaic` | A `source` naming another section (for example `jira`), plus that source's settings | No |

`SourceConfigRepository` is read-only. It maps each document's sections for the registered collectors to the domain's list of `(tenant, collector, source unit)` entries, normalising GitHub repos to the source unit form. It ignores sections for collectors that aren't registered, and fields it doesn't know. An entry that can't be mapped is skipped with a `WARN` naming the tenant.

## Errors

- **Unavailable store.** Driver exceptions that mean the store couldn't be reached are translated at the adapter boundary into `DataStoreUnavailableException`, which use cases treat as transient: timeouts, server selection, socket and network errors, and not-primary.
- **Anything else** propagates as an unexpected failure.

No driver or BSON type crosses the adapter boundary.

## Testing

Repository and `DataStoreHealth` tests run against a MongoDB Testcontainer on the same major version as the Atlas clusters. They cover:

- upsert idempotency;
- the status rules under repeated and out-of-order writes;
- the recovery query;
- writes into collections that don't exist yet, which MongoDB creates on first write.

Tests create the indexes listed here in the container, so they exercise the same query plans as Atlas.

The raw PR fixtures are generated from these tests' documents, so the fixtures the aggregator copies always match what's written.

## Decisions & Alternatives

| Decision | Chosen | Alternatives Considered | Rationale |
|---|---|---|---|
| Lazy client creation in a holder | Create on first use | Create in `CoreWiring`; create in a SnapStart `afterRestore` hook | Nothing connection-related can be in the snapshot, and the code is the same on every host. A restore hook is AWS-specific and would still need a lazy fallback for non-SnapStart runs. |
| Pool size 2 | 2 | Driver default (100) | One work item per invocation needs one connection, plus one for monitoring overlap. Ten environments across both workers stay tiny against Atlas limits. |
| The worker never creates collections or indexes, and sets no retention policy | Managed outside this repo | A bootstrap invocation on every deploy that declares and creates them | Collection, index and retention management belongs to the data store's owner, not to the services that use it. This repo states what its queries need instead. |
| Raw PRs keyed by tenant + repo + number, with a generated `_id` and a unique index required on the natural key | Unique compound index | A composite string `_id` | Keeps the natural key queryable field by field, and the unique index also guards against concurrent upserts. |
| Range key `mergedDate` as a `yyyy-MM-dd` string | String date | A range query on `mergedAt` | Matches how periods are expressed everywhere (inclusive UTC days), so the aggregator's range read is an exact `$gte`/`$lte` on dates, with no end-of-day arithmetic. |
| No PR titles, text, logins or emails stored | User IDs and timestamps only | Store titles and logins for display | The metrics need none of them, and leaving them out keeps personal data out of the store. Consumers needing display data are out of scope. |
| Bot flags stored per engagement | Store `isBot` | Filter bots out at ingest | Excluding bots from engagement is a metric definition, which belongs to the aggregator. Storing the flag keeps that choice there. |

## Open Questions & Future Decisions

### Resolved
1. ✅ The curated PR document shape is owned here. The aggregator copies the fixtures.
2. ✅ The index the aggregator reads by is `merged_date_range`: `tenantId, repo, mergedDate`. The data store's owner creates it.
3. ✅ The tenant source configuration is `<env>_tenant_configurations`, with one document per tenant and one section per source.
4. ✅ A repo renamed or transferred on GitHub becomes a new source unit. Its earlier curated PRs stay under the old name.
5. ✅ If a bulk upsert partly fails, the whole work item fails and is retried. Re-applying the upserts that already succeeded leaves them unchanged.

### Open
1. **Exact field names in `tenant_configurations`.** The names of the document ID, tenant ID and timestamp fields; the `github` page limit; and the fields of each repo entry (for example whether it holds a URL, or an owner and a name). `opex-web-api` defines them.

### Deferred
1. Read preference for fan-out's reads (secondary preferred). Not needed at this scale.

## References

- `docs/high-level-design.md`: § Storage-neutral business logic; § Stored data; § Fast cold starts
- `docs/intent/job-executions/job-executions-design.md`: the job execution contract this adapter implements
- GitHub ingest design (`GHI`): the meaning of each curated field (to be written)
