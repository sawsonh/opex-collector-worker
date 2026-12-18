# AWS host — EARS specs

Design: `aws-host-design.md` (prefix `AWS`).

The **entry point** is `LambdaEntryPoint` in the `aws` module, a `RequestStreamHandler`.

## Recognising input

- [x] **AWS-EP-001**: When the input is an object with a `Records` array whose every element has `eventSource` `aws:sqs`, the entry point shall handle it as an SQS event.
- [x] **AWS-EP-002**: When the input is exactly `{"mode": "fan-out"}`, the entry point shall call the dispatcher's `scheduleTick()`.
- [x] **AWS-EP-003**: When the input is exactly `{"mode": "health-check"}`, the entry point shall call the dispatcher's `healthCheck()`.
- [x] **AWS-EP-004**: If the input matches none of AWS-EP-001 to AWS-EP-003, then the entry point shall log that it was unrecognised, without the input, and fail the invocation.
- [x] **AWS-EP-005**: When invoked, the entry point shall log one line with the Lambda request ID and the event kind (`sqs`, `fan-out` or `health-check`) before calling the dispatcher.

## Fan-out and health check

- [x] **AWS-FO-001**: When `scheduleTick()` returns, the entry point shall return `{"status": "done"}`; if it throws, the entry point shall fail the invocation with a function error.
- [x] **AWS-HC-001**: When `healthCheck()` returns, the entry point shall return its report as JSON; if it throws, the entry point shall fail the invocation with a function error whose message is a reason code with no secret or connection detail.

## Work items

- [x] **AWS-WI-001**: When an SQS event holds more than one record, the entry point shall dispatch only the first, log a `WARN` with the count, and report every other record as a batch item failure.
- [x] **AWS-WI-002**: When dispatching an SQS record, the entry point shall build a `WorkItemDelivery` from its body, `messageId`, `ApproximateReceiveCount` (or 1 if missing or not a positive integer) and an `SqsWorkItemLease` for its receipt handle.
- [x] **AWS-WI-003**: When the dispatcher returns `Succeeded`, the entry point shall report no batch item failure for the record.
- [x] **AWS-WI-004**: When the dispatcher returns `Failed`, the entry point shall report a batch item failure for the record.
- [x] **AWS-WI-005**: When the dispatcher returns `Rejected`, the entry point shall send the record's body unchanged to `OPEX_COLLECTOR_DLQ_URL` with string attributes `opex-rejection-reason`, `opex-rejection-detail` (when present), `opex-correlation-id` (when present) and `opex-source-message-id`, and report no batch item failure.
- [x] **AWS-WI-006**: If the dead-letter send fails, or the dispatcher throws, then the entry point shall report a batch item failure for the record.
- [x] **AWS-WI-007**: The entry point shall answer an SQS event with `{"batchItemFailures": [{"itemIdentifier": "<messageId>"}, …]}`.
- [x] **AWS-LEASE-001**: When `SqsWorkItemLease.setRetryDelay(delay)` is called, it shall call `ChangeMessageVisibility` on `OPEX_COLLECTOR_QUEUE_URL` with the delay rounded up to whole seconds and limited to 0–43,200, and throw any SDK error.

## Publishing

- [x] **AWS-PUB-001**: `SqsWorkItemPublisher` shall send `IngestWorkItem`s to `OPEX_COLLECTOR_QUEUE_URL` and `AggregateWorkItem`s to `OPEX_AGGREGATOR_QUEUE_URL`, with the body from `WorkItemWriter` and no message attributes or delay.
- [x] **AWS-PUB-002**: When `publish(item)` is called, `SqsWorkItemPublisher` shall call `SendMessage`, and throw `WorkItemPublishException` on any SDK error.
- [x] **AWS-PUB-003**: When `publishAll(items)` is called, `SqsWorkItemPublisher` shall group items by queue in their given order and call `SendMessageBatch` with at most 10 entries per call, each entry's ID its position in the batch.
- [x] **AWS-PUB-004**: When `publishAll` finishes, `SqsWorkItemPublisher` shall return the entries listed as failed and every entry of a batch whose call threw, and never throw for a send failure.

## Secrets

