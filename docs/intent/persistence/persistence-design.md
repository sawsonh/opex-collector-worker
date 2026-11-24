---
parent: high-level-design
prefix: PER
---

# Persistence

## Context and Design Philosophy

The persistence adapter is the only part of the collector that knows the data is in MongoDB. It implements the storage-neutral ports with the MongoDB Java driver (sync) against Atlas, and it owns:

- the database binding and collection names;
- the document DTOs and their mappers;
- write mechanics (range replacement for `raw_*`, conditional updates for job executions);
- connection handling under SnapStart;
- `DataStoreHealth` (the health check).

Everything above it deals in domain types and the neutral `DataStoreUnavailableException`.

It lives in `core/.../infrastructure/persistence/`. `DataStoreHealth` sits in that package, and everything MongoDB-specific sits in `persistence/mongodb/`.

## Connection

`MongoClientHolder` creates one `MongoClient` lazily, on first use, and reuses it for the life of the execution environment. Creation is thread-safe; first use is always inside an invocation. Building the object graph during SnapStart initialisation therefore never opens a connection or reads `opex/<env>/shared/mongodb`, and the snapshot holds no connection or secret.

`CoreWiring` passes the holder a memoised supplier of the MongoDB settings. On first call it reads, through `SecretProvider`, the secret named by `OPEX_MONGODB_SECRET_NAME` (by convention `opex/<env>/shared/mongodb`), which `AwsWiring` passes in as a plain value, and takes `mongodb-uri`, `mongodb-user`, `mongodb-pass` and `mongodb-database` from it. The client is built from `mongodb-uri`, with `mongodb-user` and `mongodb-pass` applied as the credential (SCRAM, authentication database `admin`), so credentials never need to be embedded in the URI.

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

### Database binding

Each environment has its own database on the one Atlas cluster (`opex_local`, `opex_qa` or `opex_prod`). Its name is the `mongodb-database` key of the same secret, read with the other three keys on first use. No environment variable or config file names it.

`MongoClientHolder` is the only place that selects a database. Alongside the client, it hands out the `MongoDatabase` named by `mongodb-database`, and every repository and `DataStoreHealth` works through that object. Nothing else calls `getDatabase`. Any database name in the path of `mongodb-uri` is ignored, so the URI decides only where the cluster is and how to connect.

A missing or empty key in the secret (`mongodb-uri`, `mongodb-user`, `mongodb-pass` or `mongodb-database`) fails the first use with a configuration error naming the key, never its value. The health check resolves all four keys, so a deploy whose secret lacks one fails the smoke test.

## Collection names

`CollectionNames` holds the collection names as constants: `raw_github_prs`, `job_executions` and `tenant_configurations`. They're the same in every environment; the database is what differs. Repositories take their names from `CollectionNames`, never from string literals of their own.

## Health check

`DataStoreHealth.checkHealth()` runs the `ping` command against the configured database, bounded by `serverSelectionTimeout`. It reads and writes no data.

## Curated PR document

Collection: `raw_github_prs`, a **time-series collection** with `timeField: "mergedAt"` and `metaField: "meta"`. It's created outside this repo before the first write. One document per merged PR. This shape is the stored-data contract `opex-aggregator-worker` reads. This repo owns it, and the aggregator copies the test fixtures in `core/src/test/resources/fixtures/persistence/raw_github_prs/` for its contract tests. The GitHub ingest design defines how each field is obtained. This design defines how it's stored.

| Field | BSON type | Meaning |
|---|---|---|
| `mergedAt` | date | When the PR was merged. The time field |
| `meta.tenantId` | ObjectId | The tenant's `ObjectId` |
| `meta.repo` | string | Source unit: lowercase `owner/repo` |
| `prKey` | string | `<tenantId>:<repo>:<number>`, with the tenant ID as 24 lowercase hex characters; the PR's identity across stores |
| `number` | int32 | PR number |
| `author.id` | int64 or null | GitHub numeric user ID of the PR author; null for a deleted account |
| `author.isBot` | bool | Whether the author is a bot account |
| `createdAt` | date | When the PR was opened |
| `readyForReviewAt` | date or null | When the PR was last marked ready for review; null if it was never a draft |
| `size.additions`, `size.deletions`, `size.changedFiles` | int32 | Lines added, lines deleted, files changed |
| `size.files.added`, `.removed`, `.modified`, `.renamed` | int32 | Changed files by status |
| `commits.count` | int32 | Number of commits |
| `commits.firstCommittedAt`, `commits.lastCommittedAt` | date or null | Earliest and latest commit's committer date |
| `reviews` | array | `{ reviewerId: int64 or null, reviewerIsBot: bool, state: string, submittedAt: date }`, one per review submission |
| `comments` | array | `{ authorId: int64 or null, authorIsBot: bool, kind: "ISSUE" or "REVIEW", createdAt: date }`, one per conversation or inline review comment |
| `ingestedAt` | date | When this document was written |

