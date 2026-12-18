package com.sawsonh.opex.collector.aws;

import com.sawsonh.opex.collector.aws.messaging.DeadLetterSender;
import com.sawsonh.opex.collector.aws.messaging.SqsDeadLetterSender;
import com.sawsonh.opex.collector.aws.messaging.SqsWorkItemLease;
import com.sawsonh.opex.collector.aws.messaging.SqsWorkItemPublisher;
import com.sawsonh.opex.collector.aws.secrets.AwsSecretsManagerSecretProvider;
import com.sawsonh.opex.collector.infrastructure.inbound.InboundDispatcher;
import com.sawsonh.opex.collector.infrastructure.inbound.WorkItemLease;
import com.sawsonh.opex.collector.infrastructure.messaging.WorkItemWriter;
import com.sawsonh.opex.collector.infrastructure.secrets.CachingSecretProvider;
import com.sawsonh.opex.collector.wiring.AppConfig;
import com.sawsonh.opex.collector.wiring.ConfigurationException;
import com.sawsonh.opex.collector.wiring.CoreWiring;
import java.io.InputStream;
import java.time.Clock;
import java.util.Map;
import java.util.function.Function;
import software.amazon.awssdk.awscore.client.builder.AwsClientBuilder;
import software.amazon.awssdk.awscore.client.builder.AwsSyncClientBuilder;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.services.secretsmanager.SecretsManagerClient;
import software.amazon.awssdk.services.sqs.SqsClient;

/** The AWS host's composition root. Building it makes no AWS call and reads no secret. */
// @spec AWS-WIR-001, AWS-SNAP-001
public final class AwsWiring {

  private final InboundDispatcher dispatcher;
  private final DeadLetterSender deadLetters;
  private final Function<String, WorkItemLease> leases;

  /** Builds from {@code System.getenv()} and the classpath's config files. */
  public static AwsWiring fromEnvironment() {
    return new AwsWiring(System.getenv(), AwsWiring.class.getClassLoader()::getResourceAsStream);
  }

  AwsWiring(Map<String, String> env, Function<String, InputStream> resources) {
    AppConfig config = AppConfig.load(env);
    String collectorQueueUrl = required(env, "OPEX_COLLECTOR_QUEUE_URL");
    String deadLetterQueueUrl = required(env, "OPEX_COLLECTOR_DLQ_URL");
    String aggregatorQueueUrl = required(env, "OPEX_AGGREGATOR_QUEUE_URL");
    String mongoSecretName = required(env, "OPEX_MONGODB_SECRET_NAME");
    String githubTokenSecretName = required(env, "OPEX_GITHUB_TOKEN_SECRET_NAME");
    AwsHostConfig host = AwsHostConfig.load(config.profile(), resources);

    SqsClient sqs = client(SqsClient.builder(), host);
    SecretsManagerClient secretsManager = client(SecretsManagerClient.builder(), host);

    dispatcher =
        new CoreWiring(
                config,
                new CachingSecretProvider(new AwsSecretsManagerSecretProvider(secretsManager)),
                mongoSecretName,
                githubTokenSecretName,
                new SqsWorkItemPublisher(
                    sqs, new WorkItemWriter(), collectorQueueUrl, aggregatorQueueUrl),
                Clock.systemUTC())
            .dispatcher();
    deadLetters = new SqsDeadLetterSender(sqs, deadLetterQueueUrl);
    leases = receiptHandle -> new SqsWorkItemLease(sqs, collectorQueueUrl, receiptHandle);
  }

  public InboundDispatcher dispatcher() {
    return dispatcher;
  }

  public DeadLetterSender deadLetters() {
    return deadLetters;
  }

  /** A lease for a received message, from its receipt handle. */
  public Function<String, WorkItemLease> leases() {
    return leases;
  }

  /** An SQS client built as the graph's is, for {@link LocalPoller}. Makes no AWS call. */
  static SqsClient sqsClient(Map<String, String> env, Function<String, InputStream> resources) {
    return client(
        SqsClient.builder(), AwsHostConfig.load(AppConfig.load(env).profile(), resources));
  }

  // @spec AWS-WIR-002
  static String required(Map<String, String> env, String name) {
    String value = env.get(name);
    if (value == null || value.isBlank()) {
      throw new ConfigurationException(name + " is missing or blank", null);
    }
    return value;
  }

  /** Credentials come from the SDK's default provider, which resolves them on each request. */
  // @spec AWS-WIR-004
  private static <B extends AwsClientBuilder<B, C> & AwsSyncClientBuilder<B, C>, C> C client(
      B builder, AwsHostConfig host) {
    builder.httpClientBuilder(UrlConnectionHttpClient.builder());
    if (host.endpointOverride() != null) {
      builder.endpointOverride(host.endpointOverride());
    }
    if (host.region() != null) {
      builder.region(host.region());
    }
    return builder.build();
  }
}
