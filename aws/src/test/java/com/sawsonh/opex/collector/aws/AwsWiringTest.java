package com.sawsonh.opex.collector.aws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sawsonh.opex.collector.wiring.ConfigurationException;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import software.amazon.awssdk.services.sqs.model.SqsException;

class AwsWiringTest {

  /** Stands in for every AWS endpoint and counts the requests it gets. */
  HttpServer endpoint;

  final AtomicInteger requests = new AtomicInteger();
  final AtomicReference<String> authorization = new AtomicReference<>();

  @BeforeEach
  void startEndpoint() throws Exception {
    endpoint = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    endpoint.createContext(
        "/",
        exchange -> {
          requests.incrementAndGet();
          authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
          exchange.sendResponseHeaders(500, -1);
          exchange.close();
        });
    endpoint.start();
  }

  @AfterEach
  void stopEndpoint() {
    endpoint.stop(0);
  }

  Map<String, String> env() {
    Map<String, String> env = new HashMap<>();
    env.put("OPEX_PROFILE", "LOCAL");
    env.put("OPEX_COLLECTOR_QUEUE_URL", "http://127.0.0.1:4566/000000000000/collector");
    env.put("OPEX_COLLECTOR_DLQ_URL", "http://127.0.0.1:4566/000000000000/collector-dlq");
    env.put("OPEX_AGGREGATOR_QUEUE_URL", "http://127.0.0.1:4566/000000000000/aggregator");
    env.put("OPEX_MONGODB_SECRET_NAME", "opex/local/shared/mongodb");
    env.put("OPEX_GITHUB_TOKEN_SECRET_NAME", "opex/local/github-token");
    return env;
  }

  Function<String, InputStream> hostConfig() {
    String yaml =
        "endpointOverride: http://127.0.0.1:"
            + endpoint.getAddress().getPort()
            + "\nregion: us-east-1\n";
    return name ->
        name.equals("config/aws-local.yaml")
            ? new ByteArrayInputStream(yaml.getBytes(StandardCharsets.UTF_8))
            : null;
  }

  // @spec AWS-WIR-002
  @ParameterizedTest
  @ValueSource(
      strings = {
        "OPEX_COLLECTOR_QUEUE_URL",
        "OPEX_COLLECTOR_DLQ_URL",
        "OPEX_AGGREGATOR_QUEUE_URL",
        "OPEX_MONGODB_SECRET_NAME",
        "OPEX_GITHUB_TOKEN_SECRET_NAME"
      })
  void stopsStartUpNamingAMissingOrBlankVariable(String variable) {
    Map<String, String> missing = env();
    missing.remove(variable);
    assertThatThrownBy(() -> new AwsWiring(missing, hostConfig()))
        .isInstanceOf(ConfigurationException.class)
        .hasMessageContaining(variable);

    Map<String, String> blank = env();
    blank.put(variable, " ");
    assertThatThrownBy(() -> new AwsWiring(blank, hostConfig()))
        .isInstanceOf(ConfigurationException.class)
        .hasMessageContaining(variable);
  }

  // @spec AWS-WIR-002
  @Test
  void stopsStartUpWithoutAProfile() {
    Map<String, String> env = env();
    env.remove("OPEX_PROFILE");
    assertThatThrownBy(() -> new AwsWiring(env, hostConfig()))
        .isInstanceOf(ConfigurationException.class)
        .hasMessageContaining("OPEX_PROFILE");
  }

  // @spec AWS-WIR-001, AWS-SNAP-001
  @Test
  void buildsTheGraphOnceWithoutAnyAwsCall() {
    AwsWiring wiring = new AwsWiring(env(), hostConfig());
    assertThat(wiring.dispatcher()).isNotNull().isSameAs(wiring.dispatcher());
    assertThat(wiring.deadLetters()).isNotNull().isSameAs(wiring.deadLetters());
    assertThat(wiring.leases()).isNotNull();
    assertThat(wiring.leases().apply("rh-1")).isNotNull();
    assertThat(requests).hasValue(0);
  }

  // @spec AWS-WIR-004
  @Test
  void clientsUseTheHostConfigAndTheDefaultCredentials() {
    System.setProperty("aws.accessKeyId", "test-key-id");
    System.setProperty("aws.secretAccessKey", "test");
    try {
      AwsWiring wiring = new AwsWiring(env(), hostConfig());
      assertThatThrownBy(() -> wiring.leases().apply("rh-1").setRetryDelay(Duration.ZERO))
          .isInstanceOf(SqsException.class);
    } finally {
      System.clearProperty("aws.accessKeyId");
      System.clearProperty("aws.secretAccessKey");
    }
    assertThat(requests.get()).isPositive();
    assertThat(authorization.get()).contains("Credential=test-key-id/").contains("/us-east-1/sqs/");
  }
}
