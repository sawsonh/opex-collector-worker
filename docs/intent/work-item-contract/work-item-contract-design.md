---
parent: high-level-design
prefix: MSG
---

# Work-item contract

## Context and Design Philosophy

The work-item contract is the shape of every message this worker receives or sends. Two messages share one envelope:

- the **ingest work item**, on the collector queue. This repo consumes it, so this repo owns it. Fan-out publishes it, and so can a person re-running a range by hand;
- the **aggregate work item**, on the aggregator queue. `opex-aggregator-worker` consumes and owns it. Ingest publishes it as its last step, and this repo carries a verbatim copy of its definition.

`asyncapi.yaml` at the repo root is the source of truth for both. Code matches the contract, never the other way round (the HLD's *Contract first* tenet).

Three principles guide it, the same ones the aggregator applies to its own channel:

- **Transport-neutral.** Messages are described independently of SQS. SQS appears only as the AWS binding, so another host adds a binding, not a new contract.
- **Tolerant reader, strict identity.** Unknown fields are ignored, so a producer can add a field before the consumer knows it. The fields that identify a work item (tenant, job type, collector, period, source unit) are checked strictly, because a wrong identity would store data under the wrong tenant or range.
- **Additive evolution.** New fields arrive as optional. A change that would break an existing producer or consumer becomes a new message on a new channel.

This component covers:

- `asyncapi.yaml`;
- the envelope and payload classes;
- parsing a message body into an ingest command or a categorised rejection;
- writing ingest and aggregate work items as message bodies;
- the tests that keep code and contract in sync.

What the worker does with a command or a rejection belongs to the inbound dispatch design. Correlation ID resolution is also defined there.

It lives in `core/.../infrastructure/messaging/`.

## The `asyncapi.yaml` document

- **AsyncAPI 3.0.**
- **Two channels**, neither with a fixed address. Queue names and URLs are per-environment infrastructure owned by `opex-infra-cdk`.

  | Channel | Message | Owner |
  |---|---|---|
  | `ingestWorkItems` | `IngestWorkItem` | This repo |
  | `aggregateWorkItems` | `AggregateWorkItem` | `opex-aggregator-worker`, copied here |

- **Three operations:**
  - `receiveIngestWorkItem` (`receive`, on `ingestWorkItems`): this worker's work-item trigger;
  - `sendIngestWorkItem` (`send`, on `ingestWorkItems`): fan-out;
  - `sendAggregateWorkItem` (`send`, on `aggregateWorkItems`): ingest's hand-over.
- **Payload schemas.** Each collector's payload (the JSON inside `payloadString`) is a named schema under `components.schemas`, starting with `GitHubIngestPayload`. The envelope schema links each `collector` value to its payload schema with an `x-payload-schema` extension, because a schema can't describe the structure of a string's contents.
- **SQS bindings.** Each channel has an SQS binding describing a standard (non-FIFO) queue, with a dead-letter queue and `maxReceiveCount` 4. Delivery is at least once and unordered.
- **Versioning.** `info.version` follows semantic versioning: a minor bump for each additive change, and a major bump only alongside a new channel.
- **Examples.** Each message has at least one valid GitHub example.

### The copied aggregate channel

The `aggregateWorkItems` channel, its message and its schemas are copied verbatim from `opex-aggregator-worker`'s `asyncapi.yaml`. The copy is marked with `x-copied-from`, giving the source repo and the source document's `info.version`. It's refreshed by copying again, never edited here.

## Ingest envelope

The message body is a JSON object, UTF-8.

| Field | Required | Type and format | Rule |
|---|---|---|---|
| `tenantId` | Yes | String, 24 hex characters, any case | The tenant's `ObjectId`. Parsed into `TenantId` and held in lowercase |
| `correlationId` | No | String, UUID | Resolved by the dispatcher: used when it's a UUID, otherwise derived from the message ID |
| `collector` | Yes | String enum: `github` | Matched exactly (lowercase). A new collector is a new enum value |
| `jobType` | Yes | String, const `ingest` | Matched exactly |
| `payloadString` | Yes | String holding a JSON object | Parsed by the collector's payload parser |
| `periodStart` | Yes | String, `yyyy-MM-dd` | A UTC calendar date |
| `periodEnd` | Yes | String, `yyyy-MM-dd` | A UTC calendar date. Both ends are inclusive |

General rules:

- **Unknown fields are ignored**, in the envelope and in payloads.
- **`null` is treated as absent.**
- **Strings are matched as given**, with no trimming or case folding, except `tenantId` and `correlationId`, which are held in canonical lowercase form.
- **Dates are strict ISO dates.** Exactly `yyyy-MM-dd` and a real calendar date: `2026-2-1`, `2026-02-30` and date-times are invalid.
- **Repeated keys are invalid.** With a repeated key the work item's identity would be ambiguous.
- **Size.** The contract sets no size limit. The transport's own limit (256 KB on SQS) is far above any valid message.

## Parsing an ingest message

`IngestMessageParser` has two steps, matching the dispatcher's flow:

1. **`readEnvelope(body)`** returns an `IngestEnvelope`, the envelope's fields before validation, or a rejection with `ENVELOPE_UNPARSEABLE` (check 1 below). The dispatcher reads the raw `correlationId` and `tenantId` from the envelope to set up the correlation ID and logging context before validation.
2. **`toCommand(envelope)`** returns exactly one of:
   - **`IngestCommand`**: `TenantId`, `Collector`, `Period` and the collector's target (for GitHub, a `Repo`). Domain types only, with no DTOs;
   - **`Rejection`**: a `RejectionCategory` and a short detail naming the field or rule that failed, never its value (checks 2–6).

Checks run in this order, and the first failure decides the category:

| Order | Check | Rejection category |
|---|---|---|
| 1 | The body is a JSON object with no repeated keys | `ENVELOPE_UNPARSEABLE` |
| 2 | `tenantId` is present and is 24 hex characters | `INVALID_TENANT` |
| 3 | `jobType` is present and is `ingest` | `WRONG_JOB_TYPE` |
| 4 | `collector` is present and has a registered payload parser | `UNKNOWN_COLLECTOR` |
| 5 | `periodStart` and `periodEnd` are present, valid dates, start ≤ end, `periodEnd` is before today (UTC), and the period spans at most the recovery window | `INVALID_PERIOD` |
| 6 | `payloadString` is present and is a JSON object with no repeated keys, and the collector's payload rules pass | `INVALID_PAYLOAD` |

The parser receives a `Clock` and the recovery window (7 days, a per-profile setting) through its constructor, so "today" and the maximum length are fixed in tests.

### Collector payloads

Each collector has its own payload record and parser, registered by `collector` value in one map built by `CoreWiring`. Adding a collector adds a record, a parser and an enum value. Existing parsers don't change.

#### GitHub (`GitHubIngestPayload`)

```json
{"repoUrl": "https://github.com/<owner>/<repo>"}
```

| Field | Required | Rule |
|---|---|---|
| `repoUrl` | Yes | `https://github.com/<owner>/<repo>`: scheme `https`, host `github.com` (any case), and exactly two non-empty path segments. A single trailing `/` or a `.git` suffix is accepted and dropped. No query string or fragment |

The payload maps to a `Repo` holding the owner and name as given. Its source unit key is the lowercase `owner/repo`, as the job executions design defines it.

## Writing work items

`WorkItemWriter` turns a domain work item into a message body. Use cases build domain work items, and the `WorkItemPublisher` implementation calls the writer, so no use case sees JSON.

| Domain work item | Written by | Envelope |
|---|---|---|
| `IngestWorkItem` | Fan-out | `jobType` `ingest`; `correlationId` always present (fan-out creates one per item); `repoUrl` with the owner and name in the tenant's configured casing |
| `AggregateWorkItem` | Ingest, after collection succeeds | `jobType` `aggregate`; the same tenant, collector, period and correlation ID as the ingest; `repoUrl` in the repo's canonical GitHub casing, as GitHub reports it |

Every written body:

- contains every required field, with `tenantId` and `correlationId` in lowercase and dates as `yyyy-MM-dd`;
- leaves out fields with no value, never writing `null`;
- carries `payloadString` as a string that holds the payload object.

The aggregator requires `correlationId` on every aggregate work item. Ingest always has one, because the dispatcher resolves it before the handler runs.

## Keeping code and contract in sync

- **Schema ⇄ record test.** Loads `asyncapi.yaml` and checks that the ingest envelope record and each payload record have exactly the schema's properties, with the same required flags, enum values and formats.
- **Examples test.** Every `IngestWorkItem` example in `asyncapi.yaml` parses to an `IngestCommand`.
- **Rejection table test.** Each rejection category has at least one fixture that produces it, and each check's order is confirmed by a fixture that fails two checks.
- **Written messages test.** Bodies written for `IngestWorkItem` and `AggregateWorkItem` validate against their schemas in `asyncapi.yaml`, including the payload linked by `x-payload-schema`. For the aggregate, this is the check against the aggregator's contract, through the copy.
- **Round trip.** A written `IngestWorkItem` parses back to an equal `IngestCommand`.

## Decisions & Alternatives

| Decision | Chosen | Alternatives Considered | Rationale |
|---|---|---|---|
| Contract owner | Each queue's consumer owns its channel; the producer copies it | Producer owns it; a shared contract repo | The consumer defines what it can process and guards it with sync tests. A shared repo adds a third artifact to release. |
| One `asyncapi.yaml` holding both channels | One document, with the aggregate channel copied verbatim and marked `x-copied-from` | A separate copied file; no copy, just tests | The written-message test validates against the copy, and one document describes everything this worker sends and receives. The marker makes a stale copy visible. |
| Unknown fields | Ignored (tolerant reader) | Rejected | Lets the producer add an optional field before the consumer knows it, so either side can deploy first. |
| `correlationId` on the ingest channel | Optional, resolved by the dispatcher | Required | Hand-published re-runs still process, and a derived ID keeps redeliveries on one job execution. The aggregate channel requires it, and ingest always sends one. |
| Missing fields | Rejected with the category of the check they fail | A separate `MISSING_FIELD` category | Keeps one category per check, matching the dispatcher's fixed set. The detail names the field. |
| `payloadString` as stringified JSON, with per-collector schemas | Kept, linked by `x-payload-schema` | A nested JSON object; one flat envelope with every collector's fields | The envelope is the same for every collector, each collector's payload evolves on its own, and it matches the aggregator's channel. |
| `repoUrl` casing | Ingest: as configured; aggregate: canonical GitHub casing | Lowercase everywhere | The aggregator keeps GitHub's casing for display and requires it. The tenant's configuration may use any casing, and ingest learns the canonical name from GitHub. Source unit keys are lowercase on both sides, so identity doesn't depend on casing. |
| Repeated JSON keys | Rejected | Last value wins (Jackson's default) | A repeated key makes the work item's identity ambiguous. |
| Breaking changes | A new channel and message | A `schemaVersion` field in the envelope | Nothing needs a breaking change today, and a version field adds branching to every reader. |
| Correlation ID location | The envelope body | A transport message attribute | Keeps the contract transport-neutral. |

## Open Questions & Future Decisions

### Resolved
1. ✅ The GitHub payload field is `repoUrl`, on both channels.
2. ✅ The tenant ID is the tenant's `ObjectId` as 24 hex characters, on both channels.
3. ✅ The aggregate channel requires `correlationId` and canonical `repoUrl` casing; ingest provides both.

### Deferred
1. **Keeping the copy current.** The copy is refreshed by hand when the aggregator's `info.version` changes. A CI check against the aggregator's published contract can come later.

## References

- `docs/high-level-design.md`: § Correlation IDs; § Shared shapes across repos; § Concurrency, retries and dead-lettering
- `asyncapi.yaml`: the contract this design describes
- `docs/intent/inbound-dispatch/inbound-dispatch-design.md`: correlation ID resolution, validation order, outcomes
- `docs/intent/job-executions/job-executions-design.md`: the source unit key
- `opex-aggregator-worker`: its work-item contract design and `asyncapi.yaml`, the source of the aggregate channel
- GitHub ingest design (`GHI`): where the canonical repo name comes from (to be written)
