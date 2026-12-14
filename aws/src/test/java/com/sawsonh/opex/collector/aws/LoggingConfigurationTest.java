package com.sawsonh.opex.collector.aws;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.joran.JoranConfigurator;
import ch.qos.logback.classic.util.ContextInitializer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

/** Loads the host's real {@code logback.xml} and reads what it writes to stdout. */
class LoggingConfigurationTest {

  final ObjectMapper json = new ObjectMapper();
  final ByteArrayOutputStream stdout = new ByteArrayOutputStream();
  PrintStream originalOut;
  LoggerContext context;

  @BeforeEach
  void configureFromTheHostFile() throws Exception {
    URL file = getClass().getResource("/logback.xml");
    assertThat(file).as("aws/src/main/resources/logback.xml").isNotNull();
    originalOut = System.out;
    System.setOut(new PrintStream(stdout, true, StandardCharsets.UTF_8));
    context = (LoggerContext) LoggerFactory.getILoggerFactory();
    context.reset();
    JoranConfigurator configurator = new JoranConfigurator();
    configurator.setContext(context);
    configurator.doConfigure(file);
  }

  @AfterEach
  void restore() throws Exception {
    MDC.clear();
    System.setOut(originalOut);
    if (context != null) {
      context.reset();
      new ContextInitializer(context).autoConfig();
    }
  }

  List<JsonNode> lines() throws Exception {
    List<JsonNode> lines = new ArrayList<>();
    for (String line : stdout.toString(StandardCharsets.UTF_8).split("\n")) {
      if (!line.isBlank()) {
        lines.add(json.readTree(line));
      }
    }
    return lines;
  }

  // @spec AWS-LOG-001
  @Test
  void writesOneJsonObjectPerLineWithTheMdc() throws Exception {
    Logger log = LoggerFactory.getLogger("com.sawsonh.opex.collector.Example");
    MDC.put("tenantId", "6b0480d6e2f81b78584bc4d6");
    MDC.put("correlationId", "5f1d2c7e-3a9b-4e8f-9c61-2b7d0e4a8f13");
    MDC.put("messageId", "m-1");
    log.info("first line");
    log.warn("second line", new IllegalStateException("boom"));

    List<JsonNode> lines = lines();
    assertThat(lines).hasSize(2);
    JsonNode first = lines.get(0);
    assertThat(first.path("@timestamp").asText()).endsWith("Z");
    assertThat(first.path("level").asText()).isEqualTo("INFO");
    assertThat(first.path("logger_name").asText()).isEqualTo("com.sawsonh.opex.collector.Example");
    assertThat(first.path("message").asText()).isEqualTo("first line");
    assertThat(first.path("tenantId").asText()).isEqualTo("6b0480d6e2f81b78584bc4d6");
    assertThat(first.path("correlationId").asText())
        .isEqualTo("5f1d2c7e-3a9b-4e8f-9c61-2b7d0e4a8f13");
    assertThat(first.path("messageId").asText()).isEqualTo("m-1");
    assertThat(lines.get(1).path("stack_trace").asText()).contains("boom");
  }

  // @spec AWS-LOG-001
  @Test
  void setsTheLevels() {
    assertThat(context.getLogger(Logger.ROOT_LOGGER_NAME).getLevel()).isEqualTo(Level.INFO);
    assertThat(context.getLogger("software.amazon.awssdk").getLevel()).isEqualTo(Level.WARN);
    assertThat(context.getLogger("org.mongodb.driver").getLevel()).isEqualTo(Level.WARN);
  }
}