`_id` is generated by the driver and nothing reads it.

Example:

```json
{
  "mergedAt": { "$date": "2026-11-22T15:42:10Z" },
  "meta": { "tenantId": { "$oid": "6b0480d6e2f81b78584bc4d6" }, "repo": "acme/widgets" },
  "prKey": "6b0480d6e2f81b78584bc4d6:acme/widgets:1287",
  "number": 1287,
  "author": { "id": { "$numberLong": "5832190" }, "isBot": false },
  "createdAt": { "$date": "2026-11-20T09:15:03Z" },
  "readyForReviewAt": { "$date": "2026-11-20T11:02:47Z" },
  "size": {
    "additions": 412, "deletions": 87, "changedFiles": 9,
    "files": { "added": 3, "removed": 1, "modified": 4, "renamed": 1 }
  },
  "commits": {
    "count": 6,
    "firstCommittedAt": { "$date": "2026-11-19T16:20:11Z" },
    "lastCommittedAt": { "$date": "2026-11-22T14:58:30Z" }
  },
  "reviews": [
    { "reviewerId": { "$numberLong": "7710342" }, "reviewerIsBot": false, "state": "COMMENTED", "submittedAt": { "$date": "2026-11-20T13:30:00Z" } },
    { "reviewerId": { "$numberLong": "7710342" }, "reviewerIsBot": false, "state": "APPROVED", "submittedAt": { "$date": "2026-11-22T10:05:44Z" } }
  ],
  "comments": [
    { "authorId": { "$numberLong": "41898282" }, "authorIsBot": true, "kind": "ISSUE", "createdAt": { "$date": "2026-11-20T09:16:10Z" } },
    { "authorId": { "$numberLong": "7710342" }, "authorIsBot": false, "kind": "REVIEW", "createdAt": { "$date": "2026-11-20T13:29:51Z" } }
  ],
  "ingestedAt": { "$date": "2026-11-23T02:00:41Z" }
}
```

The document holds everything the aggregator needs and nothing more. The aggregator, not this repo, defines the metrics:

| Metric | Derived from |
|---|---|
| Cycle time | `createdAt` (or `readyForReviewAt`, or `commits.firstCommittedAt`) to `mergedAt` |
| Complexity | `size` |
| Number of comments | `comments`, and `reviews` if submissions count |
| Time to first engagement | `createdAt` to the earliest `comments.createdAt` or `reviews.submittedAt` by someone other than the author |
| First engagement to merge | That first engagement to `mergedAt` |

The document holds no titles, bodies, comment text, logins, emails or file names. Engagement is carried as user IDs and timestamps only.

A UTC day `d` is the half-open range `mergedAt` ≥ `d`T00:00Z and < `d+1`T00:00Z. A period `periodStart`..`periodEnd` (inclusive days) is `mergedAt` ≥ `periodStart`T00:00Z and < (`periodEnd` + 1 day)T00:00Z.

## Writes

- **Curated PRs: replace the range** (`GitHubPullRequestRepository.replaceRange(tenant, repo, period, prs)`). A time-series collection supports neither upserts nor unique indexes, so a work item replaces its range instead:
  1. `deleteMany` on `meta.tenantId`, `meta.repo` and the period's `mergedAt` range;
  2. then `insertMany`, unordered, in batches of at most 500, of the curated PRs merged in that range.

  Processing a range twice leaves exactly what processing it once does, and a re-run picks up reviews and comments added since. If the insert fails partway, the work item fails, and the retry deletes and inserts again. Between the delete and the insert the range is briefly empty or partial. Nothing reads it in that window, because `collectedAt` is set, and the chained aggregate published, only after the insert succeeds.
- **Job executions** (an ordinary collection). Each port method is one `findOneAndUpdate` (or `updateOne`) on `_id` = correlation ID, written as an **update pipeline** so each rule holds in one atomic statement:
  - `recordCollecting` upserts. It writes the identity fields only on insert, and returns the document so the recorder can see `collectedAt` and detect a correlation ID conflict;
  - `status` uses `$cond`, so a collection status never replaces `COLLECTED` or an aggregation status;
  - `collectedAt` uses `$ifNull` on itself, so it's set once.

## Reads

- **`latestCollectedPeriodEnds(tenant, collector, sourceUnits)`:** one aggregation per call:
  - `$match` on tenant, collector, `sourceUnit $in` and `collectedAt` existing;
  - then `$sort periodEnd: -1`;
  - then `$group` by source unit taking the `$first` `periodEnd`.

  Source units with no match are absent from the result.

## Tenant source configuration

Collection: `tenant_configurations`. `opex-web-api` owns and writes it. This worker only reads it.

Its tenant ID is the `_id` of the tenant's document in `tenants`, which `opex-web-api` also owns. This worker never reads `tenants`: the tenant source configuration alone decides what's collected, whatever the tenant's type.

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

