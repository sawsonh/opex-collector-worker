# Fan-out — EARS specs

Design: `fan-out-design.md` (prefix `FAN`).

**Fan-out** is `FanOutUseCase`, run once per `scheduleTick()`. *Today* is the UTC date from its injected `Clock` at the start of the run; *yesterday* is today − 1 day; *windowStart* is today − `workItem.recoveryWindowDays`.

## Selecting ranges

- [x] **FAN-001**: When a fan-out run starts, fan-out shall read every configured `(tenant, collector, source unit, target)` through `SourceConfigRepository.configuredSourceUnits()`.
- [x] **FAN-002**: When the source configuration lists the same `(tenant, collector, source unit key)` more than once, fan-out shall keep only the first entry and its target.
- [x] **FAN-003**: Fan-out shall select tenants only from the tenant source configuration, and shall neither read `tenants` nor filter by a tenant's type.
- [x] **FAN-004**: For each tenant and collector, fan-out shall read the latest collected `periodEnd` per source unit through `JobExecutionRepository.latestCollectedPeriodEnds`, which counts only job executions that have `collectedAt`.
- [x] **FAN-005**: When a configured source unit has no collected `periodEnd`, fan-out shall choose the range windowStart to yesterday.
- [x] **FAN-006**: When a configured source unit's latest collected `periodEnd` + 1 day is before windowStart, fan-out shall choose the range windowStart to yesterday.
- [x] **FAN-007**: When a configured source unit's latest collected `periodEnd` + 1 day is on or after windowStart, fan-out shall choose the range from that day to yesterday.
- [x] **FAN-008**: When a configured source unit's chosen range would start after yesterday, fan-out shall publish nothing for it.

## Publishing

- [x] **FAN-009**: For each chosen range, fan-out shall build an `IngestWorkItem` with the tenant, collector, period and target, and a new random UUID correlation ID generated during the run.
- [x] **FAN-010**: Fan-out shall publish its work items through `WorkItemPublisher.publishAll`, in order of tenant, collector and source unit key.
- [x] **FAN-011**: Fan-out shall process one tenant at a time: read that tenant's job executions, then publish that tenant's items, before moving to the next tenant.
- [x] **FAN-012**: Fan-out shall never publish a work item a second time within one run.

## Failures

- [x] **FAN-ERR-001**: If reading the tenant source configuration fails, then fan-out shall end the run by throwing the exception.
- [x] **FAN-ERR-002**: If reading one tenant's job executions fails, then fan-out shall skip that tenant, log an `ERROR` naming it, and continue with the next tenant.
- [x] **FAN-ERR-003**: When `publishAll` reports items that failed to send, fan-out shall log an `ERROR` for each with its tenant, correlation ID, source unit and period, and continue.
- [x] **FAN-ERR-004**: If a fan-out run published no item and at least one tenant was skipped or one item failed to send, then fan-out shall end the run by throwing an exception.
- [x] **FAN-ERR-005**: When a fan-out run published at least one item, or had nothing to publish and no failure, fan-out shall return normally.

## Logging

- [x] **FAN-LOG-001**: When fan-out publishes a work item, it shall log one `INFO` line with `tenantId`, `correlationId`, `collector`, the source unit key and the period as structured fields, set in the logging context for that line and cleared after it.
- [x] **FAN-LOG-002**: When a fan-out run ends, fan-out shall log one `INFO` summary line with the counts of tenants read, source units configured, items published, items failed and tenants skipped.
