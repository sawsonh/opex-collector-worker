# Inbound dispatch — EARS specs

Design: `inbound-dispatch-design.md` (prefix `INB`).

The **dispatcher** is the host-neutral front door in `core/.../infrastructure/inbound/`, with three operations: `scheduleTick()`, `workItem(delivery)` and `healthCheck()`. A `WorkItemDelivery` holds the raw envelope string, the message ID, the delivery attempt number (1 for the first delivery) and a `WorkItemLease`.

## Operations

- [ ] **INB-OP-001**: When `scheduleTick()` is called, the dispatcher shall run `FanOutUseCase` and let any exception it throws propagate to the host.
- [ ] **INB-OP-002**: When `workItem(delivery)` is called, the dispatcher shall return exactly one `WorkItemOutcome` (`Succeeded`, `Failed` or `Rejected`) and never throw.
- [ ] **INB-OP-003**: When `healthCheck()` is called, the dispatcher shall confirm wiring completed, then resolve the GitHub token and the four MongoDB secret keys (`mongodb-uri`, `mongodb-user`, `mongodb-pass`, `mongodb-database`) through their lazily resolved suppliers, then call `DataStoreHealth.checkHealth()`.
- [ ] **INB-OP-004**: When every health check step succeeds, the dispatcher shall return the report `{"status": "UP", "checks": {"config": "UP", "secrets": "UP", "dataStore": "UP"}}`.
- [ ] **INB-OP-005**: If a health check step fails, then the dispatcher shall let the exception propagate, with a message that names the failed check and holds no secret value.
- [ ] **INB-OP-006**: The dispatcher's health check shall read and write no stored data and call no external source, including GitHub.

## Work-item flow

- [ ] **INB-WI-001**: When `workItem(delivery)` starts, the dispatcher shall put the delivery's message ID in the MDC as `messageId` before any other step.
- [ ] **INB-WI-002**: If the ingest message parser's `readEnvelope` rejects the envelope string, then the dispatcher shall return `Rejected` with `ENVELOPE_UNPARSEABLE` and no correlation ID, logged with the message ID only.
- [ ] **INB-WI-003**: When `readEnvelope` succeeds, the dispatcher shall resolve the work item's correlation ID before mapping the envelope to a command.
- [ ] **INB-WI-004**: When the correlation ID is resolved, the dispatcher shall put it in the MDC as `correlationId`, and put the envelope's `tenantId` in lowercase as `tenantId` only if it is 24 hexadecimal characters.
- [ ] **INB-WI-005**: If the ingest message parser's `toCommand` rejects the envelope, then the dispatcher shall return `Rejected` with the parser's category and detail and the resolved correlation ID, without calling any collection handler.
- [ ] **INB-WI-006**: When `toCommand` returns an `IngestCommand`, the dispatcher shall look up the collection handler for its collector in the routing map built by `CoreWiring` and call it with the command and the resolved correlation ID.
- [ ] **INB-WI-007**: When a collection handler returns success, the dispatcher shall return `Succeeded`.
- [ ] **INB-WI-008**: When a collection handler returns a transient failure, the dispatcher shall return `Failed` with the handler's failure category.
- [ ] **INB-WI-009**: When a collection handler returns a permanent failure, the dispatcher shall return `Rejected` with the handler's rejection category, its detail if any, and the resolved correlation ID.
- [ ] **INB-WI-010**: If any step of `workItem` throws an exception, then the dispatcher shall return `Failed` with `UNEXPECTED`.
- [ ] **INB-WI-011**: When `workItem` ends, whatever the outcome, the dispatcher shall remove every MDC key it set.
- [ ] **INB-WI-012**: The dispatcher shall not record job executions itself, so a message rejected by `readEnvelope` or `toCommand` leaves no job execution.

## Correlation ID resolution

- [ ] **INB-CID-001**: When an ingest envelope's `correlationId` is a UUID, the dispatcher shall use it as the work item's correlation ID, in canonical lowercase form.
- [ ] **INB-CID-002**: When an ingest envelope's `correlationId` is absent or empty, the dispatcher shall derive the work item's correlation ID as `UUID.nameUUIDFromBytes` of `opex-correlation:` followed by the message ID.
- [ ] **INB-CID-003**: When an ingest envelope's `correlationId` is present but not a UUID, the dispatcher shall derive the correlation ID from the message ID as in INB-CID-002 and log one `WARN` line that doesn't contain the original value.
- [ ] **INB-CID-004**: The dispatcher shall resolve correlation IDs only inside `workItem`, never during initialisation.

## Retry delay

- [ ] **INB-RTY-001**: When `workItem` returns `Failed` for a delivery attempt below `retry.maxAttempts`, the dispatcher shall first set the lease's retry delay to `retry.baseDelay × 2^(attempt − 1)`, capped at `retry.maxDelay`.
- [ ] **INB-RTY-002**: When `workItem` returns `Failed` for a delivery attempt at or above `retry.maxAttempts`, the dispatcher shall first set the lease's retry delay to zero.
- [ ] **INB-RTY-003**: If setting the retry delay fails, then the dispatcher shall log a `WARN` and still return `Failed`.

## Outcomes

- [ ] **INB-OUT-001**: The dispatcher shall express failure and rejection categories as fixed enum values, never free text.
- [ ] **INB-OUT-003**: `FailureCategory` shall hold exactly `UNEXPECTED`, `DATA_STORE_UNAVAILABLE`, `HANDOVER_FAILED`, `SOURCE_RATE_LIMITED`, `SOURCE_UNAVAILABLE` and `SOURCE_AUTH_FAILED`, and `RejectionCategory` exactly `ENVELOPE_UNPARSEABLE`, `INVALID_TENANT`, `WRONG_JOB_TYPE`, `UNKNOWN_COLLECTOR`, `INVALID_PERIOD`, `INVALID_PAYLOAD`, `CORRELATION_ID_CONFLICT`, `SOURCE_UNIT_NOT_FOUND`, `SOURCE_UNIT_MOVED` and `SEARCH_LIMIT_EXCEEDED`.
- [ ] **INB-OUT-002**: The dispatcher's `Rejected` outcome shall carry its rejection category, its detail when one exists (a field or rule name, never a value), and the resolved correlation ID whenever one was resolved.
