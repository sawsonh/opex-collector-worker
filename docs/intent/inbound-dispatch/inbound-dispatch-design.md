---
parent: high-level-design
prefix: INB
---

# Inbound Dispatch

## Context and Design Philosophy

The inbound dispatcher is the host-neutral front door of `core`. A host entry point (on AWS, `LambdaEntryPoint`) recognises what invoked it and calls exactly one dispatcher operation. The dispatcher turns that call into a use-case call and turns the result into an outcome the host can act on.

It holds no business rules. Its jobs are:

- to give every work item an identity for tracing (its correlation ID and logging context) before anything else happens;
- to keep invalid or misrouted messages away from the use cases;
- to convert every result, including unexpected exceptions, into exactly one of three outcomes, so the host never has to interpret an exception.

It lives in `core/.../infrastructure/inbound/`.

## Operations

| Operation | Input | Calls | Returns |
|---|---|---|---|
| `scheduleTick()` | none | `FanOutUseCase` | Nothing. Any exception propagates, so the host reports the invocation as failed and the scheduler retries it |
| `workItem(delivery)` | `WorkItemDelivery` (below) | The ingest use case for the message's `collector` | `WorkItemOutcome`: *succeeded*, *failed* or *rejected* |
| `healthCheck()` | none | Secret resolution, then `DataStoreHealth.checkHealth()` | A health report. Any exception propagates, so the smoke test fails |

A `WorkItemDelivery` carries:

- the raw envelope string;
- the message ID;
- the delivery attempt number (1 for the first delivery);
- a `WorkItemLease` for that message.

It is host-neutral. The AWS host builds it from an SQS record: the body, `messageId`, `ApproximateReceiveCount`, and an `SqsWorkItemLease` for the record's receipt handle.

## Work-item flow

The dispatcher handles one work item per call, in this order:

1. **Logging context.** Put `messageId` in the MDC.
2. **Envelope.** Read the envelope string with the work-item contract's parser (`readEnvelope`).
   - If it can't be parsed as an envelope, the outcome is *rejected* with `ENVELOPE_UNPARSEABLE`, logged with the message ID only.
3. **Correlation ID.** Resolve the correlation ID (see **Correlation ID resolution**), then put `tenantId` (when readable) and `correlationId` in the MDC.
4. **Command.** Map the envelope to an ingest command (`toCommand`). Mapping validates the following, in this order; the first failure rejects the message with that category, and no job execution is recorded:

   | Check | Rejection category |
   |---|---|
   | `tenantId` is 24 hexadecimal characters (any case; held in lowercase) | `INVALID_TENANT` |
   | `jobType` is `ingest` | `WRONG_JOB_TYPE` |
   | `collector` has a registered ingest handler | `UNKNOWN_COLLECTOR` |
   | `periodStart` and `periodEnd` are ISO dates; start ≤ end; `periodEnd` is before today (UTC), so no day still in progress is collected; and the range spans at most the recovery window (7 days) | `INVALID_PERIOD` |
   | The collector's payload parses and is valid | `INVALID_PAYLOAD` |

5. **Route.** Look up the ingest handler for `collector` in a single routing map built by `CoreWiring`. Call it with the command and the correlation ID.
6. **Outcome.** Map the handler's result:
   - success → *succeeded*;
   - a transient failure, or any exception the handler throws → *failed*, with a failure category;
   - a permanent failure → *rejected*, with a rejection category.
7. **Retry delay.** On *failed*, set the retry delay through the lease (see **Retry delay**) before returning.
8. **Clean up.** Remove every MDC key the dispatcher set, in a `finally` block, whatever the outcome.

Every step catches its own failures. The dispatcher never lets an exception escape `workItem`. A failure in a step that has no category of its own becomes *failed* with `UNEXPECTED`, so a bug is retried and then dead-lettered by the queue's redrive policy, never lost.

Job executions are recorded inside the handler (see the job executions design), not by the dispatcher. So a message rejected at steps 2–4 leaves no job execution, and a message whose handler ran always does.

