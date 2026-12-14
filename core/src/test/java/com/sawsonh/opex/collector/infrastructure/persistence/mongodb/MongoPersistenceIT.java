package com.sawsonh.opex.collector.infrastructure.persistence.mongodb;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.CreateCollectionOptions;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.TimeSeriesOptions;
import com.mongodb.client.model.Updates;
import com.sawsonh.opex.collector.application.port.out.CollectingOutcome;
import com.sawsonh.opex.collector.application.port.out.ConfiguredSourceUnit;
import com.sawsonh.opex.collector.application.port.out.JobExecutionIdentity;
import com.sawsonh.opex.collector.domain.model.Collector;
import com.sawsonh.opex.collector.domain.model.CorrelationId;
import com.sawsonh.opex.collector.domain.model.Period;
import com.sawsonh.opex.collector.domain.model.PullRequest;
import com.sawsonh.opex.collector.domain.model.PullRequest.Comment;
import com.sawsonh.opex.collector.domain.model.PullRequest.CommentKind;
import com.sawsonh.opex.collector.domain.model.PullRequest.Commits;
import com.sawsonh.opex.collector.domain.model.PullRequest.FileChanges;
import com.sawsonh.opex.collector.domain.model.PullRequest.Participant;
import com.sawsonh.opex.collector.domain.model.PullRequest.Review;
import com.sawsonh.opex.collector.domain.model.PullRequest.Size;
import com.sawsonh.opex.collector.domain.model.Repo;
import com.sawsonh.opex.collector.domain.model.SourceUnit;
import com.sawsonh.opex.collector.domain.model.TenantId;
import com.sawsonh.opex.collector.testing.LogCapture;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** The persistence adapter against a real MongoDB. Needs Docker. */
@Tag("integration")
@Testcontainers
class MongoPersistenceIT {

  @Container
  static final GenericContainer<?> MONGO =
      new GenericContainer<>("mongo:8.0")
          .withExposedPorts(27017)
          .withEnv("MONGO_INITDB_ROOT_USERNAME", "collector")
          .withEnv("MONGO_INITDB_ROOT_PASSWORD", "pa55word");

  static final TenantId TENANT = new TenantId("6b0480d6e2f81b78584bc4d6");
  static final TenantId OTHER_TENANT = new TenantId("7c1591e7f3a92c89695cd5e7");
  static final SourceUnit REPO = new SourceUnit("acme/widgets");
  static final String DATABASE = "opex_test";

  @RegisterExtension final LogCapture logs = new LogCapture();

  MongoClientHolder holder;
  MongoClient admin;
  MongoDatabase db;

  String uri(String path) {
    return "mongodb://" + MONGO.getHost() + ":" + MONGO.getMappedPort(27017) + "/" + path;
  }

  @BeforeEach
  void freshDatabase() {
    admin =
        MongoClients.create(uri("admin").replace("mongodb://", "mongodb://collector:pa55word@"));
    db = admin.getDatabase(DATABASE);
    db.drop();
    admin.getDatabase("other_db").drop();
    db.createCollection(
        CollectionNames.RAW_GITHUB_PRS,
        new CreateCollectionOptions()
            .timeSeriesOptions(new TimeSeriesOptions("mergedAt").metaField("meta")));
    // The URI names another database, which must be ignored.
    holder =
        new MongoClientHolder(
            () -> new MongoConnectionSettings(uri("other_db"), "collector", "pa55word", DATABASE));
  }

  @AfterEach
  void close() {
    holder.client().close();
    admin.close();
  }

  MongoCollection<Document> raw() {
    return db.getCollection(CollectionNames.RAW_GITHUB_PRS);
  }

  MongoCollection<Document> jobs() {
    return db.getCollection(CollectionNames.JOB_EXECUTIONS);
  }

  static Period period(String start, String end) {
    return new Period(LocalDate.parse(start), LocalDate.parse(end));
  }

