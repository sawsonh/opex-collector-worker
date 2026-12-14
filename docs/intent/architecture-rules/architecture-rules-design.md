---
parent: high-level-design
prefix: ARC
---

# Architecture rules

## Context and Design Philosophy

The high-level design sets the code's shape: Clean Architecture layers inside a host-neutral `core`, storage-neutral ports, and one module per cloud host. This component makes that shape checkable. It owns the build-time checks that fail when code crosses a boundary, so drift is caught in a pull request rather than found in review.

Two mechanisms share the work:

- **Gradle module boundaries** stop `core` from compiling against a cloud SDK at all.
- **ArchUnit tests** check the rules a module boundary can't express: layer direction, where MongoDB may appear, how interfaces are named, where DTOs travel.

Each rule protects a swap the HLD promises: another host (a new module, no `core` change), another store (new repositories, no port change), another source (a new adapter, no use case change).

The tests live in `core/src/test/java/com/sawsonh/opex/collector/architecture/` and run in `./gradlew build`. A failing rule fails the build; there are no exemption lists or frozen violations.

## Layers

| Layer | Package under `com.sawsonh.opex.collector` | May depend on |
|---|---|---|
| Domain | `domain..` | `java..` only |
| Application | `application..` | `domain`, `java..`, `org.slf4j..` |
| Infrastructure | `infrastructure..` | `application`, `domain`, third-party libraries other than cloud SDKs |
| Wiring | `wiring..` | Everything in `core` |

Nothing in `core` depends on `wiring` except `wiring` itself. Infrastructure adapters don't depend on one another, with two exceptions, both used by the inbound dispatcher (`infrastructure.inbound`): the messaging adapter's `IngestMessageParser`, because turning a message into a command is the dispatcher's first step, and the neutral `DataStoreHealth` interface in `infrastructure.persistence`, for the health check. Nothing outside `infrastructure.persistence` references `infrastructure.persistence.mongodb`. The GitHub, persistence, secrets and messaging adapters share nothing but domain and application types.

Application may log through SLF4J, because fan-out and the recorder write operational log lines; it uses no other library. Domain uses only the JDK: no logging, no JSON, no driver types.

## Rules

| Rule | Checked by |
|---|---|
| Layer dependencies follow the table above | ArchUnit `layeredArchitecture` |
| Infrastructure adapters don't depend on one another, except `infrastructure.inbound` on `infrastructure.messaging` and on `DataStoreHealth` | ArchUnit slices |
| `core` has no cloud SDK or host library (`software.amazon..`, `com.amazonaws..`, `com.azure..`, `com.microsoft.azure..`) | Gradle (no such dependency in `core`) and ArchUnit |
| MongoDB driver and BSON types (`com.mongodb..`, `org.bson..`) are referenced only in `infrastructure.persistence..` and `wiring..` | ArchUnit |
| Interfaces in `core` don't carry a vendor technology in their simple name: `Aws`, `Sqs`, `Lambda`, `EventBridge`, `SecretsManager`, `Mongo`, `Azure` | ArchUnit |
| Classes in an adapter's `dto` or `document` packages are used only inside that adapter's package | ArchUnit |
| Jackson (`com.fasterxml.jackson..`) is referenced only in `infrastructure..` and `wiring..` | ArchUnit |
| Application classes hold only `final` fields, and no layer in `core` other than `wiring` declares mutable `static` fields | ArchUnit |
| `SecretProvider` is referenced only in `wiring..` and `infrastructure.secrets..`, and only `wiring..` reads environment variables (`System.getenv`) | ArchUnit (shared with `CFG`) |

Source names (`GitHub`, `Jira`) are allowed in interface names, because they name business data sources, not hosting or storage.

Lazy holders in infrastructure (`MongoClientHolder`, the secret suppliers, the GitHub client's `HttpClient`) keep non-final instance fields by design; the `final`-field rule applies to application classes only.

## Decisions & Alternatives

| Decision | Chosen | Alternatives Considered | Rationale |
|---|---|---|---|
| Enforcement | Gradle modules for cloud SDKs, ArchUnit for the rest | Code review only; Java modules (JPMS) | Review misses imports. JPMS adds module descriptors to every package and complicates the shaded Lambda JAR, for rules ArchUnit expresses directly. |
| Exemptions | None; a violation fails the build | ArchUnit freezing of existing violations | The code is new, so there's nothing to freeze, and an exemption list grows quietly. |
| SLF4J in application | Allowed | Logging only in infrastructure, through a port | Fan-out's per-item lines and the recorder's failure logs are operational facts of the use case. A logging port would add a seam no test needs. |
| Vendor names in interfaces | A fixed token list, checked on simple names | A naming review | The list matches the hosts and store in use and grows with them. |
| Field rule scope | `final` fields in application; no mutable statics anywhere outside wiring | `final` everywhere | Infrastructure's lazy holders must mutate once after restore, which is the SnapStart rule. |

## Open Questions & Future Decisions

### Deferred
1. **The `aws` module's own rules.** Whether ArchUnit also checks that `aws` holds no business logic (for example that it never references `domain` beyond the types the dispatcher returns). Its size keeps review sufficient for now.

## References

- `docs/high-level-design.md`: Host-neutral core; Storage-neutral business logic; Modules and layers
- `AGENTS.md`: Architecture rules
- Configuration and wiring (`CFG`): `SecretProvider` and environment variable containment
- Persistence (`PER`): `MongoClientHolder`