## Correlation ID resolution

| Envelope `correlationId` | Result |
|---|---|
| A UUID | Used as-is, in canonical lowercase form |
| Absent or empty | Derived from the message ID |
| Present but not a UUID | Derived from the message ID, and one `WARN` line records that it was replaced. The original value isn't logged |

A derived correlation ID is the name-based UUID (`UUID.nameUUIDFromBytes`) of `opex-correlation:` plus the message ID. Every redelivery of the same message therefore gets the same correlation ID and lands on the same job execution.

The resolved ID is the work item's correlation ID for everything that follows:

- the MDC;
- the job execution, whose key it is;
- the chained aggregate work item.

It's resolved inside `workItem`, so it's never created during SnapStart initialisation.

## Logging context

| MDC key | Set at | Value |
|---|---|---|
| `messageId` | Step 1 | The delivery's message ID |
| `tenantId` | Step 3, if the envelope's `tenantId` is present | The tenant ID in lowercase, after the 24-hex-character format check. A value in any other form isn't logged |
| `correlationId` | Step 3 | The resolved correlation ID |

The host's JSON log encoder writes MDC keys as top-level fields. Use cases and adapters log normally and never pass these values around for logging.

`scheduleTick` and `healthCheck` set no MDC keys of their own. Fan-out logs each work item it publishes with that item's tenant and correlation ID (see the fan-out design).

## Retry delay

On *failed*, the dispatcher sets the message's remaining lease through `WorkItemLease.setRetryDelay(Duration)`:

