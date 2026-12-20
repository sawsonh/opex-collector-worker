---
parent: high-level-design
prefix: AWS
---

# AWS host

## Context and Design Philosophy

The AWS host runs the host-neutral `core` on AWS Lambda. It lives in the `aws` module and owns:

- `LambdaEntryPoint`: recognising the event, calling the inbound dispatcher (`INB`), and turning its results into Lambda responses;
- the SQS batch response and the dead-letter send for *rejected* work items;
- the cloud adapters that implement `core` interfaces: `SqsWorkItemPublisher`, `SqsWorkItemLease` and `AwsSecretsManagerSecretProvider`;
- `AwsWiring`, the host composition root, and the host config files;
- behaviour under SnapStart;
- the Logback JSON logging setup;
- `LocalPoller`, the local poller that drives `LambdaEntryPoint` from MiniStack's SQS on a developer's machine.

The function, its alias, the queues, the event source mapping, the schedule, the role and the environment variables are provisioned by `opex-infra-cdk`. This design states what the code expects of them.

Three principles guide it:

- **Translate, don't decide.** The host turns AWS events into dispatcher calls and dispatcher results into AWS actions. Every decision about a message (valid or not, retry or reject) and about a fan-out run is made in `core`.
- **Never lose a message.** Whatever goes wrong in the host, a message is either deleted after it succeeded or was safely dead-lettered, or left on the queue to come back. A host failure always errs towards leaving it.
- **Nothing in the snapshot that can go stale.** Building the object graph at initialisation creates SDK clients but makes no calls, reads no secret, opens no connection and generates no random value.

## Entry point

`LambdaEntryPoint` implements `RequestStreamHandler`. The function's handler is `com.sawsonh.opex.collector.aws.LambdaEntryPoint::handleRequest`. It reads the input as JSON with Jackson and recognises:

