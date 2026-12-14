# Job executions — EARS specs

Design: `job-executions-design.md` (prefix `JOB`).

A **job execution** is the shared `job_executions` document for one work-item chain, keyed by its correlation ID. The **recorder** is `RecordingCollectionHandler`, which wraps each collector's collection handler.

## Document contract

- [x] **JOB-DOC-001**: The collector shall write each job execution with `_id` (the correlation ID as a lowercase canonical UUID), `tenantId` (an ObjectId), `collector`, `sourceUnit`, `periodStart` and `periodEnd` (`yyyy-MM-dd` strings), `status`, and `collectedAt` (a UTC BSON date) once collected.
- [x] **JOB-DOC-002**: The collector shall write a job execution's `tenantId`, `collector`, `sourceUnit`, `periodStart` and `periodEnd` only when creating the document, and never change them afterwards.
- [x] **JOB-DOC-003**: The collector shall never write `aggregatedAt` or an aggregation status, and never remove a job execution field it doesn't know.
- [x] **JOB-DOC-004**: The collector shall derive a GitHub job execution's `sourceUnit` as the lowercase `owner/repo` from the first two path segments of the repo URL, with any `.git` suffix or trailing slash removed.

## Status rules

- [x] **JOB-ST-001**: The collector shall never replace a job execution's `COLLECTED` status, or any aggregation status, with a collection status.
- [x] **JOB-ST-002**: The collector shall set a job execution's `collectedAt` only if it's absent, and never change or remove it.

## Recording a collection

- [x] **JOB-REC-001**: `CoreWiring` shall wrap every collector's collection handler in the recorder before placing it in the dispatcher's routing map.
- [x] **JOB-REC-002**: When the recorder receives a command, it shall first call `recordCollecting` with the chain's identity (correlation ID, tenant, collector, source unit, period) and the current time.
- [x] **JOB-REC-003**: If `recordCollecting` fails, then the recorder shall return a transient failure with `DATA_STORE_UNAVAILABLE` and do nothing else.
- [x] **JOB-REC-004**: If the job execution for the correlation ID belongs to a different tenant, collector, source unit or period, then the recorder shall return a permanent failure with `CORRELATION_ID_CONFLICT` and leave the document unchanged.
- [x] **JOB-REC-005**: When the job execution already has `collectedAt`, the recorder shall skip the handler's `collect` and go straight to the hand-over.
- [x] **JOB-REC-006**: When the handler's `collect` succeeds, the recorder shall call `recordCollected`, which sets `collectedAt` (if absent) and `COLLECTED`, before the hand-over.
- [x] **JOB-REC-007**: When the recorder hands over, it shall ask the handler for the chained aggregate work item (`aggregateWorkItem`) and publish it through `WorkItemPublisher.publish`, and then return success.
- [x] **JOB-REC-008**: If the handler's `collect` or the hand-over fails transiently, then the recorder shall call `recordCollectionFailed` and return the transient failure.
- [x] **JOB-REC-009**: If the handler's `collect` or the hand-over fails permanently, then the recorder shall call `recordCollectionRejected` and return the permanent failure.
- [x] **JOB-REC-010**: If recording a failure or rejection itself fails, then the recorder shall log it and return the original result.
- [x] **JOB-REC-011**: The recorder shall take every timestamp from its injected UTC `Clock`.
- [x] **JOB-REC-012**: If `recordCollected` fails after the handler's `collect` succeeded, then the recorder shall call `recordCollectionFailed` and return a transient failure with `DATA_STORE_UNAVAILABLE`, without handing over.
- [x] **JOB-REC-013**: If publishing the chained aggregate work item throws `WorkItemPublishException`, then the recorder shall treat it as a transient failure with `HANDOVER_FAILED`.
- [x] **JOB-REC-014**: If the handler's `collect` or the hand-over throws any other exception, then the recorder shall catch it, call `recordCollectionFailed` and return a transient failure with `UNEXPECTED`.

## Port

- [x] **JOB-PORT-001**: `JobExecutionRepository` shall offer `recordCollecting`, `recordCollected`, `recordCollectionFailed`, `recordCollectionRejected` and `latestCollectedPeriodEnds`, taking and returning domain types only.
- [x] **JOB-PORT-002**: When `latestCollectedPeriodEnds(tenant, collector, sourceUnits)` is called, `JobExecutionRepository` shall return, for each given source unit that has one, the latest `periodEnd` among its job executions with `collectedAt`.
- [x] **JOB-PORT-003**: If the store can't be reached, then `JobExecutionRepository` shall throw `DataStoreUnavailableException`, never a driver type.
