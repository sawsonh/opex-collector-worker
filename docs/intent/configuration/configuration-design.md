---
parent: high-level-design
prefix: CFG
---

# Configuration and wiring

## Context and Design Philosophy

Configuration and wiring decide what the worker runs with and how its object graph is put together. This component owns:

- **profiles** and the typed core configuration, `AppConfig`;
- the core config files in `core/src/main/resources/config/`;
- the `SecretProvider` interface and its caching decorator;
- the secret suppliers that resolve the MongoDB settings and the GitHub token on first use;
- `CoreWiring`, the host-neutral composition root, which builds every neutral adapter, use case and the inbound dispatcher.

It lives in `core`: `AppConfig` and `CoreWiring` in `wiring/`, `SecretProvider` and its decorator in `infrastructure/secrets/`. The host's own wiring (`AwsWiring`), host config files, the cloud `SecretProvider` and the `WorkItemPublisher` implementation belong to the AWS host (`AWS`).

Three principles guide it:

- **Config enters at the edge, as plain values.** Only the composition roots read environment variables, config files or secrets. Everything they build receives plain values and collaborators through its constructor, and never asks which profile is active.
- **Fail fast, never default to production.** A missing or invalid setting stops the worker with an error naming the setting (never its value). Nothing falls back to PROD or to a guessed value.
- **Build early, connect late.** The whole object graph is built once per execution environment, before any work arrives, and building it does no I/O. Secrets are read and connections opened on first use, so a SnapStart snapshot holds neither.

## Profiles

The profile is chosen by the `OPEX_PROFILE` environment variable: exactly `LOCAL`, `QA` or `PROD`. A missing, blank or other value (including other casings) stops start-up with an error naming `OPEX_PROFILE`.

The profile selects only which config files load. It doesn't name the database (the secret's `mongodb-database` does), the secrets (`OPEX_MONGODB_SECRET_NAME` and `OPEX_GITHUB_TOKEN_SECRET_NAME` do) or the queues (the `OPEX_*_QUEUE_URL` and `OPEX_COLLECTOR_DLQ_URL` variables do, read by the host).

## Core configuration

`AppConfig.load(Map<String, String> environment)` reads `OPEX_PROFILE` from the map it's given (the host passes `System.getenv()`; tests pass their own), then loads `config/application-<profile>.yaml` (lowercase profile) from the classpath and returns an immutable, validated `AppConfig`:

| Setting | YAML key | Value in every profile | Rule | Used by |
|---|---|---|---|---|
| Profile | (from `OPEX_PROFILE`) | | `LOCAL`, `QA` or `PROD` | Host wiring, to pick host config |
| Recovery window | `workItem.recoveryWindowDays` | `7` | Integer, 1 to 31 | Ingest message parser (`MSG`), fan-out (`FAN`) |
| Retry delay base | `retry.baseDelay` | `PT1M` | ISO-8601 duration, at least 1 second | Inbound dispatcher (`INB`) |
| Retry delay cap | `retry.maxDelay` | `PT15M` | ISO-8601 duration, at least `retry.baseDelay`, at most 12 hours | Inbound dispatcher (`INB`) |
| Attempts before dead-lettering | `retry.maxAttempts` | `4` | Integer, 1 to 10 | Inbound dispatcher (`INB`): the attempt that gets a zero delay |
| GitHub API base URL | `github.apiBaseUrl` | `https://api.github.com` | Absolute `https` URL with no query or fragment | GitHub adapter (`GHI`) |

Each profile's file is complete: every key is present, and there's no merging of a shared file with a profile overlay. A missing key, an unknown key, a value of the wrong type or a value outside its rule stops start-up with an error naming the file and the key. The 12-hour cap on `retry.maxDelay` is the queue's own limit on how long a message can be hidden. `retry.maxAttempts` must equal the collector queue's `maxReceiveCount`, which `opex-infra-cdk` sets to 4.

Config files hold no secrets, connection strings, database names, queue URLs or account details.

Fixed behaviour is not configured: driver settings (`PER`), GitHub HTTP timeouts, page sizes and the rate-limit backoff cap (`GHI`) are constants in their adapters, because they don't differ between environments.

## Secrets

```java
interface SecretProvider {                 // infrastructure/secrets/
  String plaintext(String secretName);
  Map<String, String> keyValues(String secretName);
}
```

