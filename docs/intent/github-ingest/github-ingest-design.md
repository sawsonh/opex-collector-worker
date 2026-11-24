---
parent: high-level-design
prefix: GHI
---

# GitHub ingest

## Context and Design Philosophy

GitHub ingest is the collector for `collector: github`. For one tenant, one repo and one inclusive UTC date range, it pulls every pull request **merged** in that range, with what the PR metrics need. It curates each one into the `raw_github_prs` shape, and replaces the range in the store. It then gives the recorder the chained aggregate work item to hand over. Open PRs and PRs closed without merging are never collected: a merged PR is finished, so its data is final and the metrics built from it are reliable.

All tenants share one GitHub token, so GitHub's rate limits are a shared budget. The design spends it carefully: GraphQL fetches a PR and its reviews, comments, commits and files in one request, rather than one REST call each. Rate-limit waits are short and bounded.

Parts and where they live:

| Part | Package | Role |
|---|---|---|
| `GitHubIngestHandler` | `application/usecase/` | The collection handler for `github`, wrapped by `RecordingCollectionHandler` (see the job executions design) |
| `GitHubPullRequestSource` | `application/port/out/` | Port: resolve a repo, list a day's merged PRs with their details |
| `GitHubPullRequestRepository` | `application/port/out/` | Port: replace a range of curated PRs (implemented in the persistence design) |
| `GitHubGraphQlClient` and its DTOs and mappers | `infrastructure/github/` | Adapter implementing `GitHubPullRequestSource` |

## Handler contract

A collection handler has two operations, which `RecordingCollectionHandler` calls:

- **`collect(command)`** pulls, curates and stores the range. It returns success, a transient failure or a permanent failure with a category;
- **`aggregateWorkItem(command, correlationId)`** builds the chained aggregate work item. The recorder calls it after `collectedAt` is recorded, including on a retry that skips collection because the range was already collected.

## Collecting a range

`collect` runs these steps for a command with tenant *t*, repo *r* (the source unit key `owner/repo`) and period *p*:

1. **Resolve the repo.** Ask GitHub for the repository named in the payload and read its canonical `nameWithOwner`.
   - GitHub returns no repository: *rejected*, `SOURCE_UNIT_NOT_FOUND`. A token without access to a private repo looks the same.
   - The canonical name, in lowercase, differs from *r*: *rejected*, `SOURCE_UNIT_MOVED`. The repo was renamed or transferred, and the tenant's configuration needs updating; curated PRs are only ever stored under the configured source unit.
   - Otherwise the canonical name is kept for the hand-over.
2. **Pull each day.** For each UTC day *d* in *p*, in date order, list the PRs merged in `[d 00:00Z, d+1 00:00Z)`, with their details (see **Pulling from GitHub**).
3. **Curate.** Map each PR to a domain `PullRequest` (see **Curation**). A PR whose `mergedAt` falls outside *p* is dropped, guarding against search date-boundary quirks.
4. **Store.** Call `GitHubPullRequestRepository.replaceRange(t, r, p, prs)`, which deletes the range and inserts the PRs. A period with no merged PRs still replaces the range, leaving it empty.
5. Return success.

Nothing is stored until every day has been pulled, so a failure while pulling leaves the stored range as it was.

The handler doesn't check that the tenant or repo is configured. Fan-out publishes only configured repos, and a hand-published work item is taken as intended.

## The hand-over

`aggregateWorkItem` returns an `AggregateWorkItem` with the command's tenant, collector and period, the correlation ID, and `repoUrl` = `https://github.com/` + the canonical `nameWithOwner`. The aggregator requires the canonical casing, so one repo's metrics never split across casings.

If `collect` resolved the repo in this invocation, that result is reused. On a retry that skipped collection, the repo is resolved again (one small request), and the same `SOURCE_UNIT_NOT_FOUND` and `SOURCE_UNIT_MOVED` rules apply.

## Pulling from GitHub

The adapter uses the GitHub GraphQL API (`POST /graphql`) with the shared token.

**Merged PRs for a day.** One `search` query, `type: ISSUE`, with the query string:

```
repo:<owner>/<name> is:pr is:merged merged:<d>T00:00:00Z..<d>T23:59:59Z
```

It's paged 20 PRs at a time. Each PR node brings, at up to 100 items per connection:

