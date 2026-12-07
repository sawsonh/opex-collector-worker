---
parent: high-level-design
prefix: FAN
---

# Fan-out

## Context and Design Philosophy

Fan-out is the collector's daily producer. Once a day it decides, for every configured source unit of every tenant, which UTC days still need collecting, and publishes one ingest work item per source unit to the collector queue. It never collects data itself and never publishes aggregate work.

It's stateless. Everything it needs is read fresh on each run: what's configured (the tenant source configuration) and what's been collected (job executions). A missed or failed run therefore needs no repair: the next run sees the same gap and publishes it, folded into a longer range.

`FanOutUseCase` lives in `application/usecase/`. The dispatcher's `scheduleTick()` calls it.

## Inputs

| Input | Port | What fan-out takes from it |
|---|---|---|
| Tenant source configuration | `SourceConfigRepository.configuredSourceUnits()` | Every `(tenant, collector, source unit, target)` that is configured, where the target is what the collector's payload needs (for GitHub, the repo in its configured casing) |
| Collected ranges | `JobExecutionRepository.latestCollectedPeriodEnds(tenant, collector, sourceUnits)` | The latest collected `periodEnd` per source unit |
| Today | Injected `Clock` (UTC) | The current UTC date at the start of the run |
| Recovery window | `AppConfig` (per profile, 7 days) | How far back a range may start |

Configured source units are de-duplicated by `(tenant, collector, source unit key)`. A repo listed twice by a tenant, for example in different letter case, is published once, using the first entry's target. Entries the configuration adapter can't map are already skipped there, with a `WARN` naming the tenant.

## Choosing a range

For each configured source unit, with *today* the run's UTC date:

- `yesterday` = today − 1 day;
- `windowStart` = today − recovery window (7 days back, so the window is the 7 days ending yesterday);
- `latest` = the latest collected `periodEnd` for the source unit, if any.

| Case | `periodStart` | `periodEnd` |
|---|---|---|
| No collected range (a new source unit) | `windowStart` | `yesterday` |
| `latest` + 1 day is before `windowStart` (collection failed for longer than the window) | `windowStart` | `yesterday` |
| Otherwise | `latest` + 1 day | `yesterday` |

If `periodStart` is after `yesterday` (the source unit is already collected up to yesterday), nothing is published for it. A range is therefore never empty, never includes today, and never spans more than the recovery window, so it always passes the work-item contract's period check.

Fan-out reads `periodEnd` only from job executions that have `collectedAt`. Failed, rejected and still-running chains don't count as collected, so their days are offered again.

## Publishing

For each range, fan-out builds an `IngestWorkItem`:

- the tenant, collector, period and target;
- a **new correlation ID**: a random UUID, created during the run (never during SnapStart initialisation).

It publishes them through `WorkItemPublisher.publishAll(items)`, which sends them in batches (on AWS, SQS `SendMessageBatch` of up to 10) and reports the items that failed to send. Items are built and published in a stable order (tenant, collector, source unit key), so runs and tests are repeatable.

Fan-out reads the job executions of one tenant and collector at a time, then publishes that tenant's items, before moving to the next tenant. Memory stays bounded by one tenant's source units.

## Failures

A run either publishes everything it intended or reports what it missed. It never re-publishes after a partial success, because a duplicate work item for a range that's already queued can run alongside the original and store items twice.

| Failure | Result |
|---|---|
| Reading the source configuration fails | Nothing has been published. The run fails (the exception propagates), and the scheduler retries it |
| Reading one tenant's job executions fails | That tenant is skipped with an `ERROR` naming it. The run continues with the next tenant |
| Some items fail to send | Each is logged at `ERROR` with its tenant, correlation ID, source unit and period. The run continues |
| Every tenant failed before anything was published | The run fails, and the scheduler retries it |

When the run ends having published at least one item, it returns normally, even if some tenants or items failed. A skipped range has no `collectedAt`, so the next daily run publishes it again, folded into its range.

