package com.sawsonh.opex.collector.infrastructure.persistence.mongodb;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.mongodb.MongoWriteException;
import com.mongodb.ServerAddress;
import com.mongodb.WriteError;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.FindOneAndUpdateOptions;
import com.mongodb.client.model.InsertManyOptions;
import com.sawsonh.opex.collector.application.port.out.JobExecutionIdentity;
import com.sawsonh.opex.collector.domain.model.Collector;
import com.sawsonh.opex.collector.domain.model.CorrelationId;
import com.sawsonh.opex.collector.domain.model.Period;
import com.sawsonh.opex.collector.domain.model.PullRequest;
import com.sawsonh.opex.collector.domain.model.SourceUnit;
import com.sawsonh.opex.collector.domain.model.TenantId;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.bson.BsonDocument;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

/** How the repositories write, with the driver mocked; what's stored is MongoPersistenceIT's. */
class MongoWritesTest {

  static final TenantId TENANT = new TenantId("6b0480d6e2f81b78584bc4d6");
  static final SourceUnit REPO = new SourceUnit("acme/widgets");
  static final Period DAY = new Period(LocalDate.of(2026, 11, 22), LocalDate.of(2026, 11, 22));
  static final Instant NOW = Instant.parse("2026-11-23T01:00:00Z");
  static final CorrelationId ID = new CorrelationId(new UUID(1, 2));
  static final Bson BY_ID = Filters.eq("_id", ID.toString());

  final MongoClientHolder holder = mock(MongoClientHolder.class);

  @SuppressWarnings("unchecked")
  final MongoCollection<Document> collection = mock(MongoCollection.class);

  @BeforeEach
  void connect() {
    MongoDatabase database = mock(MongoDatabase.class);
    when(holder.database()).thenReturn(database);
    when(database.getCollection(any())).thenReturn(collection);
  }

  // @spec PER-RNG-004
  @Test
  void aFailedInsertFailsTheRangeReplacement() {
    when(collection.insertMany(anyList(), any(InsertManyOptions.class)))
        .thenThrow(
            new MongoWriteException(
                new WriteError(121, "rejected", new BsonDocument()),
                new ServerAddress(),
                Set.of()));
    PullRequest pr = MongoPersistenceIT.fixturePr();

    assertThatThrownBy(
            () ->
                new MongoGitHubPullRequestRepository(holder)
                    .replaceRange(TENANT, REPO, DAY, List.of(pr)))
        .isInstanceOf(RuntimeException.class);

    InOrder order = inOrder(collection);
    order.verify(collection).deleteMany(any(Bson.class));
    order.verify(collection).insertMany(anyList(), any(InsertManyOptions.class));
  }

  // @spec PER-JE-001
  @Test
  void startsAJobExecutionWithOneUpdatePipelineById() {
    when(collection.findOneAndUpdate(
            any(Bson.class), anyList(), any(FindOneAndUpdateOptions.class)))
        .thenReturn(new Document());
    new MongoJobExecutionRepository(holder)
        .recordCollecting(new JobExecutionIdentity(ID, TENANT, Collector.GITHUB, REPO, DAY), NOW);
    verify(collection).findOneAndUpdate(eq(BY_ID), anyList(), any(FindOneAndUpdateOptions.class));
    verifyNoMoreInteractions(collection);
  }

  // @spec PER-JE-001
  @Test
  void recordsEachLaterChangeWithOneUpdatePipelineById() {
    MongoJobExecutionRepository repository = new MongoJobExecutionRepository(holder);
    List<Runnable> changes =
        List.of(
            () -> repository.recordCollected(ID, NOW),
            () -> repository.recordCollectionFailed(ID, NOW),
            () -> repository.recordCollectionRejected(ID, NOW));
    for (Runnable change : changes) {
      clearInvocations(collection);
      change.run();
      verify(collection).updateOne(eq(BY_ID), anyList());
      verifyNoMoreInteractions(collection);
    }
  }
}
