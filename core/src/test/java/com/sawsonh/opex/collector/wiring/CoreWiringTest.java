package com.sawsonh.opex.collector.wiring;

import static org.assertj.core.api.Assertions.assertThat;

import com.sawsonh.opex.collector.application.execution.RecordingCollectionHandler;
import com.sawsonh.opex.collector.application.port.out.WorkItemPublisher;
import com.sawsonh.opex.collector.domain.model.Collector;
import com.sawsonh.opex.collector.domain.model.WorkItem;
import com.sawsonh.opex.collector.infrastructure.secrets.SecretProvider;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CoreWiringTest {

  static final AppConfig CONFIG =
      new AppConfig(
          Profile.LOCAL,
          7,
          Duration.ofMinutes(1),
          Duration.ofMinutes(15),
          4,
          URI.create("https://api.github.com"));

  /** Fails on any call, proving that building the graph does no I/O. */
  static final SecretProvider NO_SECRETS =
      new SecretProvider() {
        @Override
        public String plaintext(String secretName) {
          throw new AssertionError("secret read while building");
        }

        @Override
        public Map<String, String> keyValues(String secretName) {
          throw new AssertionError("secret read while building");
        }
      };

  static final WorkItemPublisher NO_PUBLISHING =
      new WorkItemPublisher() {
        @Override
        public void publish(WorkItem item) {
          throw new AssertionError("published while building");
        }

        @Override
        public List<WorkItem> publishAll(List<? extends WorkItem> items) {
          throw new AssertionError("published while building");
        }
      };

  CoreWiring wiring() {
    return new CoreWiring(
        CONFIG,
        NO_SECRETS,
        "opex/local/shared/mongodb",
        "opex/local/github-token",
        NO_PUBLISHING,
        Clock.systemUTC());
  }

  // @spec CFG-WIR-001, CFG-WIR-002, INB-CID-004
  @Test
  void buildsTheDispatcherWithoutAnyIo() {
    CoreWiring wiring = wiring();
    assertThat(wiring.dispatcher()).isNotNull();
    assertThat(wiring.dispatcher()).isSameAs(wiring.dispatcher());
  }

  // @spec CFG-WIR-003
  @Test
  void registersAPayloadParserAndAHandlerForEveryCollector() {
    CoreWiring wiring = wiring();
    assertThat(wiring.payloadParsers().keySet())
        .containsExactlyInAnyOrderElementsOf(
            Arrays.stream(Collector.values()).map(Collector::value).toList());
    assertThat(wiring.handlers().keySet()).containsExactlyInAnyOrder(Collector.values());
  }

  // @spec JOB-REC-001
  @Test
  void wrapsEveryHandlerInTheRecorder() {
    assertThat(wiring().handlers().values()).allMatch(h -> h instanceof RecordingCollectionHandler);
  }
}
