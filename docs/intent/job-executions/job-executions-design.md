---
parent: high-level-design
prefix: JOB
---

# Job Executions

## Context and Design Philosophy

A job execution is the status record of one **work-item chain**: one collection job and the aggregate chained from it, identified by their shared correlation ID. It covers one tenant, one external source and source unit, and one date range. Both workers write the same document:

- the collector creates it and records collection;
- the aggregator records aggregation.

It serves two readers:

- **people**, asking what ran for whom, over which dates, and how far it got;
- **fan-out**, which asks one question only: what's the latest `periodEnd` that has been collected for this tenant × external source × source unit?

The collection is shared with `opex-aggregator-worker`. The document shape and the meaning of its fields are therefore a **cross-repo contract**, defined identically in both repos, and this design is the collector's copy. Changes are additive (new optional fields) and are made in both repos.

Job executions are mostly informational. They never lock, gate or control a running job; the queue owns delivery and retries. The one field with weight is `collectedAt`: when it's present, the range was collected successfully, and fan-out builds the next range from that record's `periodEnd`.

## Document contract

Collection: `job_executions`, in the environment's database. One document per correlation ID.

| Field | BSON type | Written by | Meaning |
|---|---|---|---|
| `_id` | string | Collector (on create) | The correlation ID, a lowercase canonical UUID |
| `tenantId` | ObjectId | Collector (on create) | The tenant's `ObjectId` |
| `collector` | string | Collector (on create) | The external source: `github`, … |
| `sourceUnit` | string | Collector (on create) | The source unit within that source, normalised (see **Source unit**) |
| `periodStart` | string | Collector (on create) | `yyyy-MM-dd`, UTC, inclusive |
| `periodEnd` | string | Collector (on create) | `yyyy-MM-dd`, UTC, inclusive |
| `status` | string | Both | How far the chain has got (see **Status**) |
| `collectedAt` | date | Collector | When collection first succeeded. Present means the range was collected |
| `aggregatedAt` | date | Aggregator | When aggregation first succeeded. Present means the range was aggregated |

Dates are stored as ISO strings, so lexical order is date order and there's no time-zone ambiguity. Instants are BSON dates in UTC. Each worker ignores, and never removes, fields it doesn't know.

Attempt history and failure reasons aren't stored. Every log line for a work item carries its correlation ID, so they can be found in the logs.

### Source unit

The source unit is what fan-out tracks within an external source. Both repos must derive it identically:

| Collector | Source unit | Derived from |
|---|---|---|
| `github` | `owner/repo`, lowercase | The repo URL: the first two path segments of `https://github.com/<owner>/<repo>`, with any `.git` suffix or trailing slash removed |

GitHub owner and repo names are case-insensitive, so `Acme/Widgets` and `acme/widgets` are one source unit. Fan-out applies the same normalisation to the repos in the tenant configuration.

### Status

| Status | Set by | Meaning |
|---|---|---|
| `COLLECTING` | Collector | A collection attempt is running, or crashed or timed out |
| `COLLECTION_FAILED` | Collector | The latest collection attempt failed transiently; the queue will retry it |
| `COLLECTION_REJECTED` | Collector | Collection can never succeed; the message went to the dead-letter queue |
| `COLLECTED` | Collector | Collection succeeded and the chained aggregate is being handed over |
| `AGGREGATING`, `AGGREGATION_FAILED`, `AGGREGATION_REJECTED`, `AGGREGATED` | Aggregator | The aggregation step, defined by `opex-aggregator-worker` |

Statuses only move forward through the chain:

- **The collector never overwrites an aggregation status.** A late or duplicate collection delivery can't move a chain backwards.
- **Once `COLLECTED`, a later collection attempt doesn't change the status**, whether it's starting or failing.
- **`collectedAt` and `aggregatedAt` are set once** (the first success) and never changed or removed.
- **The fields marked "on create"** are written only when the document is created, and never changed afterwards.

## Recording a collection

Recording wraps every collector's collection handler. `RecordingCollectionHandler`, in `application/execution/`, decorates each handler in the dispatcher's routing map, so no collector can forget to record and no collector repeats the logic.

1. **Start.** Call `recordCollecting(identity, now)`. This creates the document if it's missing; otherwise it sets `COLLECTING` where the status rules allow.
   - **The write fails:** the result is a transient failure, and nothing else is done.
   - **The document exists for a different chain:** that is, a different tenant, collector, source unit or period under the same correlation ID. The result is a permanent failure with `CORRELATION_ID_CONFLICT`, and the document is left unchanged.
2. **Already collected.** If the document already has `collectedAt`, skip collection and go to step 4. This happens with a duplicate delivery, or a retry after the hand-over failed. The curated data for the range is already stored, so GitHub isn't called again.
3. **Collect.** Run the handler: pull the data, curate it and store it, replacing the range. Then call `recordCollected(correlationId, now)`, which sets `collectedAt` (if not set) and `COLLECTED`.
   - **`recordCollected` fails:** the result is a transient failure with `DATA_STORE_UNAVAILABLE`. The retry collects again, because `collectedAt` is still absent, and replacing the range makes that safe.
