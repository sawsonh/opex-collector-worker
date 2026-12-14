package com.sawsonh.opex.collector.wiring;

import com.sawsonh.opex.collector.application.execution.CollectionHandler;
import com.sawsonh.opex.collector.application.execution.RecordingCollectionHandler;
import com.sawsonh.opex.collector.application.port.in.FanOutUseCase;
import com.sawsonh.opex.collector.application.port.in.IngestHandler;
import com.sawsonh.opex.collector.application.port.out.JobExecutionRepository;
import com.sawsonh.opex.collector.application.port.out.WorkItemPublisher;
import com.sawsonh.opex.collector.application.usecase.FanOutService;
import com.sawsonh.opex.collector.application.usecase.GitHubIngestHandler;
import com.sawsonh.opex.collector.domain.model.Collector;
import com.sawsonh.opex.collector.infrastructure.github.GitHubGraphQlClient;
import com.sawsonh.opex.collector.infrastructure.inbound.InboundDispatcher;
import com.sawsonh.opex.collector.infrastructure.inbound.RetryPolicy;
import com.sawsonh.opex.collector.infrastructure.messaging.CollectorPayloadParser;
import com.sawsonh.opex.collector.infrastructure.messaging.GitHubPayloadParser;
import com.sawsonh.opex.collector.infrastructure.messaging.IngestMessageParser;
import com.sawsonh.opex.collector.infrastructure.persistence.mongodb.MongoClientHolder;
import com.sawsonh.opex.collector.infrastructure.persistence.mongodb.MongoDataStoreHealth;
import com.sawsonh.opex.collector.infrastructure.persistence.mongodb.MongoGitHubPullRequestRepository;
import com.sawsonh.opex.collector.infrastructure.persistence.mongodb.MongoJobExecutionRepository;
import com.sawsonh.opex.collector.infrastructure.persistence.mongodb.MongoSourceConfigRepository;
import com.sawsonh.opex.collector.infrastructure.secrets.SecretProvider;
import java.time.Clock;
import java.util.Map;
import java.util.UUID;

/** The host-neutral composition root. Building it does no I/O. */
// @spec CFG-WIR-001, CFG-WIR-002
public final class CoreWiring {

  private final Map<String, CollectorPayloadParser> payloadParsers;
  private final Map<Collector, IngestHandler> handlers;
  private final InboundDispatcher dispatcher;

  public CoreWiring(
      AppConfig config,
      SecretProvider secrets,
      String mongoSecretName,
      String githubTokenSecretName,
      WorkItemPublisher publisher,
      Clock clock) {
    MongoSettingsSupplier mongoSettings = new MongoSettingsSupplier(secrets, mongoSecretName);
    GitHubTokenSupplier githubToken = new GitHubTokenSupplier(secrets, githubTokenSecretName);
    MongoClientHolder mongo = new MongoClientHolder(mongoSettings);
    JobExecutionRepository jobExecutions = new MongoJobExecutionRepository(mongo);

    GitHubGraphQlClient github =
        new GitHubGraphQlClient(
            config.githubApiBaseUrl(), githubToken, wait -> Thread.sleep(wait.toMillis()));
    CollectionHandler githubIngest =
        new GitHubIngestHandler(github, new MongoGitHubPullRequestRepository(mongo), clock);

    // @spec CFG-WIR-003, JOB-REC-001
    payloadParsers = Map.of(Collector.GITHUB.value(), new GitHubPayloadParser());
    handlers =
        Map.of(
            Collector.GITHUB,
            new RecordingCollectionHandler(githubIngest, jobExecutions, publisher, clock));

    FanOutUseCase fanOut =
        new FanOutService(
            new MongoSourceConfigRepository(mongo),
            jobExecutions,
            publisher,
            clock,
            config.recoveryWindowDays(),
            UUID::randomUUID);
    dispatcher =
        new InboundDispatcher(
            new IngestMessageParser(payloadParsers, clock, config.recoveryWindowDays()),
            handlers,
            fanOut,
            githubToken,
            mongoSettings,
            new MongoDataStoreHealth(mongo),
            new RetryPolicy(
                config.retryBaseDelay(), config.retryMaxDelay(), config.retryMaxAttempts()));
  }

  public InboundDispatcher dispatcher() {
    return dispatcher;
  }

  Map<String, CollectorPayloadParser> payloadParsers() {
    return payloadParsers;
  }

  Map<Collector, IngestHandler> handlers() {
    return handlers;
  }
}