| Data | GraphQL source |
|---|---|
| Number, created, merged | `number`, `createdAt`, `mergedAt` |
| Author | `author { __typename, ... on User { databaseId }, ... on Bot { databaseId } }` |
| Size | `additions`, `deletions`, `changedFiles` |
| Files by status | `files { nodes { changeType } }` |
| Ready for review | `timelineItems(itemTypes: READY_FOR_REVIEW_EVENT, last: 1) { createdAt }` |
| Commits | `commits { totalCount, nodes { commit { committedDate } } }` |
| Reviews | `reviews { nodes { author, state, submittedAt, comments { nodes { author, createdAt } } } }` |
| Conversation comments | `comments { nodes { author, createdAt } }` |

Any nested connection with more items than the first page is completed with follow-up queries for that PR (`node(id:)`), until it's complete or GitHub's own cap is reached (250 commits, 3,000 files per PR).

**The 1,000-result search cap.** GitHub search returns at most 1,000 results per query. Each day is a separate query. If a day's `issueCount` exceeds 1,000, the day is split into hours, each queried separately. If a single hour still exceeds 1,000, the work item is *rejected* with `SEARCH_LIMIT_EXCEEDED`, which no real repo is expected to hit.

**Search freshness.** GitHub's search index can lag behind merges by a few minutes. Fan-out runs at 02:00 UTC, two hours after the last day ends.

**HTTP.** The adapter uses the JDK `HttpClient`: connect timeout 5 s, request timeout 30 s, `Authorization: Bearer <token>`, `User-Agent: opex-collector-worker`. The base URL is a per-profile setting (`github.apiBaseUrl`, `https://api.github.com`), so tests point it at WireMock.

## Rate limits and errors

**Backoff.** On a rate-limit response (HTTP 403 or 429 with a rate-limit signal, primary or secondary, or a GraphQL `RATE_LIMITED` error), the adapter retries with exponential backoff (1 s, 2 s, 4 s, …), honouring `Retry-After` when it's shorter than the remaining budget. Total waiting per work item is capped at 10 s. When the budget is spent, or a reset is further away than the budget allows, the work item fails transiently, and the queue brings it back after its retry delay. The adapter never sleeps until a reset.

**Budget awareness.** Each response's `rateLimit { cost, remaining, resetAt }` is read. The expected cost of the next request is the `cost` GitHub reported for the previous request of the same kind (repository lookup, day search, follow-up), or 1 before the first. If `remaining` is below that expected cost, the work item fails transiently at once, without spending the backoff.

| Condition | Result | Category |
|---|---|---|
| Rate limited after backoff, or budget exhausted | *failed* | `SOURCE_RATE_LIMITED` |
| Timeout, connection error, HTTP 5xx, GraphQL internal errors | *failed* | `SOURCE_UNAVAILABLE` |
| HTTP 401 (bad or expired token) | *failed* | `SOURCE_AUTH_FAILED` |
| Repository not found | *rejected* | `SOURCE_UNIT_NOT_FOUND` |
| Repository renamed or transferred | *rejected* | `SOURCE_UNIT_MOVED` |
| An hour with more than 1,000 merged PRs | *rejected* | `SEARCH_LIMIT_EXCEEDED` |
| A response that doesn't match the expected shape | *failed* | `UNEXPECTED` |
| The store is unavailable | *failed* | `DATA_STORE_UNAVAILABLE` |

Every rejection carries a short detail naming the rule, never the repo name or any GitHub data: `repository not found`, `renamed to another name`, or `hour <HH> on <date> over 1000 results`.

A bad token is a *failure*, not a rejection, so the work items retry and then reach the dead-letter queue, where they can be redriven once the token is fixed. Every log line about a GitHub call carries the operation and status, never the token, query text, or response body.

## Curation

Each PR maps to a domain `PullRequest`, stored as the persistence design's `raw_github_prs` document:

| Stored field | Taken from |
|---|---|
| `number`, `createdAt`, `mergedAt` | As GitHub reports them |
| `author.id`, `author.isBot` | `databaseId`; `isBot` when `__typename` is `Bot` |
| `readyForReviewAt` | The latest ready-for-review event, or null if the PR was never a draft |
| `size.additions`, `size.deletions`, `size.changedFiles` | As GitHub reports them |
| `size.files.*` | Counts of `changeType`: `ADDED` and `COPIED` → added; `DELETED` → removed; `MODIFIED` and `CHANGED` → modified; `RENAMED` → renamed |
| `commits.count` | `totalCount` |
| `commits.firstCommittedAt`, `commits.lastCommittedAt` | Earliest and latest `committedDate` among the commits fetched; null with no commits |
| `reviews` | Every submitted review (a `PENDING` review is left out): reviewer, `isBot`, `state`, `submittedAt` |
| `comments` | Conversation comments as `ISSUE`, and comments attached to reviews as `REVIEW`: author, `isBot`, `createdAt` |
| `prKey` | `<tenantId>:<owner/repo>:<number>`, with the lowercase source unit key |
| `ingestedAt` | The handler's `Clock` |