  /** The PR in the stored-document fixture. */
  static PullRequest fixturePr() {
    Participant reviewer = new Participant(7710342L, false);
    return new PullRequest(
        "6b0480d6e2f81b78584bc4d6:acme/widgets:1287",
        1287,
        new Participant(5832190L, false),
        Instant.parse("2026-11-20T09:15:03Z"),
        Instant.parse("2026-11-22T15:42:10Z"),
        Instant.parse("2026-11-20T11:02:47Z"),
        new Size(412, 87, 9, new FileChanges(3, 1, 4, 1)),
        new Commits(
            6, Instant.parse("2026-11-19T16:20:11Z"), Instant.parse("2026-11-22T14:58:30Z")),
        List.of(
            new Review(reviewer, "COMMENTED", Instant.parse("2026-11-20T13:30:00Z")),
            new Review(reviewer, "APPROVED", Instant.parse("2026-11-22T10:05:44Z"))),
        List.of(
            new Comment(
                new Participant(41898282L, true),
                CommentKind.ISSUE,
                Instant.parse("2026-11-20T09:16:10Z")),
            new Comment(reviewer, CommentKind.REVIEW, Instant.parse("2026-11-20T13:29:51Z"))),
        Instant.parse("2026-11-23T02:00:41Z"));
  }

  static PullRequest pr(TenantId tenant, int number, String mergedAt) {
    return new PullRequest(
        tenant.value() + ":acme/widgets:" + number,
        number,
        new Participant(null, false),
        Instant.parse(mergedAt).minusSeconds(3600),
        Instant.parse(mergedAt),
        null,
        new Size(1, 0, 1, new FileChanges(0, 0, 1, 0)),
        new Commits(0, null, null),
        List.of(),
        List.of(),
        Instant.parse("2026-11-24T02:00:00Z"));
  }

  List<Integer> storedNumbers(TenantId tenant) {
    List<Integer> numbers = new ArrayList<>();
    raw()
        .find(Filters.eq("meta.tenantId", new ObjectId(tenant.value())))
        .forEach(d -> numbers.add(d.getInteger("number")));
    numbers.sort(null);
    return numbers;
  }

  @Nested
  class Health {

    // @spec PER-HLT-001
    @Test
    void pingsWithoutTouchingData() {
      // Compared before and after, because a time-series collection also lists internal
      // collections (system.buckets.*, system.views) on some MongoDB versions.
      List<String> before = db.listCollectionNames().into(new ArrayList<>());
      new MongoDataStoreHealth(holder).checkHealth();
      assertThat(db.listCollectionNames().into(new ArrayList<>()))
          .containsExactlyInAnyOrderElementsOf(before)
          .contains(CollectionNames.RAW_GITHUB_PRS);
      assertThat(raw().countDocuments()).isZero();
    }
  }

  @Nested
  class CuratedPrs {

    // @spec PER-PR-001, PER-PR-002, PER-PR-003, PER-PR-004, PER-FIX-001
    @Test
    void storesExactlyTheFixtureDocument() throws IOException {
      new MongoGitHubPullRequestRepository(holder)
          .replaceRange(TENANT, REPO, period("2026-11-22", "2026-11-22"), List.of(fixturePr()));

      Document stored = raw().find().first();
      assertThat(stored).isNotNull();
      stored.remove("_id");
      Document expected;
      try (InputStream in =
          getClass().getResourceAsStream("/fixtures/persistence/raw_github_prs/merged-pr.json")) {
        expected = Document.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
      }
      // Document equality compares BSON types too (int32 vs int64, date vs string, ObjectId).
      assertThat(stored).isEqualTo(expected);
    }

    // @spec PER-RNG-001
    @Test
    void replacesOnlyTheRangeOfThatTenantAndRepo() {
      MongoGitHubPullRequestRepository repository = new MongoGitHubPullRequestRepository(holder);
      repository.replaceRange(
          TENANT,
          REPO,
          period("2026-11-20", "2026-11-24"),
          List.of(
              pr(TENANT, 1, "2026-11-20T23:59:59Z"),
              pr(TENANT, 2, "2026-11-21T00:00:00Z"),
              pr(TENANT, 3, "2026-11-23T23:59:59.999Z"),
              pr(TENANT, 4, "2026-11-24T00:00:00Z")));
      repository.replaceRange(
          OTHER_TENANT,
          REPO,
          period("2026-11-21", "2026-11-23"),
          List.of(pr(OTHER_TENANT, 9, "2026-11-22T12:00:00Z")));
      raw()
          .insertOne(
              new Document("mergedAt", java.util.Date.from(Instant.parse("2026-11-22T12:00:00Z")))
                  .append(
                      "meta",
                      new Document("tenantId", new ObjectId(TENANT.value()))
                          .append("repo", "acme/gadgets"))
                  .append("number", 77));

      repository.replaceRange(
          TENANT,
          REPO,
          period("2026-11-21", "2026-11-23"),
          List.of(pr(TENANT, 5, "2026-11-22T08:00:00Z")));

      assertThat(storedNumbers(TENANT)).containsExactly(1, 4, 5, 77);
      assertThat(storedNumbers(OTHER_TENANT)).containsExactly(9);
    }

