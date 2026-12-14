package com.sawsonh.opex.collector.infrastructure.persistence.mongodb;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.mongodb.MongoClientSettings;
import com.mongodb.MongoCredential;
import com.mongodb.client.MongoClient;
import com.sawsonh.opex.collector.application.port.out.DataStoreUnavailableException;
import com.sawsonh.opex.collector.domain.model.CorrelationId;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** Holder and driver settings, without a running server. */
class MongoClientHolderTest {

  static final MongoConnectionSettings SETTINGS =
      new MongoConnectionSettings(
          "mongodb://localhost:1/other_db?tls=false", "collector", "pa55word", "opex_qa");

  // @spec PER-CON-001
  @Test
  void createsOneClientOnFirstUseEvenUnderConcurrentCalls() throws Exception {
    AtomicInteger reads = new AtomicInteger();
    MongoClientHolder holder =
        new MongoClientHolder(
            () -> {
              reads.incrementAndGet();
              return SETTINGS;
            });
    assertThat(reads).hasValue(0);

    ExecutorService pool = Executors.newFixedThreadPool(8);
    CountDownLatch start = new CountDownLatch(1);
    Set<MongoClient> clients = ConcurrentHashMap.newKeySet();
    try {
      List<Future<?>> calls =
          IntStream.range(0, 8)
              .<Future<?>>mapToObj(
                  i ->
                      pool.submit(
                          () -> {
                            start.await();
                            clients.add(holder.client());
                            return null;
                          }))
              .toList();
      start.countDown();
      for (Future<?> call : calls) {
        call.get(10, TimeUnit.SECONDS);
      }
    } finally {
      pool.shutdownNow();
    }
    assertThat(clients).hasSize(1);
    assertThat(reads).hasValue(1);
    holder.client().close();
  }

  // @spec PER-CON-002
  @Test
  void authenticatesWithTheUserAndPasswordAgainstAdmin() {
    MongoCredential credential = MongoClientHolder.clientSettings(SETTINGS).getCredential();
    assertThat(credential.getUserName()).isEqualTo("collector");
    assertThat(credential.getPassword()).containsExactly("pa55word".toCharArray());
    assertThat(credential.getSource()).isEqualTo("admin");
    assertThat(
            credential.getAuthenticationMechanism() == null
                || credential.getAuthenticationMechanism().getMechanismName().startsWith("SCRAM"))
        .isTrue();
  }

  // @spec PER-CON-003
  @Test
  void configuresTheDriverForOneWorkItemAtATime() {
    MongoClientSettings settings = MongoClientHolder.clientSettings(SETTINGS);
    assertThat(settings.getApplicationName()).isEqualTo("opex-collector-worker");
    assertThat(settings.getConnectionPoolSettings().getMaxSize()).isEqualTo(2);
    assertThat(settings.getConnectionPoolSettings().getMinSize()).isZero();
    assertThat(settings.getConnectionPoolSettings().getMaxConnectionIdleTime(TimeUnit.SECONDS))
        .isEqualTo(60);
    assertThat(settings.getClusterSettings().getServerSelectionTimeout(TimeUnit.SECONDS))
        .isEqualTo(5);
    assertThat(settings.getSocketSettings().getConnectTimeout(TimeUnit.SECONDS)).isEqualTo(5);
    assertThat(settings.getSocketSettings().getReadTimeout(TimeUnit.SECONDS)).isEqualTo(30);
    assertThat(settings.getRetryWrites()).isTrue();
    assertThat(settings.getRetryReads()).isTrue();
  }

  // @spec PER-CON-004
  @Test
  void bindsTheConfiguredDatabaseAndIgnoresTheUriDatabase() {
    MongoClientHolder holder = new MongoClientHolder(() -> SETTINGS);
    assertThat(holder.database().getName()).isEqualTo("opex_qa");
    holder.client().close();
  }

  // @spec PER-CON-005, PER-CFG-001
  @Test
  void namesTheCollectionsItUses() {
    assertThat(CollectionNames.RAW_GITHUB_PRS).isEqualTo("raw_github_prs");
    assertThat(CollectionNames.JOB_EXECUTIONS).isEqualTo("job_executions");
    assertThat(CollectionNames.TENANT_CONFIGURATIONS).isEqualTo("tenant_configurations");
  }

  // @spec PER-ERR-001, JOB-PORT-003
  @Test
  void anUnreachableStoreIsUnavailable() {
    MongoClientHolder holder = new MongoClientHolder(() -> SETTINGS);
    try {
      assertThatThrownBy(() -> new MongoDataStoreHealth(holder).checkHealth())
          .isInstanceOf(DataStoreUnavailableException.class);
      assertThatThrownBy(
              () ->
                  new MongoJobExecutionRepository(holder)
                      .recordCollected(new CorrelationId(new UUID(0, 1)), Instant.EPOCH))
          .isInstanceOf(DataStoreUnavailableException.class);
    } finally {
      holder.client().close();
    }
  }
}