| Attempt number | Delay |
|---|---|
| 1 | 1 minute |
| 2 | 2 minutes |
| 3 | 4 minutes |
| 4 or more | 0 (the message becomes visible at once, and the queue's redrive policy moves it to the dead-letter queue on its next receive) |

The formula is `base × 2^(attempt − 1)`, capped at `maxDelay`, with `base` = 1 minute and `maxDelay` = 15 minutes. Both are per-profile settings in `AppConfig`, and the final-attempt threshold is the configured `maxAttempts` (4).

If setting the delay fails, the dispatcher logs it at `WARN` and still returns *failed*. The message then comes back after the full visibility timeout.

## Outcomes

`WorkItemOutcome` is a sealed type:

- `Succeeded`
- `Failed(FailureCategory)`
- `Rejected(RejectionCategory, detail, correlationId)`

A rejection carries:

- its **detail**: the short text naming the field or rule that failed, never its value (from the work-item contract's `Rejection`, or from the handler). It may be absent for a handler's rejection;
- the work item's **resolved correlation ID**. It's absent only for `ENVELOPE_UNPARSEABLE`, which is decided before the correlation ID is resolved.

The host needs both to label the dead-lettered message, because a rejected message is no longer processed by `core`.

The categories are fixed enums, never free text, so they can't carry tokens or personal data. Every category any component produces is a value of one of the two enums, and a new collector adds its values there:

| Enum | Values | From |
|---|---|---|
| `FailureCategory` | `UNEXPECTED` | Any unexpected exception |
| | `DATA_STORE_UNAVAILABLE`, `HANDOVER_FAILED` | Job executions (`JOB`) and storing curated data |
| | `SOURCE_RATE_LIMITED`, `SOURCE_UNAVAILABLE`, `SOURCE_AUTH_FAILED` | GitHub ingest (`GHI`) |
| `RejectionCategory` | `ENVELOPE_UNPARSEABLE`, `INVALID_TENANT`, `WRONG_JOB_TYPE`, `UNKNOWN_COLLECTOR`, `INVALID_PERIOD`, `INVALID_PAYLOAD` | Mapping (`MSG`) |
| | `CORRELATION_ID_CONFLICT` | Job executions (`JOB`) |
| | `SOURCE_UNIT_NOT_FOUND`, `SOURCE_UNIT_MOVED`, `SEARCH_LIMIT_EXCEEDED` | GitHub ingest (`GHI`) |

The host turns outcomes into actions, as the HLD describes. For *rejected*, the AWS host attaches the category, the detail and the correlation ID to the dead-letter message as message attributes (`AWS`).

## Health check

- **`healthCheck()`** does three things, in order:
  1. Confirms the configuration resolved (wiring completed).
  2. Resolves the GitHub token secret and the four keys of the MongoDB secret (`mongodb-uri`, `mongodb-user`, `mongodb-pass`, `mongodb-database`) through the lazily resolved secret holders. This proves the secrets are readable, without logging them.
  3. Calls `DataStoreHealth.checkHealth()`.

  It returns a report of `{"status": "UP", "checks": {"config": "UP", "secrets": "UP", "dataStore": "UP"}}`. It reads no stored data and calls no external source. GitHub reachability isn't checked, because that would spend the shared rate limit on every deploy.

## Decisions & Alternatives

| Decision | Chosen | Alternatives Considered | Rationale |
|---|---|---|---|
| Rejected messages that fail mapping (steps 2–4) aren't recorded in job executions | Record only once a valid ingest command exists | Record every rejection with whatever identity can be read | A misrouted `aggregate` message would otherwise make the collector write an `aggregate` record, breaking "each worker writes only its own job type". Partial identities (no source unit, no period) would also pollute fan-out's reads. The dead-letter queue and the log line hold the evidence. |
| A period ending today or later, or longer than the recovery window, is rejected | Reject | Accept any valid range | A range that includes a day still in progress would record that day as done, and merges later that day would never be collected. A range longer than the window could run past the function timeout; older days are recovered one window at a time. |
| Validation order: tenant, job type, collector, period, payload | Any order | Cheapest and most fundamental checks first. The tenant goes first so that any later rejection is logged against a known tenant. |
| A missing or malformed `correlationId` is derived from the message ID | Reject the message; keep the malformed value; a random UUID | The correlation ID must never block work, and it keys the job execution, so redeliveries of one message must land on one document; a random UUID would create a new document per delivery. Must match `opex-aggregator-worker`. |
| The dispatcher catches every exception from the handler and returns *failed* `UNEXPECTED` | Let exceptions reach the host | The host gets exactly three outcomes to handle. A bug still reaches the dead-letter queue through the redrive policy after 4 attempts. |
| Exponential retry delay of 1, 2, then 4 minutes, and 0 on the last attempt | A fixed delay; leave the visibility timeout | Transient GitHub and Atlas problems usually clear within minutes. A zero delay on the last attempt sends the message to the dead-letter queue promptly, instead of holding it for minutes for no benefit. |
| A rejection carries its detail and the resolved correlation ID | The category only | The dead-lettered message is what an operator sees first; with the detail and correlation ID on it, they can find the cause and the job execution without searching the logs. Matches `opex-aggregator-worker`'s dead-letter attributes. |
| One routing map from `collector` to an ingest handler, built in `CoreWiring` | A `switch` in the dispatcher; a handler per message class | A new collector is a new map entry, with no change to the dispatcher. |
| Health check resolves secrets and pings the data store, but doesn't call GitHub | Also call GitHub `/rate_limit` | It costs no rate limit and has no external dependency on every deploy. A bad GitHub token shows up on the first work item instead, which is accepted. |

## Open Questions & Future Decisions

### Resolved
1. ✅ Rejected messages that fail mapping are not recorded. See Decisions.
2. ✅ A missing or malformed correlation ID is derived from the message ID. This needs the same rule in `opex-aggregator-worker`.

### Deferred

## References

- `docs/high-level-design.md`: § One function, three triggers; § Correlation IDs; § Concurrency, retries and dead-lettering; § Logging
- `docs/intent/job-executions/job-executions-design.md`: recording inside the handler
- `docs/intent/persistence/persistence-design.md`: `DataStoreHealth`
- `docs/intent/work-item-contract/work-item-contract-design.md`: envelope parsing, mapping and payload validation