    // @spec PER-RNG-002
    @Test
    void insertsLargeRangesInFull() {
      List<PullRequest> prs =
          IntStream.rangeClosed(1, 1203)
              .mapToObj(n -> pr(TENANT, n, "2026-11-22T12:00:00Z"))
              .toList();
      new MongoGitHubPullRequestRepository(holder)
          .replaceRange(TENANT, REPO, period("2026-11-22", "2026-11-22"), prs);
      assertThat(raw().countDocuments()).isEqualTo(1203);
    }

    // @spec PER-RNG-001, PER-RNG-002
    @Test
    void processingARangeTwiceLeavesTheSameDocuments() {
      MongoGitHubPullRequestRepository repository = new MongoGitHubPullRequestRepository(holder);
      List<PullRequest> prs =
          List.of(pr(TENANT, 1, "2026-11-22T01:00:00Z"), pr(TENANT, 2, "2026-11-22T02:00:00Z"));
      repository.replaceRange(TENANT, REPO, period("2026-11-22", "2026-11-22"), prs);
      repository.replaceRange(TENANT, REPO, period("2026-11-22", "2026-11-22"), prs);
      assertThat(storedNumbers(TENANT)).containsExactly(1, 2);
    }

    // @spec PER-RNG-003
    @Test
    void anEmptyRangeStillDeletes() {
      MongoGitHubPullRequestRepository repository = new MongoGitHubPullRequestRepository(holder);
      repository.replaceRange(
          TENANT,
          REPO,
          period("2026-11-22", "2026-11-22"),
          List.of(pr(TENANT, 1, "2026-11-22T01:00:00Z")));
      repository.replaceRange(TENANT, REPO, period("2026-11-22", "2026-11-22"), List.of());
      assertThat(storedNumbers(TENANT)).isEmpty();
    }

    // @spec PER-TEN-001
    @Test
    void storesTenantIdsAsObjectIds() {
      new MongoGitHubPullRequestRepository(holder)
          .replaceRange(
              TENANT,
              REPO,
              period("2026-11-22", "2026-11-22"),
              List.of(pr(TENANT, 1, "2026-11-22T01:00:00Z")));
      assertThat(raw().countDocuments(Filters.eq("meta.tenantId", TENANT.value()))).isZero();
      assertThat(raw().countDocuments(Filters.eq("meta.tenantId", new ObjectId(TENANT.value()))))
          .isEqualTo(1);
    }

    // @spec PER-CON-004
    @Test
    void neverWritesToTheUriDatabase() {
      new MongoGitHubPullRequestRepository(holder)
          .replaceRange(
              TENANT,
              REPO,
              period("2026-11-22", "2026-11-22"),
              List.of(pr(TENANT, 1, "2026-11-22T01:00:00Z")));
      assertThat(admin.getDatabase("other_db").listCollectionNames()).isEmpty();
    }
  }

  @Nested
  class JobExecutions {

    final Instant t1 = Instant.parse("2026-11-24T02:00:05Z");
    final Instant t2 = Instant.parse("2026-11-24T02:07:00Z");
    final CorrelationId id =
        new CorrelationId(UUID.fromString("5f1d2c7e-3a9b-4e8f-9c61-2b7d0e4a8f13"));

    MongoJobExecutionRepository repository() {
      return new MongoJobExecutionRepository(holder);
    }

    JobExecutionIdentity identity(Period period) {
      return new JobExecutionIdentity(id, TENANT, Collector.GITHUB, REPO, period);
    }

    Document stored() {
      return jobs().find(Filters.eq("_id", id.toString())).first();
    }