- **`plaintext`** returns the secret's whole value as a string (the GitHub token).
- **`keyValues`** returns the secret as string key-value pairs (the MongoDB secret).

The host's implementation reads the secret from its secret store (on AWS, `AwsSecretsManagerSecretProvider`). It throws `SecretUnavailableException` (naming the secret, never a value) when the secret can't be read or doesn't have the requested form.

`CachingSecretProvider` decorates the host's implementation. It reads each secret once, on first request, and keeps it in memory for the life of the execution environment. It never writes a secret to disk, an environment variable or a log. A failed read isn't cached, so the next request tries again.

Only `CoreWiring` and the host wiring hold a `SecretProvider`. Adapters receive the values they need through a supplier that resolves on first use.

### Secret suppliers

`CoreWiring` builds two memoised suppliers. Each reads its secret on first call, validates it, and remembers the result. A failed call isn't memoised, so the next call tries again.

| Supplier | Reads | Returns | Validation |
|---|---|---|---|
| MongoDB settings | `keyValues(mongoSecretName)` | `MongoConnectionSettings`: `mongodb-uri`, `mongodb-user`, `mongodb-pass`, `mongodb-database` | Every key present and non-blank; otherwise a configuration error naming the key |
| GitHub token | `plaintext(githubTokenSecretName)` | The token, trimmed | Non-blank; otherwise a configuration error naming the secret |

`MongoConnectionSettings` and the token have `toString` methods that never print the secret values.

## CoreWiring

```java
CoreWiring(AppConfig config, SecretProvider secrets,
           String mongoSecretName, String githubTokenSecretName,
           WorkItemPublisher publisher, Clock clock)
```

The host wiring calls it once per execution environment, with its caching `SecretProvider`, the secret names from `OPEX_MONGODB_SECRET_NAME` and `OPEX_GITHUB_TOKEN_SECRET_NAME`, its `WorkItemPublisher` and `Clock.systemUTC()`. It builds, in dependency order:

1. **Secret suppliers** (above).
2. **Persistence** (`PER`): `MongoClientHolder` (given the MongoDB settings supplier), then `MongoGitHubPullRequestRepository`, `MongoJobExecutionRepository`, `MongoSourceConfigRepository` and the `DataStoreHealth` implementation.
3. **GitHub adapter** (`GHI`): `GitHubGraphQlClient`, given `github.apiBaseUrl`, the token supplier and the clock. It creates its JDK `HttpClient` on first use, so no client thread or connection exists in the snapshot.
4. **Messaging** (`MSG`): one payload parser per collector in a map keyed by collector; `IngestMessageParser` with that map, the clock and `workItem.recoveryWindowDays`.
5. **Application:**
   - one collection handler per collector (`GitHubIngestHandler` first), each wrapped in `RecordingCollectionHandler` (`JOB`) with `MongoJobExecutionRepository`, the publisher and the clock, in a map keyed by collector;
   - `FanOutUseCase` (`FAN`) with the source configuration and job execution repositories, the publisher, the clock and `workItem.recoveryWindowDays`.
6. **Inbound** (`INB`): the dispatcher with the parser, the handler map, `FanOutUseCase`, the two secret suppliers and `DataStoreHealth` (for the health check), the retry settings and the clock.

It exposes the dispatcher's three operations to the host, and nothing else.

Building does no I/O: it reads no secret, opens no connection, makes no network call and generates no random value. The first work item, fan-out or health check after start or restore triggers the suppliers. Adding a collector adds one entry to each of the two maps, and nothing else in `CoreWiring` changes.

`WorkItemWriter` (`MSG`) has no dependencies. The host wiring creates it for its `WorkItemPublisher`, since the publisher is built before `CoreWiring`.

`CoreWiring` and the host wiring are the only places that use `new` on collaborators, and the only code that may reference both MongoDB types and the other layers.

## Errors at start-up and first use

| When | Problem | Result |
|---|---|---|
| Start-up (building the graph) | `OPEX_PROFILE` missing or invalid; a config file missing, unreadable or invalid | Error naming the variable, file or key. The execution environment fails to start, so a published version with this problem never runs, and the deploy fails |
| First use | A secret can't be read | `SecretUnavailableException`: a work item ends *failed* (`UNEXPECTED`) and is retried; fan-out fails and the schedule retries it; the health check fails |
| First use | A required MongoDB key missing or blank, or a blank token | Configuration error naming the key or secret: the same results as above |

