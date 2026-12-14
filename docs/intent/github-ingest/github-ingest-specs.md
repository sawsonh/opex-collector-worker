# GitHub ingest — EARS specs

Design: `github-ingest-design.md` (prefix `GHI`).

The **GitHub handler** is `GitHubIngestHandler`, the collection handler for `collector: github`. The **GitHub adapter** is `GitHubGraphQlClient`, which implements `GitHubPullRequestSource`. A work item's **source unit key** is the lowercase `owner/repo`.

## Collecting a range

- [x] **GHI-COL-001**: When `collect` runs, the GitHub handler shall first resolve the repository named in the payload and read its canonical `nameWithOwner`.
- [x] **GHI-COL-002**: If GitHub returns no repository for a GitHub work item, then the GitHub handler shall return a permanent failure with `SOURCE_UNIT_NOT_FOUND`.
- [x] **GHI-COL-003**: If a resolved repository's `nameWithOwner`, in lowercase, differs from the work item's source unit key, then the GitHub handler shall return a permanent failure with `SOURCE_UNIT_MOVED`.
- [x] **GHI-COL-004**: When the repository resolves, the GitHub handler shall pull the PRs merged in each UTC day of the period, in date order.
- [x] **GHI-COL-005**: The GitHub handler shall drop any pulled PR whose `mergedAt` is outside the work item's period.
- [x] **GHI-COL-006**: When every day of the period has been pulled, the GitHub handler shall call `GitHubPullRequestRepository.replaceRange` once with the curated PRs, including when there are none.
- [x] **GHI-COL-007**: If pulling any day fails, then the GitHub handler shall not call `replaceRange`.
- [x] **GHI-COL-008**: The GitHub handler shall not read the tenant source configuration.
- [x] **GHI-COL-009**: When the GitHub handler returns a permanent failure, it shall give a detail naming the rule (`repository not found`, `renamed to another name`, or `hour <HH> on <date> over 1000 results`), never the repo name or other GitHub data.

## Hand-over

- [x] **GHI-HO-001**: When `aggregateWorkItem(command, correlationId)` is called, the GitHub handler shall return an `AggregateWorkItem` with the command's tenant, collector and period, that correlation ID, and `repoUrl` = `https://github.com/` + the canonical `nameWithOwner`.
- [x] **GHI-HO-002**: When `collect` resolved the repository in the same invocation, the GitHub handler's `aggregateWorkItem` shall reuse that result.
- [x] **GHI-HO-003**: When `aggregateWorkItem` is called without `collect` having run in the same invocation, the GitHub handler shall resolve the repository again, applying GHI-COL-002 and GHI-COL-003.

## Pulling from GitHub

- [x] **GHI-API-001**: The GitHub adapter shall list a day's merged PRs with one GraphQL `search` of `type: ISSUE` and query `repo:<owner>/<name> is:pr is:merged merged:<d>T00:00:00Z..<d>T23:59:59Z`, paged 20 PRs at a time.
- [x] **GHI-API-002**: The GitHub adapter shall request each PR's number, created and merged times, author with `__typename` and `databaseId`, additions, deletions, changed files, files' `changeType`, latest ready-for-review event, commits' `totalCount` and `committedDate`, reviews with their state, submission time and comments, and conversation comments, at up to 100 items per nested connection.
- [x] **GHI-API-003**: When a PR's nested connection has more items than its first page, the GitHub adapter shall complete it with follow-up `node(id:)` queries until it's complete or GitHub's own cap is reached.
- [x] **GHI-API-004**: When a day's search reports more than 1,000 results, the GitHub adapter shall query that day hour by hour instead.
- [x] **GHI-API-005**: If one hour's search reports more than 1,000 results, then the GitHub handler shall return a permanent failure with `SEARCH_LIMIT_EXCEEDED`.
- [x] **GHI-API-006**: The GitHub adapter shall call `POST <github.apiBaseUrl>/graphql` with the JDK `HttpClient`, a 5 s connect timeout, a 30 s request timeout, `Authorization: Bearer <token>` and `User-Agent: opex-collector-worker`.
- [x] **GHI-API-007**: The GitHub adapter shall never request PR titles, bodies, comment text, logins, emails or file names.