- [x] **AWS-SEC-001**: `AwsSecretsManagerSecretProvider.plaintext(name)` shall return the secret's whole `SecretString`.
- [x] **AWS-SEC-002**: `AwsSecretsManagerSecretProvider.keyValues(name)` shall parse `SecretString` as a JSON object whose values are all strings.
- [x] **AWS-SEC-003**: If a secret is missing, binary-only, empty, not a JSON object where one is needed, has a non-string value, or the SDK call fails, then `AwsSecretsManagerSecretProvider` shall throw `SecretUnavailableException` naming the secret and never its content.

## Wiring and SnapStart

- [x] **AWS-WIR-001**: `AwsWiring` shall build the object graph once per execution environment, from a static initialiser that `LambdaEntryPoint`'s constructor triggers during Lambda initialisation.
- [x] **AWS-WIR-002**: If `OPEX_COLLECTOR_QUEUE_URL`, `OPEX_COLLECTOR_DLQ_URL`, `OPEX_AGGREGATOR_QUEUE_URL`, `OPEX_MONGODB_SECRET_NAME` or `OPEX_GITHUB_TOKEN_SECRET_NAME` is missing or blank, then `AwsWiring` shall stop start-up with an error naming the variable.
- [x] **AWS-WIR-003**: `AwsWiring` shall load `config/aws-<profile>.yaml`, accepting only the optional keys `endpointOverride` and `region`, and stop start-up on an unknown key, a malformed URL or an unknown region.
- [x] **AWS-WIR-004**: `AwsWiring` shall build the SQS and Secrets Manager clients with the URL-connection HTTP client, the default credentials provider, and the host config's endpoint override and region when set.
- [x] **AWS-WIR-005**: `aws-local.yaml` shall set only `endpointOverride`, to MiniStack, so that in every profile the AWS SDK clients take their region from `AWS_REGION`.
- [x] **AWS-SNAP-001**: Building the graph shall make no AWS call, read no secret, open no connection and generate no random value.
- [x] **AWS-LOG-001**: The `aws` module shall log one JSON object per line to stdout with the UTC timestamp, level, logger, message, exception and every MDC key, at root level `INFO`, with AWS SDK and MongoDB driver loggers at `WARN`.

## Local poller

`LocalPoller` is the `main` class in the `aws` module that drives `LambdaEntryPoint` on a developer's machine.

- [x] **AWS-LOC-001**: When `LocalPoller` is run with an argument list other than exactly `poll` or exactly `fan-out`, it shall print its usage to stderr and exit with status 2.
- [x] **AWS-LOC-002**: If `OPEX_PROFILE` is not `LOCAL`, then `LocalPoller` shall exit with status 2 and an error saying it runs only under the `LOCAL` profile, before building the entry point or making any AWS call.
- [x] **AWS-LOC-003**: If building the entry point or its SQS client fails, then `LocalPoller` shall log the start-up error and exit with status 2.
- [x] **AWS-LOC-004**: When run with `fan-out`, `LocalPoller` shall pass `{"mode": "fan-out"}` to `LambdaEntryPoint` once, then exit with status 0 if it returns and 1 if it throws.
- [x] **AWS-LOC-005**: While run with `poll`, `LocalPoller` shall receive from `OPEX_COLLECTOR_QUEUE_URL` at most one message per request, with a 20-second wait and the `ApproximateReceiveCount` attribute, and handle each message before receiving the next.
- [x] **AWS-LOC-006**: When `LocalPoller` receives a message, it shall pass `LambdaEntryPoint` an SQS event of one record holding `eventSource` `aws:sqs` and the message's `messageId`, `receiptHandle`, `body` and `attributes.ApproximateReceiveCount`.
- [x] **AWS-LOC-007**: When `LambdaEntryPoint`'s response to a received message lists no batch item failure, `LocalPoller` shall delete the message; if the response lists a failure or the entry point throws, then `LocalPoller` shall leave the message on the queue.
- [x] **AWS-LOC-008**: If a receive or a delete fails, then `LocalPoller` shall log a `WARN` with the error's type and no message body, and after a failed receive wait 5 seconds before receiving again.
- [x] **AWS-LOC-009**: When `LocalPoller` receives SIGTERM or SIGINT while run with `poll`, it shall stop receiving, let the work item in progress finish, and exit with status 0.
- [x] **AWS-LOC-010**: `LocalPoller` shall give `LambdaEntryPoint` a `Context` whose request ID is `local-` followed by a new UUID for each invocation.