| Input | Recognised as | Dispatcher call |
|---|---|---|
| An object with a `Records` array whose every element has `eventSource` `aws:sqs` | SQS event | `workItem(delivery)` |
| Exactly `{"mode": "fan-out"}` | Fan-out (the schedule's input) | `scheduleTick()` |
| Exactly `{"mode": "health-check"}` | Health check | `healthCheck()` |
| Anything else | Unrecognised: logged (without the input) and the invocation fails with an error | None |

The schedule's input is set by `opex-infra-cdk`. Recognising an explicit mode, rather than the shape of a scheduler event, means a test or a person can start a fan-out run with the same payload, and no scheduler-specific DTO is needed.

The SQS records are read into the host's own DTO, which keeps only `messageId`, `receiptHandle`, `body` and `attributes.ApproximateReceiveCount`.

## Fan-out

`scheduleTick()` runs the fan-out and returns nothing. The entry point returns `{"status": "done"}`. If it throws, the invocation fails with a function error, so the scheduler's invocation is retried. A retry is safe, because fan-out throws only when it published nothing (`FAN`).

## Work items

The event source mapping uses batch size 1, so an SQS event holds one record. For each event:

1. Take the first record. If there are more (a misconfigured mapping), log a `WARN` with the count and report every other record as a batch item failure, untouched, so it comes back later. Only one work item runs per invocation.
2. Build a `WorkItemDelivery`: the body, `messageId`, the attempt (`ApproximateReceiveCount`, or 1 if it's missing or not a positive integer), and an `SqsWorkItemLease` for the record's receipt handle.
3. Call `workItem(delivery)`.
4. Act on the outcome:

| Outcome | Host action | Batch response |
|---|---|---|
| *succeeded* | None | No failure for the record, so the mapping deletes it |
| *failed* | None (the dispatcher has set the retry delay) | Batch item failure for the record |
| *rejected* | Dead-letter send (below) | No failure if the send succeeded; batch item failure if it failed |
| The dispatcher throws (a bug) | Log the exception | Batch item failure |

The response is the SQS batch response JSON, `{"batchItemFailures": [{"itemIdentifier": "<messageId>"}]}`, which the mapping acts on because it's configured with `ReportBatchItemFailures`.

### Dead-letter send

For *rejected*, the host sends the record's body, unchanged, to the queue at `OPEX_COLLECTOR_DLQ_URL`, with these string message attributes:

| Attribute | Value |
|---|---|
| `opex-rejection-reason` | The rejection category |
| `opex-rejection-detail` | The detail (a field name or rule, never a value), when the outcome has one |
| `opex-correlation-id` | The resolved correlation ID, when the outcome has one |
| `opex-source-message-id` | The original `messageId` |

The attribute names match `opex-aggregator-worker`'s, so one runbook reads both dead-letter queues.

If the send fails, the record is reported as a batch item failure, so the message stays on the collector queue. It comes back after the visibility timeout, is rejected again, and the send is retried. If the send keeps failing, the queue's redrive policy moves it to the dead-letter queue after its fourth receive, without the attributes. Either way it isn't lost.

A message sent to the dead-letter queue this way has no source queue recorded by SQS, so a redrive must name the collector queue as its destination.

### Retry delay

`SqsWorkItemLease.setRetryDelay(delay)` calls `ChangeMessageVisibility` on the collector queue (`OPEX_COLLECTOR_QUEUE_URL`) with the record's receipt handle, rounding the delay up to whole seconds and limiting it to SQS's range of 0 to 43,200 seconds. An SDK error is thrown to the dispatcher, which logs it and still returns *failed* (`INB`).

## Publishing work items

`SqsWorkItemPublisher` implements `WorkItemPublisher`. It turns each domain work item into a body with `WorkItemWriter` (`MSG`) and picks the queue by job type:

| Work item | Queue |
|---|---|
| `IngestWorkItem` | `OPEX_COLLECTOR_QUEUE_URL` |
| `AggregateWorkItem` | `OPEX_AGGREGATOR_QUEUE_URL` |

Messages carry no message attributes and no delay: the envelope is the whole contract.

- **`publish(item)`** (ingest's hand-over) calls `SendMessage`. Any SDK error is thrown as the neutral `WorkItemPublishException`, and ingest returns *failed* with `HANDOVER_FAILED` (`JOB`).
- **`publishAll(items)`** (fan-out) groups the items by queue, keeping their order, and calls `SendMessageBatch` with up to 10 entries per call. Each entry's ID is its position in the batch. It returns the items that failed to send: the entries listed in a batch's `Failed` list, and every entry of a batch whose call threw. It never throws for a send failure, so one bad batch doesn't stop the rest.

## Health check

`healthCheck()` is called and its report (`INB`) returned as JSON. If it throws, the invocation fails with a function error, which the pipeline's smoke test treats as a failure. The exception's message is a reason code, never a secret or connection detail.

## Secrets

`AwsSecretsManagerSecretProvider` calls `GetSecretValue` and reads `SecretString`:

- **`plaintext(secretName)`** returns the whole string (the GitHub token);
- **`keyValues(secretName)`** parses it as a JSON object whose values are all strings (the MongoDB secret).

A secret that is missing, binary-only, empty, not a JSON object where one is needed, or has a non-string value, and any SDK error, becomes `SecretUnavailableException` naming the secret. The secret's content never appears in an exception or log line. `AwsWiring` wraps the provider in `CachingSecretProvider` (`CFG`).

## Wiring

`AwsWiring` builds the whole graph once per execution environment, from a static initialiser that `LambdaEntryPoint`'s constructor triggers during Lambda initialisation, so SnapStart captures it:

1. `AppConfig.load(System.getenv())` (`CFG`).
2. Read `OPEX_COLLECTOR_QUEUE_URL`, `OPEX_COLLECTOR_DLQ_URL`, `OPEX_AGGREGATOR_QUEUE_URL`, `OPEX_MONGODB_SECRET_NAME` and `OPEX_GITHUB_TOKEN_SECRET_NAME`. Missing or blank stops start-up with an error naming the variable.
3. Load the host config, `config/aws-<profile>.yaml` (lowercase profile):

   | Key | Required | Meaning |
   |---|---|---|
   | `endpointOverride` | No | Base URL for every AWS SDK client. Set only in `aws-local.yaml`, to MiniStack |
   | `region` | No | Region for every AWS SDK client. Set in no file: every profile takes the SDK's default (`AWS_REGION`, which Lambda sets and the local launcher passes) |

   Each file is complete and validated like the core files: unknown keys, malformed URLs and unknown regions stop start-up. `aws-local.yaml` sets only `endpointOverride`, to MiniStack. Leaving the region to `AWS_REGION` means the worker looks for its queues and secrets in the region `opex-infra-cdk` provisioned them in, whichever region the developer uses. `aws-qa.yaml` and `aws-prod.yaml` are present and empty of overrides.
4. Build `SqsClient` and `SecretsManagerClient` with the URL-connection HTTP client, the default credentials provider, and the endpoint override and region when set.
5. Build `AwsSecretsManagerSecretProvider` and wrap it in `CachingSecretProvider`.
6. Build `SqsWorkItemPublisher` with the SQS client, a `WorkItemWriter` and the collector and aggregator queue URLs.
7. Call `CoreWiring` with the secret provider, the two secret names, the publisher and `Clock.systemUTC()`. It returns the dispatcher.
8. Build the dead-letter sender and the lease factory with the SQS client and the collector queue and dead-letter queue URLs.

A start-up error fails initialisation. Under SnapStart that happens when the version is published, so the deploy fails before the smoke test.

## SnapStart

- Initialisation builds clients and the object graph only. SDK clients make no calls until used, and credentials are resolved by the default provider on each request, so none are frozen into the snapshot.
- The MongoDB client and both secrets are created on first use after restore (`PER`, `CFG`).
- Correlation IDs are random UUIDs (`UUID.randomUUID`, backed by `SecureRandom`), generated only while a fan-out run is in progress, never during initialisation. Lambda's Java runtime keeps `SecureRandom` unique across environments restored from one snapshot.
- No CRaC hooks or priming. Cold starts are already well under a second, and priming would need code that exercises the graph without I/O.

## Logging

Logback writes one JSON object per line to stdout, which Lambda sends to CloudWatch Logs. Each line has the timestamp (UTC), level, logger, message, exception (if any) and every MDC key (`messageId`, `correlationId`, `tenantId`). The root level is `INFO`; the AWS SDK and MongoDB driver loggers are set to `WARN`. The configuration is `aws/src/main/resources/logback.xml`.

The entry point logs one line per invocation with the Lambda request ID and the event kind (`sqs`, `fan-out` or `health-check`), before calling the dispatcher, so a request ID can be found from a message ID and back.

## Local poller

`LocalPoller` is a `main` class in the `aws` module, in the shaded JAR beside `LambdaEntryPoint`. It stands in for Lambda's event source mapping and scheduler on a developer's machine, and contains no decision of its own: everything about a message is still decided by the entry point and the dispatcher behind it.

```
java -cp aws/build/libs/aws-all.jar com.sawsonh.opex.collector.aws.LocalPoller poll|fan-out
```

**Guard.** It refuses to run unless `OPEX_PROFILE` is `LOCAL`, before building anything, so it can never consume a QA or PROD queue from a laptop. `aws-local.yaml` points every client at MiniStack.

**Start-up.** It builds the entry point exactly as Lambda does (`new LambdaEntryPoint()`, so `AwsWiring.fromEnvironment()` with the same variables) and an `SqsClient` with the same host config. A start-up error is logged and the poller exits with status 2.

**`fan-out`.** Passes `{"mode": "fan-out"}` to the entry point once, then exits 0 when it returns and 1 when it throws.

**`poll`.** Until stopped:

1. Receive from `OPEX_COLLECTOR_QUEUE_URL`: at most one message, a 20-second long poll, with `ApproximateReceiveCount`.
2. Pass the entry point an SQS event of one record: `eventSource` `aws:sqs`, `messageId`, `receiptHandle`, `body` and `attributes.ApproximateReceiveCount`.
3. Read the batch response. No batch item failure: delete the message. A failure listed, or the entry point throwing: leave the message, which comes back after the retry delay the dispatcher set or, failing that, the visibility timeout.

Each invocation gets a `Context` whose request ID is `local-` followed by a new UUID, so the entry point's per-invocation log line reads as it does in Lambda.

A receive failure (MiniStack restarting, for example) is logged as a `WARN` with the error's type and retried after 5 seconds; a delete failure is logged the same way and the message comes back to be processed again, which is safe because processing is idempotent. Neither log line carries the message body.

**Stopping.** SIGTERM or SIGINT stops the receiving, lets the work item in progress finish, and exits 0. The local launcher waits 10 seconds before killing a process, and a work item killed part-way stays on the queue.

One work item runs at a time, where Lambda runs up to five: a developer's machine shares one GitHub token budget with nothing, and one at a time keeps the output readable.

## Testing

- **Entry point** (with a fake dispatcher and fake senders): recognition of each input kind, including near misses (`{"mode": "fan-out", "x": 1}`, an empty `Records` array, a non-SQS record); each outcome's batch response; a failed dead-letter send becomes a batch item failure; a dispatcher exception becomes a batch item failure; extra records are reported as failures without being dispatched; a missing or malformed `ApproximateReceiveCount` becomes attempt 1; a fan-out that throws fails the invocation; healthy and failing health checks.
- **Against MiniStack** (Testcontainers):
  - `SqsWorkItemPublisher` sends ingest items to the collector queue and aggregate items to the aggregator queue, with the written body unchanged; `publishAll` splits 23 items into batches of 10, 10 and 3, and reports the failed entries when one queue doesn't exist;
  - `SqsWorkItemLease` changes the visibility of a received message;
  - the dead-letter send delivers the body unchanged with its attributes;
  - `AwsSecretsManagerSecretProvider` reads plaintext and key-value secrets, and fails cleanly on missing, binary and malformed secrets.
- **Wiring:** each missing environment variable stops start-up naming it; host config validation; building the graph makes no AWS call and generates no UUID; `aws-local.yaml` sets only `endpointOverride`.
- **Local poller** (with a fake entry point and a fake queue): the profile guard and argument handling; fan-out's exit codes; the SQS event built from a received message; delete on no failure, leave on a listed failure or a throw; receive and delete failures logged and retried; stopping between work items and after the one in progress.

## Decisions & Alternatives

| Decision | Chosen | Alternatives Considered | Rationale |
|---|---|---|---|
| Handler type | `RequestStreamHandler` with Jackson | `RequestHandler<SQSEvent, …>` from `aws-lambda-java-events` | One handler receives three input shapes. Reading raw JSON lets the host recognise all of them, and keeps the event DTO to the four fields it uses. |
| Fan-out trigger | The schedule sends `{"mode": "fan-out"}` | Recognise the scheduler's event shape | EventBridge Scheduler sends whatever input it's configured with, so there's no reliable scheduler shape to recognise. An explicit mode is unambiguous and can be invoked by hand in LOCAL. |
| More than one record in an event | Process the first; report the rest as failures | Process all in turn; fail the whole invocation | Keeps one work item per invocation, which the concurrency cap depends on, while leaving the other messages to come back. A misconfiguration is visible in the logs. |
| Dead-letter send fails | Batch item failure | Report success anyway | Reporting success would delete a message that reached no dead-letter queue. A retry repeats only a cheap rejection. |
| Rejection reason as message attributes | Attributes on an unchanged body, named as in the aggregator | Wrap the body in a rejection envelope | A redrive sends the body back as it was, so the redriven message is identical to the original. |
| Queue chosen by job type inside the publisher | `SqsWorkItemPublisher` maps the work item's type to a queue URL | A publisher per queue | Use cases publish without knowing where each job type is consumed (HLD). |
| Fan-out sends | `SendMessageBatch`, failures returned per item | `SendMessage` per item; throw on the first failure | Fewer calls, and fan-out can log exactly which items were missed without re-publishing any (`FAN`). |
| Failing health check | Function error | A JSON payload with a status the pipeline inspects | `aws lambda invoke` reports function errors directly, so the smoke test needs no payload parsing. |
| HTTP client for the AWS SDK | URL-connection client | Apache HTTP client; Netty | Smallest dependency and fastest start, and two clients making a handful of calls per invocation need nothing more. |
| How the worker runs locally | `LocalPoller` in the `aws` module drives `LambdaEntryPoint` from MiniStack's queue | Deploying the Lambda zip to MiniStack's Lambda emulation with an event source mapping; a shared poller in `opex-infra-cdk` starting a JVM per message | The real entry point and wiring run, so retries, delays and dead-letter sends behave as in Lambda, without relying on undocumented Java, SnapStart and event-source support in the emulator, and without a JVM start per message. Each worker owns how its host is driven. |
| Where the local poller lives | The `aws` module and its shaded JAR | A separate `local` module with its own JAR | It talks to SQS and drives the AWS entry point, so it is part of the AWS host; one class adds nothing measurable to the Lambda zip, and one JAR serves both. |
| Local concurrency | One work item at a time | Up to 5, as the event source mapping allows | Concurrency is a Lambda scaling setting, not behaviour under test; one at a time keeps the shared GitHub budget and the terminal output easy to follow. |
| Region in `LOCAL` | `AWS_REGION`, as in QA and PROD | A fixed region in `aws-local.yaml` | Provisioning creates the queues and secrets in the developer's `AWS_REGION`; a fixed region would miss them whenever the two differ. |
| SnapStart priming | None | Prime Jackson and the GraphQL mappers in a `beforeCheckpoint` hook | Adds a CRaC dependency and code that must avoid I/O, for little gain on an asynchronous worker. |

## Open Questions & Future Decisions

### Resolved
1. ✅ A dead-lettered message keeps its body unchanged; the rejection travels in message attributes.

### Deferred
1. **Remaining time.** Passing the Lambda context's remaining time to the dispatcher, so a long ingest can fail cleanly before the function timeout rather than being cut off (`GHI` deferred: busy repos over 7 days).
2. **Lambda's own JSON log format.** If `opex-infra-cdk` turns on Lambda's JSON log format, Lambda would add the request ID to every line, and the per-invocation request ID line could go.

## References

- `opex-infra-cdk`'s local environment: `local/start.sh up` builds this module and runs `LocalPoller poll`; `local/start.sh collect` runs `LocalPoller fan-out`

- `docs/high-level-design.md`: One function, three triggers; Concurrency, retries and dead-lettering; Fast cold starts; Requirements on `opex-infra-cdk`
- Inbound dispatch (`INB`): `WorkItemDelivery`, outcomes, `WorkItemLease`, the health report
- Work-item contract (`MSG`): `WorkItemWriter`
- Fan-out (`FAN`): `publishAll` and its failure rule
- Job executions (`JOB`): publishing the chained aggregate
- Configuration and wiring (`CFG`): `AppConfig`, `SecretProvider`, `CachingSecretProvider`, `CoreWiring` (to be written)
- Persistence (`PER`): lazy MongoDB client
- `opex-aggregator-worker`: its AWS host design, for the shared dead-letter attribute names
- `opex-infra-cdk`: the function, alias, queues, event source mapping, schedule, role and environment variables
