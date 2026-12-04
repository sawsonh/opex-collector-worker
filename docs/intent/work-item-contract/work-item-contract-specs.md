# Work-item contract — EARS specs

Design: `work-item-contract-design.md` (prefix `MSG`).

The **ingest message parser** (`IngestMessageParser`) turns one raw ingest message body into an `IngestCommand` or a `Rejection` (a rejection category and a detail naming the failed field or rule). The **work-item writer** (`WorkItemWriter`) turns a domain work item into a message body.

## AsyncAPI document

- [x] **MSG-DOC-001**: The repo shall hold `asyncapi.yaml` at its root as an AsyncAPI 3.0 document describing both the ingest and the aggregate work-item contracts.
- [x] **MSG-DOC-002**: `asyncapi.yaml` shall define two channels with no fixed address: `ingestWorkItems`, carrying `IngestWorkItem`, and `aggregateWorkItems`, carrying `AggregateWorkItem`.
- [x] **MSG-DOC-003**: `asyncapi.yaml` shall define three operations: `receiveIngestWorkItem` (`receive` on `ingestWorkItems`), `sendIngestWorkItem` (`send` on `ingestWorkItems`) and `sendAggregateWorkItem` (`send` on `aggregateWorkItems`).
- [x] **MSG-DOC-004**: `asyncapi.yaml` shall describe SQS only as a channel binding on each channel: a standard (non-FIFO) queue with a dead-letter queue and `maxReceiveCount` 4.
- [x] **MSG-DOC-005**: `asyncapi.yaml` shall define each collector's ingest payload as a named schema under `components.schemas` (`GitHubIngestPayload` for `github`), linked from the ingest envelope's `collector` value by an `x-payload-schema` extension.
- [x] **MSG-DOC-006**: `asyncapi.yaml` shall include at least one valid GitHub example in the `examples` of each of `IngestWorkItem` and `AggregateWorkItem`.
- [x] **MSG-DOC-007**: `asyncapi.yaml` shall carry an `info.version` in semantic versioning, raised by a minor version for each additive change and by a major version only alongside a new channel.
- [ ] **MSG-DOC-008**: `asyncapi.yaml` shall hold the `aggregateWorkItems` channel, its message and its schemas as a verbatim copy of `opex-aggregator-worker`'s `asyncapi.yaml`, marked with an `x-copied-from` extension giving the source repo and the source document's `info.version`.

## Ingest envelope

- [x] **MSG-ENV-001**: If an ingest message body is not a JSON object (invalid JSON, an array, a scalar or empty), then the ingest message parser's `readEnvelope` shall reject it with `ENVELOPE_UNPARSEABLE`.
- [x] **MSG-ENV-002**: If an ingest message body's JSON object repeats a key, then the ingest message parser's `readEnvelope` shall reject it with `ENVELOPE_UNPARSEABLE`.
- [x] **MSG-ENV-003**: When `readEnvelope` succeeds, the ingest message parser shall return an `IngestEnvelope` from which the raw `tenantId` and `correlationId` can be read before any other check.
- [x] **MSG-ENV-004**: The ingest message parser shall ignore fields it doesn't know, in the ingest envelope and in collector payloads.
- [x] **MSG-ENV-005**: The ingest message parser shall treat an ingest envelope or payload field whose value is JSON `null` as absent.
- [x] **MSG-ENV-006**: If an ingest envelope's `tenantId` is absent or is not a string of exactly 24 hexadecimal characters (either case), then the ingest message parser's `toCommand` shall reject it with `INVALID_TENANT`.
- [x] **MSG-ENV-007**: When an ingest envelope's `tenantId` is valid, the ingest message parser shall hold it as a `TenantId` in lowercase.
- [x] **MSG-ENV-008**: If an ingest envelope's `jobType` is absent or is not exactly `ingest`, then the ingest message parser's `toCommand` shall reject it with `WRONG_JOB_TYPE`.
- [x] **MSG-ENV-009**: If an ingest envelope's `collector` is absent or has no payload parser registered for its exact value, then the ingest message parser's `toCommand` shall reject it with `UNKNOWN_COLLECTOR`.
- [x] **MSG-ENV-010**: If an ingest envelope's `periodStart` or `periodEnd` is absent or is not a strict `yyyy-MM-dd` calendar date (so `2026-2-1`, `2026-02-30` and date-times are invalid), then the ingest message parser's `toCommand` shall reject it with `INVALID_PERIOD`.
- [x] **MSG-ENV-011**: If an ingest envelope's `periodEnd` is before its `periodStart`, then the ingest message parser's `toCommand` shall reject it with `INVALID_PERIOD`.
- [x] **MSG-ENV-012**: If an ingest envelope's `periodEnd` is not before today's UTC date, taken from the parser's injected `Clock`, then the ingest message parser's `toCommand` shall reject it with `INVALID_PERIOD`.
- [x] **MSG-ENV-013**: If an ingest envelope's inclusive period covers more days than the recovery window (`workItem.recoveryWindowDays`), then the ingest message parser's `toCommand` shall reject it with `INVALID_PERIOD`.
- [x] **MSG-ENV-014**: If an ingest envelope's `payloadString` is absent, is not a string holding a JSON object, or holds an object that repeats a key, then the ingest message parser's `toCommand` shall reject it with `INVALID_PAYLOAD`.
- [x] **MSG-ENV-015**: The ingest message parser's `toCommand` shall run its checks in the order tenant, job type, collector, period, payload, and reject with the category of the first check that fails.
- [x] **MSG-ENV-016**: When the ingest message parser rejects a message, it shall give a detail naming the field or rule that failed, and never the field's value.
- [x] **MSG-ENV-017**: The ingest message parser shall not trim or change the case of envelope or payload strings, except for holding `tenantId` and `correlationId` in lowercase.
- [x] **MSG-ENV-018**: When every check passes, the ingest message parser's `toCommand` shall return an `IngestCommand` holding only domain types: `TenantId`, `Collector`, `Period` and the collector's target (for GitHub, a `Repo`).