## Rate limits

- [x] **GHI-RL-001**: When GitHub signals a rate limit (HTTP 403 or 429 with a primary or secondary rate-limit signal, or a GraphQL `RATE_LIMITED` error), the GitHub adapter shall retry with exponential backoff of 1 s, 2 s, 4 s and so on, using `Retry-After` when it's shorter than the remaining budget.
- [x] **GHI-RL-002**: The GitHub adapter shall spend at most 10 s waiting on rate limits per work item, and never sleep until a rate limit resets.
- [x] **GHI-RL-003**: If a rate limit persists once the 10 s budget is spent, or its reset is further away than the remaining budget, then the GitHub handler shall return a transient failure with `SOURCE_RATE_LIMITED`.
- [x] **GHI-RL-004**: If a response's `rateLimit.remaining` is below the expected cost of the next request (the `rateLimit.cost` reported for the previous request of the same kind — repository lookup, day search or follow-up — or 1 before the first), then the GitHub handler shall return a transient failure with `SOURCE_RATE_LIMITED` at once, without waiting.

## Errors

- [x] **GHI-ERR-001**: If a GitHub call times out, fails to connect, returns HTTP 5xx or returns a GraphQL internal error, then the GitHub handler shall return a transient failure with `SOURCE_UNAVAILABLE`.
- [x] **GHI-ERR-002**: If GitHub returns HTTP 401, then the GitHub handler shall return a transient failure with `SOURCE_AUTH_FAILED`.
- [x] **GHI-ERR-003**: If a GitHub response doesn't match the expected shape, then the GitHub handler shall return a transient failure with `UNEXPECTED`.
- [x] **GHI-ERR-004**: If storing the range throws `DataStoreUnavailableException`, then the GitHub handler shall return a transient failure with `DATA_STORE_UNAVAILABLE`.
- [x] **GHI-ERR-005**: The GitHub adapter shall log each GitHub call's operation and status, and never the token, query text or response body.

## Curation

- [x] **GHI-CUR-001**: When curating a PR, the GitHub handler shall copy `number`, `createdAt`, `mergedAt`, `additions`, `deletions` and `changedFiles` as GitHub reports them.
- [x] **GHI-CUR-002**: When curating a PR's author, reviewer or commenter, the GitHub handler shall take the ID from `databaseId` and set `isBot` when `__typename` is `Bot`.
- [x] **GHI-CUR-003**: When GitHub reports no author for a PR, review or comment (a deleted account), the GitHub handler shall keep the entry with a null ID and `isBot` false.
- [x] **GHI-CUR-004**: When curating a PR, the GitHub handler shall set `readyForReviewAt` to the latest ready-for-review event's time, or null if there is none.
- [x] **GHI-CUR-005**: When curating a PR's files, the GitHub handler shall count `changeType` `ADDED` and `COPIED` as added, `DELETED` as removed, `MODIFIED` and `CHANGED` as modified, and `RENAMED` as renamed.
- [x] **GHI-CUR-006**: When curating a PR's commits, the GitHub handler shall set `commits.count` to `totalCount`, and `firstCommittedAt` and `lastCommittedAt` to the earliest and latest fetched `committedDate`, or null with no commits.
- [x] **GHI-CUR-007**: When curating a PR's reviews, the GitHub handler shall keep every review except `PENDING` ones, with reviewer, `isBot`, `state` and `submittedAt`.
- [x] **GHI-CUR-008**: When curating a PR's comments, the GitHub handler shall keep conversation comments as kind `ISSUE` and comments attached to reviews as kind `REVIEW`, each with author, `isBot` and `createdAt`.
- [x] **GHI-CUR-009**: When curating a PR, the GitHub handler shall set `prKey` to `<tenantId>:<source unit key>:<number>` and `ingestedAt` from its injected `Clock`.
