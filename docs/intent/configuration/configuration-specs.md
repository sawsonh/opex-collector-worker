# Configuration and wiring — EARS specs

Design: `configuration-design.md` (prefix `CFG`).

## Profiles and core configuration

- [x] **CFG-PRO-001**: If `OPEX_PROFILE` is missing, blank, or not exactly `LOCAL`, `QA` or `PROD`, then `AppConfig.load` shall stop start-up with an error naming `OPEX_PROFILE`.
- [x] **CFG-CONF-001**: `AppConfig.load(environment)` shall read `OPEX_PROFILE` from the given map and load `config/application-<lowercase profile>.yaml` from the classpath into an immutable `AppConfig`.
- [x] **CFG-CONF-002**: `AppConfig` shall require `workItem.recoveryWindowDays` (integer 1–31), `retry.baseDelay` (ISO-8601, at least 1 s), `retry.maxDelay` (at least `retry.baseDelay`, at most 12 h), `retry.maxAttempts` (integer 1–10) and `github.apiBaseUrl` (absolute `https` URL with no query or fragment).
- [x] **CFG-CONF-003**: If a core config file is missing or unreadable, or has a missing key, an unknown key, a value of the wrong type or a value outside its rule, then `AppConfig.load` shall stop start-up with an error naming the file and key, never the value.
- [x] **CFG-CONF-004**: Each profile's core config file shall set `workItem.recoveryWindowDays` 7, `retry.baseDelay` `PT1M`, `retry.maxDelay` `PT15M`, `retry.maxAttempts` 4 and `github.apiBaseUrl` `https://api.github.com`, and hold no secret, connection string, database name, queue URL or account detail.

## Secrets

- [x] **CFG-SEC-001**: `SecretProvider` shall offer `plaintext(secretName)` and `keyValues(secretName)`.
- [x] **CFG-SEC-002**: `CachingSecretProvider` shall read each secret once per name and form, keep it in memory only, and not cache a failed read.
- [x] **CFG-SEC-003**: When first called, the MongoDB settings supplier shall read `keyValues(mongoSecretName)` and return `MongoConnectionSettings`; if `mongodb-uri`, `mongodb-user`, `mongodb-pass` or `mongodb-database` is missing or blank, then it shall throw a configuration error naming the key.
- [x] **CFG-SEC-004**: When first called, the GitHub token supplier shall read `plaintext(githubTokenSecretName)` and return it trimmed; if it's blank, then it shall throw a configuration error naming the secret.
- [x] **CFG-SEC-005**: The MongoDB settings and GitHub token suppliers shall remember a successful result and retry after a failed one.
- [x] **CFG-SEC-006**: `MongoConnectionSettings` and the token holder shall never print secret values from `toString`.

## CoreWiring

- [x] **CFG-WIR-001**: `CoreWiring(config, secrets, mongoSecretName, githubTokenSecretName, publisher, clock)` shall build the persistence adapter, the GitHub adapter, the ingest message parser, the recorded collection handlers, `FanOutUseCase` and the dispatcher, and expose only the dispatcher's three operations.
- [x] **CFG-WIR-002**: Building `CoreWiring` shall read no secret, open no connection, make no network call and generate no random value.
- [x] **CFG-WIR-003**: `CoreWiring` shall register, for every value of the `collector` enum, one payload parser and one collection handler.
- [x] **CFG-WIR-004**: `GitHubGraphQlClient` shall create its JDK `HttpClient` on first use, not when built.