4. **Hand over.** Ask the handler for the chained aggregate work item (`aggregateWorkItem`) and publish it. The handler builds it, because its payload is collector-specific.
   - The record is written before publishing, so the aggregator always finds the chain collected.
   - **Publishing fails** (`WorkItemPublishException`): the result is a transient failure with `HANDOVER_FAILED`.
5. **Failures.**
   - **Transient failure** in steps 3–4: call `recordCollectionFailed`. The status becomes `COLLECTION_FAILED` where the status rules allow, so it stays `COLLECTED` if the failure was in the hand-over.
   - **Permanent failure:** call `recordCollectionRejected` (`COLLECTION_REJECTED`, under the same rule).
   - **An exception** escapes the handler's `collect` or the hand-over: the recorder catches it, treats it as a transient failure with `UNEXPECTED`, and records it as above. The job execution therefore never stays `COLLECTING` because of an exception.
   - **The failure write itself fails:** this is logged, and the original result is returned.

Time comes from an injected `Clock` (UTC).

If the hand-over fails on every attempt, the message ends in the collector's dead-letter queue and the document stays `COLLECTED` with no `aggregatedAt`. Fan-out treats the range as collected and doesn't re-run it. Redriving the message re-runs only the hand-over.

## Port

`JobExecutionRepository` (`application/port/out/`) uses domain types only:

| Method | Used by | Behaviour |
|---|---|---|
| `recordCollecting(JobExecutionIdentity, Instant)` | Recorder | Creates or updates the document as in step 1. Returns whether it's already collected, or signals a correlation ID conflict |
| `recordCollected(CorrelationId, Instant)` | Recorder | Sets `collectedAt` once, and `COLLECTED` |
| `recordCollectionFailed(CorrelationId, Instant)` | Recorder | Sets `COLLECTION_FAILED` where the status rules allow |
| `recordCollectionRejected(CorrelationId, Instant)` | Recorder | Sets `COLLECTION_REJECTED` where the status rules allow |
| `latestCollectedPeriodEnds(TenantId, Collector, Set<SourceUnit>)` | Fan-out | Returns a `Map<SourceUnit, LocalDate>` with the latest `periodEnd` among documents that have `collectedAt`, for source units that have one |

Each method is a single atomic write or read. Any failure to reach the store surfaces as the neutral `DataStoreUnavailableException`, never as a driver type.

## Decisions & Alternatives

| Decision | Chosen | Alternatives Considered | Rationale |
|---|---|---|---|
| One document per work-item chain, keyed by correlation ID | Per chain, `_id` = correlation ID | One document per queue message, with a job type and an attempts array | One record shows how far a tenant × source × range got through both workers. `collectedAt` and `aggregatedAt` sit side by side, and a missing `aggregatedAt` shows a stuck hand-over or aggregation. |
| Fan-out decides from `periodEnd` of collected documents | `periodEnd` where `collectedAt` exists | The latest `collectedAt` timestamp as a watermark | `collectedAt` says when a range was collected, not which dates. A hand re-run of an old range would otherwise make fan-out skip every day in between. |
| `collectedAt` present is the success signal | `collectedAt` | A sticky `SUCCEEDED` status | One field, set once and never cleared, can't be undone by a late or duplicate failure, and it also says when. |
| Statuses only move forward through the chain | Forward-only | Status always mirrors the latest write | Collector and aggregator write the same document. A late collection delivery mustn't hide that aggregation happened. |
| A retry of an already collected chain skips collection | Skip to the hand-over | Collect again on every retry | Saves GitHub calls against the shared PAT when only the hand-over failed. The curated data for the range is already stored. |
| No attempt history or failure reasons in the document | Logs only, found by correlation ID | An attempts array with categorised reasons | Keeps the shared contract small. Logs carry every attempt with its correlation ID. |
| The recorder catches every exception from collection and hand-over | Catch, record `COLLECTION_FAILED`, return `UNEXPECTED` | Let exceptions reach the dispatcher's catch-all | The dispatcher can't record anything, so the job execution would stay `COLLECTING` and look like a crash. |
| A failed hand-over has its own category | `HANDOVER_FAILED` | `UNEXPECTED` | Dead-lettered hand-over failures, which only need a redrive, are told apart from bugs. |
| Same correlation ID with a different identity is rejected | `CORRELATION_ID_CONFLICT` | Overwrite the identity; create a second document | A correlation ID names exactly one tenant × source × range, so a clash can only come from a hand-published mistake, and the existing record stays truthful. |

## Open Questions & Future Decisions

### Resolved
1. ✅ The source unit form is lowercase `owner/repo` for GitHub. `opex-aggregator-worker` must derive it identically.
2. ✅ Additive changes: either repo can add an optional field first, and the other ignores fields it doesn't know.

## References

- `docs/high-level-design.md`: § Job executions and recovery; § Stored data
- `docs/intent/inbound-dispatch/inbound-dispatch-design.md`: correlation ID resolution, outcomes and categories
- `docs/intent/persistence/persistence-design.md`: the MongoDB implementation of these rules
- `opex-aggregator-worker`: its job executions design, which must match this contract and defines the aggregation statuses