## Logging

- **One line per published item**, at `INFO`, with `tenantId`, `correlationId`, `collector`, the source unit key and the period as structured fields. The fields are set in the logging context for that line and cleared after it.
- **One summary line per run**, at `INFO`: tenants read, source units configured, items published, items failed, tenants skipped.

The summary is the run's health signal. A run that published nothing because everything was already collected is normal, and logs zero items.

## Decisions & Alternatives

| Decision | Chosen | Alternatives Considered | Rationale |
|---|---|---|---|
| One work item per source unit, covering the whole gap | One range per source unit per run | One work item per missing day | A failed day folds into the next range, so there's one work item to track per source unit. A healthy run is still one day. |
| Range start capped at the recovery window | `max(latest + 1, windowStart)` | No cap | Bounds the GitHub calls a long outage or a new repo can trigger against the shared token. Older days need a hand-published work item. |
| Only `collectedAt` counts as collected | Ignore status, failed and rejected chains | Treat a recent `COLLECTING` chain as in progress and skip it | Job executions never gate work. A chain left `COLLECTING` by a crash would otherwise block its days. The cost is that a range still queued at run time is published again. |
| No re-publishing after a partial success | Fail the run only when nothing was published | Throw on any failure so the scheduler retries the whole run | A scheduler retry would re-publish every range already sent, each with a new correlation ID, and those duplicates could run alongside the originals. Ranges skipped today are picked up tomorrow anyway. |
| Per-tenant isolation | Skip a failing tenant and continue | Abort the whole run | One tenant's bad data or a transient read error doesn't hold up every other tenant. |
| A new correlation ID per published item | Random UUID per item | One per run; derived from tenant × source unit × range | Each chain is traced on its own. A derived ID would make a re-published range collide with the earlier chain's job execution and be rejected as a correlation ID conflict. |
| Batched sends | `publishAll`, batches of up to 10 on SQS | One send per item | Fewer calls and a shorter run, with per-item failure reporting kept. |
| Which tenants are collected | Every tenant with configured source units, read from the tenant source configuration only | Also read `tenants` and filter by `type` | Every tenant type is collected the same way, and `tenants` has no status to filter on. One read fewer, and no dependency on a second collection's shape. |
| Duplicate configured repos | De-duplicated by source unit key | Publish each entry | Two entries for one repo would publish two work items for one range, which can store items twice. |

## Open Questions & Future Decisions

### Resolved
1. ✅ Only configured source units are published. A repo removed from configuration stops being collected, and its stored data stays.
2. ✅ A source unit failing for longer than the recovery window loses its oldest days, which need a hand-published work item.
3. ✅ A permanently rejected range (for example a repo that no longer exists or has moved) has no `collectedAt`, so fan-out publishes it again daily and it's rejected again. This is accepted: the daily dead-letter message is the signal to fix the configuration, and it's bounded to one per source unit per day.
4. ✅ The schedule runs daily at 02:00 UTC, set by `opex-infra-cdk`. Fan-out takes "today" from its clock at run time, so the hour only adds margin after midnight.
5. ✅ Fan-out skips no tenant by status or type. `tenants` (owned by `opex-web-api`) has no active or suspended status, and its `type` (`DEMO`, `CUSTOMER`, `SANDBOX`) doesn't change collection, so fan-out never reads `tenants`. A tenant stops being collected only when its configured source units are removed.

## References

- `docs/high-level-design.md`: § Date ranges; § Correlation IDs; § Job executions and recovery
- `docs/intent/job-executions/job-executions-design.md`: `latestCollectedPeriodEnds` and the source unit key
- `docs/intent/persistence/persistence-design.md`: tenant source configuration
- `docs/intent/work-item-contract/work-item-contract-design.md`: the ingest work item and its period rules
- `docs/intent/inbound-dispatch/inbound-dispatch-design.md`: `scheduleTick()`