`SourceConfigRepository` is read-only. It maps each document's sections for the registered collectors to the domain's list of `(tenant, collector, source unit, target)` entries, normalising GitHub repos to the source unit form and keeping the repo URL as configured as the target. It ignores sections for collectors that aren't registered, and fields it doesn't know. An entry that can't be mapped is skipped with a `WARN` naming the tenant.

## Errors

- **Unavailable store.** Driver exceptions that mean the store couldn't be reached are translated at the adapter boundary into `DataStoreUnavailableException`, which use cases treat as transient: timeouts, server selection, socket and network errors, and not-primary.
- **Anything else** propagates as an unexpected failure.

No driver or BSON type crosses the adapter boundary.

## Testing

Repository and `DataStoreHealth` tests run against a MongoDB Testcontainer on the same major version as the Atlas cluster. Test setup creates `raw_github_prs` as a time-series collection with the same options as in Atlas. They cover:

- range replacement: processing a range twice leaves the same documents, and adjacent days and other tenants and repos are untouched;
- that tenant IDs are written and filtered as `ObjectId`s, never strings;
- the status rules under repeated and out-of-order writes;
- the recovery query;
- job execution writes into a collection that doesn't exist yet, which MongoDB creates on first write;
- that every read and write goes to the configured database, even when the URI names another one.

The raw PR fixtures are generated from these tests' documents, so the fixtures the aggregator copies always match what's written.

## Decisions & Alternatives

| Decision | Chosen | Alternatives Considered | Rationale |
|---|---|---|---|
| Lazy client creation in a holder | Create on first use | Create in `CoreWiring`; create in a SnapStart `afterRestore` hook | Nothing connection-related can be in the snapshot, and the code is the same on every host. A restore hook is AWS-specific and would still need a lazy fallback for non-SnapStart runs. |
| Pool size 2 | 2 | Driver default (100) | One work item per invocation needs one connection, plus one for monitoring overlap. Ten environments across both workers stay tiny against Atlas limits. |
| The database is named by `mongodb-database` in the shared secret, bound once in `MongoClientHolder` | A per-profile config setting; an environment variable; the database named in the `mongodb-uri` path; each repository calling `getDatabase` itself | The secret already describes the environment's Atlas access for every opex service, so all of them agree on the database without each repeating it in config. An explicit key doesn't depend on how the URI is written. One binding point means no repository can reach another database by mistake. |
| `raw_github_prs` is a time-series collection with `meta` = `{tenantId, repo}` and time = `mergedAt` | An ordinary collection with natural-key upserts and a unique index | A merged PR is a finished event, read by tenant, repo and merge time, which is what time-series storage is built for. Upserts and uniqueness are given up for it. |
| `meta` holds the tenant and repo, not the PR number | `meta` = `prKey` | MongoDB groups documents with the same `meta` into buckets. A per-PR `meta` would give every PR its own bucket, losing the storage and query benefits. |
| Idempotency by deleting the work item's range, then inserting | Plain inserts; upserts (unsupported on time-series) | Retries and re-runs must not duplicate PRs. Deleting by `meta` and time range needs no unique index. Two runs of the same range at the same moment can still store a PR twice, which is accepted as rare. |
| No index on `prKey` | A secondary index | Nothing queries by `prKey`; it identifies a PR for consumers that deduplicate or join. |
| The range is `mergedAt` as a half-open UTC interval | A separate `mergedDate` string | `mergedAt` is the time field, so range reads use the time-series index directly, and a second date field would duplicate it. |
| No PR titles, text, logins or emails stored | User IDs and timestamps only | Store titles and logins for display | The metrics need none of them, and leaving them out keeps personal data out of the store. Consumers needing display data are out of scope. |
| Bot flags stored per engagement | Store `isBot` | Filter bots out at ingest | Excluding bots from engagement is a metric definition, which belongs to the aggregator. Storing the flag keeps that choice there. |

## Open Questions & Future Decisions

### Resolved
1. ✅ The curated PR document shape is owned here. The aggregator copies the fixtures.
2. ✅ The tenant source configuration is `tenant_configurations`, with one document per tenant and one section per source.
3. ✅ A repo renamed or transferred on GitHub becomes a new source unit. Its earlier curated PRs stay under the old name.
4. ✅ If the insert partly fails, the whole work item fails and is retried, and the retry replaces the range again.

### Open
1. **Exact field names in `tenant_configurations`.** The names of the document ID, tenant ID and timestamp fields; the `github` page limit; and the fields of each repo entry (for example whether it holds a URL, or an owner and a name). `opex-web-api` defines them.

### Deferred
1. Read preference for fan-out's reads (secondary preferred). Not needed at this scale.

## References

- `docs/high-level-design.md`: § Storage-neutral business logic; § Stored data; § Fast cold starts
- `docs/intent/job-executions/job-executions-design.md`: the job execution contract this adapter implements
- GitHub ingest design (`GHI`): the meaning of each curated field (to be written)
