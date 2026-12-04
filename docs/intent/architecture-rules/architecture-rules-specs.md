# Architecture rules — EARS specs

Design: `architecture-rules-design.md` (prefix `ARC`).

The **architecture tests** are the ArchUnit tests in `core/src/test/java/com/sawsonh/opex/collector/architecture/`, run by `./gradlew build` over `core`'s main classes. Package names below are relative to `com.sawsonh.opex.collector`.

- [x] **ARC-001**: The architecture tests shall fail the build if a class in `domain..` depends on anything outside `domain..` and `java..`.
- [x] **ARC-002**: The architecture tests shall fail the build if a class in `application..` depends on anything outside `application..`, `domain..`, `java..` and `org.slf4j..`.
- [x] **ARC-003**: The architecture tests shall fail the build if a class outside `wiring..` depends on a class in `wiring..`.
- [x] **ARC-004**: The architecture tests shall fail the build if a class in one `infrastructure` adapter package (`inbound`, `messaging`, `github`, `persistence`, `secrets`) depends on another, except `infrastructure.inbound` on `infrastructure.messaging` and on `infrastructure.persistence.DataStoreHealth`.
- [x] **ARC-005**: The architecture tests shall fail the build if a class outside `infrastructure.persistence..` depends on a class in `infrastructure.persistence.mongodb..`, other than in `wiring..`.
- [x] **ARC-006**: The `core` module's Gradle build shall declare no dependency on a cloud SDK or host library, and the architecture tests shall fail the build if any `core` class references `software.amazon..`, `com.amazonaws..`, `com.azure..` or `com.microsoft.azure..`.
- [x] **ARC-007**: The architecture tests shall fail the build if a class outside `infrastructure.persistence..` and `wiring..` references `com.mongodb..` or `org.bson..`.
- [x] **ARC-008**: The architecture tests shall fail the build if a class outside `infrastructure..` and `wiring..` references `com.fasterxml.jackson..`.
- [x] **ARC-009**: The architecture tests shall fail the build if an interface in `core` has a simple name containing `Aws`, `Sqs`, `Lambda`, `EventBridge`, `SecretsManager`, `Mongo` or `Azure`.
- [x] **ARC-010**: The architecture tests shall fail the build if a class in an adapter's `dto` or `document` package is used outside that adapter's package.
- [x] **ARC-011**: The architecture tests shall fail the build if a class in `application..` declares a non-`final` field.
- [x] **ARC-012**: The architecture tests shall fail the build if a class in `core` outside `wiring..` declares a non-`final` `static` field.
- [x] **ARC-013**: The architecture tests shall fail the build if a class outside `wiring..` and `infrastructure.secrets..` references `SecretProvider`, or a class outside `wiring..` calls `System.getenv`.
- [x] **ARC-014**: The architecture tests shall check every rule without exemption lists or frozen violations.