    // @spec JOB-DOC-001, JOB-DOC-002, PER-JE-002, PER-TEN-001
    @Test
    void createsTheDocumentWithItsIdentityInTheContractTypes() {
      assertThat(repository().recordCollecting(identity(period("2026-11-23", "2026-11-23")), t1))
          .isEqualTo(new CollectingOutcome.Started(false));
      Document doc = stored();
      assertThat(doc.get("_id")).isEqualTo("5f1d2c7e-3a9b-4e8f-9c61-2b7d0e4a8f13");
      assertThat(doc.get("tenantId")).isEqualTo(new ObjectId(TENANT.value()));
      assertThat(doc.get("collector")).isEqualTo("github");
      assertThat(doc.get("sourceUnit")).isEqualTo("acme/widgets");
      assertThat(doc.get("periodStart")).isEqualTo("2026-11-23");
      assertThat(doc.get("periodEnd")).isEqualTo("2026-11-23");
      assertThat(doc.get("status")).isEqualTo("COLLECTING");
      assertThat(doc.containsKey("collectedAt")).isFalse();
    }

    // @spec JOB-REC-004, PER-JE-002
    @Test
    void reportsAConflictAndLeavesTheDocumentUnchanged() {
      repository().recordCollecting(identity(period("2026-11-23", "2026-11-23")), t1);
      Document before = stored();
      assertThat(repository().recordCollecting(identity(period("2026-11-22", "2026-11-23")), t2))
          .isEqualTo(new CollectingOutcome.Conflict());
      assertThat(stored()).isEqualTo(before);
    }

    // @spec JOB-ST-002, PER-JE-004
    @Test
    void setsCollectedAtOnce() {
      repository().recordCollecting(identity(period("2026-11-23", "2026-11-23")), t1);
      repository().recordCollected(id, t1);
      repository().recordCollected(id, t2);
      assertThat(stored().getDate("collectedAt").toInstant()).isEqualTo(t1);
      assertThat(stored().get("status")).isEqualTo("COLLECTED");
      assertThat(repository().recordCollecting(identity(period("2026-11-23", "2026-11-23")), t2))
          .isEqualTo(new CollectingOutcome.Started(true));
    }

    // @spec JOB-ST-001, PER-JE-003
    @Test
    void neverMovesACollectedChainBack() {
      repository().recordCollecting(identity(period("2026-11-23", "2026-11-23")), t1);
      repository().recordCollected(id, t1);
      repository().recordCollecting(identity(period("2026-11-23", "2026-11-23")), t2);
      repository().recordCollectionFailed(id, t2);
      repository().recordCollectionRejected(id, t2);
      assertThat(stored().get("status")).isEqualTo("COLLECTED");
    }

    // @spec JOB-ST-001, JOB-DOC-003, PER-JE-003
    @Test
    void neverReplacesAnAggregationStatusAndKeepsUnknownFields() {
      repository().recordCollecting(identity(period("2026-11-23", "2026-11-23")), t1);
      repository().recordCollected(id, t1);
      jobs()
          .updateOne(
              Filters.eq("_id", id.toString()),
              Updates.combine(
                  Updates.set("status", "AGGREGATED"),
                  Updates.set("aggregatedAt", java.util.Date.from(t2)),
                  Updates.set("aggregatorNote", "kept")));
      repository().recordCollecting(identity(period("2026-11-23", "2026-11-23")), t2);
      repository().recordCollectionFailed(id, t2);
      Document doc = stored();
      assertThat(doc.get("status")).isEqualTo("AGGREGATED");
      assertThat(doc.get("aggregatorNote")).isEqualTo("kept");
      assertThat(doc.getDate("aggregatedAt").toInstant()).isEqualTo(t2);
    }

    // @spec PER-JE-003
    @Test
    void recordsFailedAndRejectedBeforeCollection() {
      repository().recordCollecting(identity(period("2026-11-23", "2026-11-23")), t1);
      repository().recordCollectionFailed(id, t1);
      assertThat(stored().get("status")).isEqualTo("COLLECTION_FAILED");
      repository().recordCollecting(identity(period("2026-11-23", "2026-11-23")), t2);
      assertThat(stored().get("status")).isEqualTo("COLLECTING");
      repository().recordCollectionRejected(id, t2);
      assertThat(stored().get("status")).isEqualTo("COLLECTION_REJECTED");
    }