## GitHub ingest payload

- [x] **MSG-GH-001**: If a GitHub ingest payload has no `repoUrl`, then the GitHub payload parser shall reject the message with `INVALID_PAYLOAD`.
- [x] **MSG-GH-002**: If a GitHub ingest payload's `repoUrl` does not have scheme `https`, host `github.com` (any case) and exactly two non-empty path segments, then the GitHub payload parser shall reject the message with `INVALID_PAYLOAD`.
- [x] **MSG-GH-003**: If a GitHub ingest payload's `repoUrl` has a query string or a fragment, then the GitHub payload parser shall reject the message with `INVALID_PAYLOAD`.
- [x] **MSG-GH-004**: When a GitHub ingest payload's `repoUrl` ends with a single trailing `/` or a `.git` suffix, the GitHub payload parser shall accept it and drop the suffix.
- [x] **MSG-GH-005**: When a GitHub ingest payload is valid, the GitHub payload parser shall map it to a `Repo` holding the owner and name as given, whose source unit key is the lowercase `owner/repo`.

## Writing work items

- [x] **MSG-WRT-001**: When writing an `IngestWorkItem`, the work-item writer shall set `jobType` to `ingest`, always include `correlationId`, and write `repoUrl` with the repo's owner and name in the tenant's configured casing.
- [x] **MSG-WRT-002**: When writing an `AggregateWorkItem`, the work-item writer shall set `jobType` to `aggregate`, with the tenant, collector, period and correlation ID of the ingest it follows, and `repoUrl` in the repo's canonical GitHub casing.
- [x] **MSG-WRT-003**: The work-item writer shall include every required envelope field in both ingest and aggregate bodies, with `tenantId` and `correlationId` in lowercase and dates as `yyyy-MM-dd`.
- [x] **MSG-WRT-004**: The work-item writer shall leave out fields with no value, and never write JSON `null`, in both ingest and aggregate bodies.
- [x] **MSG-WRT-005**: The work-item writer shall write `payloadString` as a string holding the collector's payload JSON object, in both ingest and aggregate bodies.

## Contract sync tests

- [x] **MSG-SYNC-001**: The test suite shall check that the ingest envelope record and each ingest payload record have exactly the properties of their schemas in `asyncapi.yaml`, with the same required flags, enum values and formats.
- [x] **MSG-SYNC-002**: The test suite shall check that every `IngestWorkItem` example in `asyncapi.yaml` parses to an `IngestCommand`.
- [x] **MSG-SYNC-003**: The test suite shall hold, for each ingest rejection category, at least one fixture that produces it, and for each pair of adjacent checks, a fixture failing both that confirms the order.
- [x] **MSG-SYNC-004**: The test suite shall check that bodies written for `IngestWorkItem` and `AggregateWorkItem` validate against their schemas in `asyncapi.yaml`, including the payload schema linked by `x-payload-schema`.
- [x] **MSG-SYNC-005**: The test suite shall check that a written `IngestWorkItem` parses back to an equal `IngestCommand`.