**Deleted accounts.** GitHub reports no author for a deleted account. The author's ID is then null and `isBot` false, and the entry is kept, because an engagement still happened.

Titles, bodies, comment text, logins, emails and file names are never requested, so they can't be stored or logged.

## Decisions & Alternatives

| Decision | Chosen | Alternatives Considered | Rationale |
|---|---|---|---|
| API | GraphQL search with nested connections | REST: search, then pull, reviews, review comments, issue comments, commits, files and timeline calls per PR | REST needs about 7 calls per PR. GraphQL fetches a page of PRs with their details in one request, which matters with one token shared by every tenant. |
| Finding merged PRs | Search with a `merged:` UTC range per day | Listing closed PRs sorted by update time and filtering by `mergedAt` | Search selects exactly the merged PRs in the range. Update time changes with every late comment, so listing would walk far more PRs. |
| Search cap | One query per day, split into hours above 1,000; reject above 1,000 in an hour | Ignore the cap; page by `created` date | Per-day queries keep normal repos at one query, and the split covers unusually busy days without silent truncation. |
| Store only after every day is pulled | Pull all, then replace | Replace day by day | A failure partway leaves the stored range as it was, rather than half new and half old. |
| A renamed or transferred repo | Rejected with `SOURCE_UNIT_MOVED` | Follow the redirect and store under the new name; store under the old name | Curated PRs and job executions are keyed by the configured source unit. Storing under another name would desynchronise fan-out, and storing under the old name would send the aggregator a name it can't find. The tenant updates its configuration, and the new name becomes a new source unit. |
| Canonical casing for the aggregate | Resolved from GitHub, also on a retry that skipped collection | Use the configured casing; store the casing in job executions | The aggregator requires the canonical casing. Resolving costs one small request and keeps the shared job execution document unchanged. |
| No configuration check in ingest | Trust the work item | Read the tenant configuration per work item | Fan-out publishes only configured repos. An extra read per work item buys nothing for those, and a hand-published item is intended. |
| Bad token | *failed* (`SOURCE_AUTH_FAILED`) | *rejected* | Nothing is wrong with the work item itself. After the token is fixed, the dead-lettered items can be redriven. |
| A rename between collection and a retried hand-over | Accepted: the hand-over is rejected with `SOURCE_UNIT_MOVED`, and the range stays collected but unaggregated | Hand over with the configured casing on the skip path | It needs a rename inside the retry window of a failed hand-over. The dead-lettered message shows it. Handing over the configured casing would split one repo's metrics across casings in the aggregator. |
| Expected request cost | The `cost` of the previous request of the same kind, or 1 | Estimate from the query shape; ignore cost | GitHub reports cost only after a request; the previous one of the same kind is a close, cheap estimate. |
| Deleted authors kept | Null ID, `isBot` false | Drop the entry | The engagement happened, and dropping it would skew engagement metrics. |
| Bot detection | GraphQL `__typename` `Bot` | A name list (`dependabot`, `[bot]` suffix) | GitHub's own typing is exact and needs no upkeep. |

## Open Questions & Future Decisions

### Resolved
1. ✅ Only merged PRs are collected.
2. ✅ A repo renamed or transferred on GitHub is rejected with `SOURCE_UNIT_MOVED`.
3. ✅ Ingest doesn't check the tenant configuration.

### Open
1. **The `github` page limit in `tenant_configurations`.** The tenant configuration holds a page limit for GitHub. This design pages by its own fixed sizes and caps. If the page limit is meant to cap how much is pulled per tenant, fan-out would need to carry it in the payload. Its meaning and field name depend on `opex-web-api`.

### Deferred
1. **A work item that can't finish within the function timeout.** A very busy repo over a 7-day range could take longer than the function timeout, fail on every attempt, and reach the dead-letter queue. Shorter ranges by hand are the remedy. A time budget per work item can come later if it happens.
2. **GitHub Enterprise Server.** Only `github.com` is supported.

## References

- `docs/high-level-design.md`: § Respecting source rate limits; § Data flow
- `docs/intent/job-executions/job-executions-design.md`: `RecordingCollectionHandler` and the hand-over
- `docs/intent/persistence/persistence-design.md`: the `raw_github_prs` document and range replacement
- `docs/intent/work-item-contract/work-item-contract-design.md`: the GitHub payload and the aggregate work item
- GitHub GraphQL API: `search`, `PullRequest`, rate limits; search query syntax for `is:merged` and `merged:` ranges