    // @spec JOB-PORT-002, PER-JE-005
    @Test
    void findsTheLatestCollectedPeriodEndPerSourceUnit() {
      insertJob("2026-11-20", "github", TENANT, "acme/widgets", true);
      insertJob("2026-11-22", "github", TENANT, "acme/widgets", true);
      insertJob("2026-11-23", "github", TENANT, "acme/widgets", false);
      insertJob("2026-11-21", "github", TENANT, "acme/gadgets", true);
      insertJob("2026-11-23", "github", OTHER_TENANT, "acme/gadgets", true);
      insertJob("2026-11-23", "jira", TENANT, "acme/gadgets", true);
      insertJob("2026-11-23", "github", TENANT, "acme/other", true);

      Map<SourceUnit, LocalDate> latest =
          repository()
              .latestCollectedPeriodEnds(
                  TENANT,
                  Collector.GITHUB,
                  Set.of(
                      new SourceUnit("acme/widgets"),
                      new SourceUnit("acme/gadgets"),
                      new SourceUnit("acme/none")));

      assertThat(latest)
          .containsExactlyInAnyOrderEntriesOf(
              Map.of(
                  new SourceUnit("acme/widgets"), LocalDate.parse("2026-11-22"),
                  new SourceUnit("acme/gadgets"), LocalDate.parse("2026-11-21")));
    }

    void insertJob(
        String periodEnd, String collector, TenantId tenant, String unit, boolean collected) {
      Document doc =
          new Document("_id", UUID.randomUUID().toString())
              .append("tenantId", new ObjectId(tenant.value()))
              .append("collector", collector)
              .append("sourceUnit", unit)
              .append("periodStart", periodEnd)
              .append("periodEnd", periodEnd)
              .append("status", collected ? "COLLECTED" : "COLLECTION_FAILED");
      if (collected) {
        doc.append("collectedAt", java.util.Date.from(t1));
      }
      jobs().insertOne(doc);
    }
  }

  /** The documents have the shape opex-web-api's tenant configuration design defines. */
  @Nested
  class TenantSourceConfiguration {

    MongoCollection<Document> configs() {
      return db.getCollection(CollectionNames.TENANT_CONFIGURATIONS);
    }

    Document config(TenantId tenant, Object... repoKeys) {
      ObjectId id = new ObjectId(tenant.value());
      List<Document> items = new ArrayList<>();
      for (Object key : repoKeys) {
        items.add(new Document("key", key));
      }
      return new Document("_id", id)
          .append("tenantId", id)
          .append(
              "github",
              new Document("items", items).append("version", 1).append("futureField", true))
          .append("jira", new Document("items", List.of(new Document("key", "OPS"))));
    }

    // @spec PER-CFG-002, PER-CFG-003
    @Test
    void mapsGitHubReposToSourceUnitsAndIgnoresOtherSections() {
      configs().insertOne(config(TENANT, "Acme/Widgets", "acme/gadgets"));
      List<ConfiguredSourceUnit> units =
          new MongoSourceConfigRepository(holder).configuredSourceUnits();
      assertThat(units)
          .containsExactlyInAnyOrder(
              new ConfiguredSourceUnit(TENANT, Collector.GITHUB, new Repo("Acme", "Widgets")),
              new ConfiguredSourceUnit(TENANT, Collector.GITHUB, new Repo("acme", "gadgets")));
      assertThat(units)
          .extracting(u -> u.target().sourceUnit().key())
          .containsExactlyInAnyOrder("acme/widgets", "acme/gadgets");
    }

    // @spec PER-CFG-004
    @Test
    void skipsAnUnmappableEntryWithAWarningNamingTheTenant() {
      configs().insertOne(config(TENANT, "https://github.com/acme/widgets", 42, "acme/gadgets"));
      List<ConfiguredSourceUnit> units =
          new MongoSourceConfigRepository(holder).configuredSourceUnits();
      assertThat(units)
          .extracting(u -> u.target().sourceUnit().key())
          .containsExactly("acme/gadgets");
      assertThat(logs.at(Level.WARN)).hasSize(2);
      assertThat(logs.at(Level.WARN))
          .allMatch(
              e ->
                  e.getFormattedMessage().contains(TENANT.value())
                      || TENANT.value().equals(e.getMDCPropertyMap().get("tenantId")));
    }

    // @spec PER-CFG-001
    @Test
    void neverWritesTheConfiguration() {
      configs().insertOne(config(TENANT, "acme/widgets"));
      Document before = configs().find().first();
      new MongoSourceConfigRepository(holder).configuredSourceUnits();
      assertThat(configs().find().first()).isEqualTo(before);
      assertThat(db.listCollectionNames()).doesNotContain("tenants");
    }
  }
}