Because every deploy runs the health check before promotion, and the health check resolves both secrets, a version whose secrets are unreadable or incomplete never goes live.

## Testing

- `AppConfig`: each profile's file loads and validates; each rule rejects a bad value with an error naming the key; a missing or invalid `OPEX_PROFILE` is rejected; unknown and missing keys are rejected; errors never contain values.
- `CachingSecretProvider`: one read per secret name and form; failures aren't cached.
- Secret suppliers: required keys and a non-blank token; memoised after success, not after failure; messages name keys or secrets, never values; `toString` hides values.
- `CoreWiring`: building with a `SecretProvider` that fails on any call, and a publisher that fails on any call, succeeds (proving no I/O at build time); every value of the `collector` enum has a payload parser and a collection handler.
- ArchUnit: only `wiring/` and the host wiring reference `SecretProvider`; nothing in `core` reads environment variables.

## Decisions & Alternatives

| Decision | Chosen | Alternatives Considered | Rationale |
|---|---|---|---|
| Per-profile config files | Three complete files, no merging | One shared file plus profile overlays; environment variables for every setting | Each environment's settings can be read in one place, with no merge rules to reason about. The duplication is a handful of lines. |
| Unknown config keys | Rejected | Ignored | The files are owned by this repo, so an unknown key is a typo that would otherwise silently leave a default in place. |
| What is configurable | Recovery window, retry delays and attempts, GitHub base URL | Also driver settings, GitHub timeouts, page sizes and backoff | Only values that might differ by environment or test (the base URL points at WireMock), or be tuned without a code change. The rest are the same everywhere and belong with the adapter that uses them. |
| `AppConfig` takes the environment as a map | `load(Map<String, String>)` | Reading `System.getenv()` inside `AppConfig` | Tests can supply any environment without process-level tricks, and only the host decides where variables come from. |
| Two secret forms | `plaintext` and `keyValues` | Store the GitHub token as a key-value secret too | The token secret is plaintext by decision, while the MongoDB secret is shared key-value. One interface reads both, without changing how either is stored. |
| Secret caching | For the life of the execution environment | A time-to-live; no cache | One read per environment keeps cost and latency down. Environments are recycled within hours, so a rotated credential is picked up by new environments soon after. |
| Secret resolution | Lazily, through memoised suppliers | Resolved in `CoreWiring` while building | Building runs during SnapStart initialisation, and a secret read there would be frozen into the snapshot. |
| The host passes the `WorkItemPublisher` into `CoreWiring` | Built by the host, passed in | `CoreWiring` builds it from queue URLs | Publishing is a cloud adapter, and `core` must not know queue URLs or SDKs. |
| `Clock` passed into `CoreWiring` | The host passes `Clock.systemUTC()` | `CoreWiring` creates it | Integration tests can fix time for the whole graph. |
| Collector maps built in `CoreWiring` | Two maps (payload parsers, collection handlers), one entry per collector each | Service discovery; reflection | Hand wiring keeps start-up fast and explicit, and a test checks every collector has both entries. |

## Open Questions & Future Decisions

### Resolved
1. ✅ The database name comes from the secret's `mongodb-database`, not from config.

### Deferred
1. **Credential rotation inside a running environment.** A rotated MongoDB password or GitHub token is picked up only by new execution environments. If rotation must take effect at once, a supplier could be reset when its credential is refused (for GitHub, on `SOURCE_AUTH_FAILED`).

## References

- `docs/high-level-design.md`: Environments and profiles; Fast cold starts; Modules and layers
- Work-item contract (`MSG`): the parser's recovery window and clock; `WorkItemWriter`
- Inbound dispatch (`INB`): retry settings and the health check's secret resolution
- Fan-out (`FAN`): the recovery window
- GitHub ingest (`GHI`): `GitHubGraphQlClient` and `github.apiBaseUrl`
- Job executions (`JOB`): `RecordingCollectionHandler`
- Persistence (`PER`): `MongoClientHolder`, `MongoConnectionSettings` and the repositories
- AWS host (`AWS`): `AwsWiring`, host config files, `AwsSecretsManagerSecretProvider` and `SqsWorkItemPublisher`
