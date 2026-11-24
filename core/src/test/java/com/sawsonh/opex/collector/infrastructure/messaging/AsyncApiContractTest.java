package com.sawsonh.opex.collector.infrastructure.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.ValidationMessage;
import com.sawsonh.opex.collector.application.port.in.IngestCommand;
import com.sawsonh.opex.collector.application.port.in.RejectionCategory;
import com.sawsonh.opex.collector.domain.model.AggregateWorkItem;
import com.sawsonh.opex.collector.domain.model.Collector;
import com.sawsonh.opex.collector.domain.model.CorrelationId;
import com.sawsonh.opex.collector.domain.model.IngestWorkItem;
import com.sawsonh.opex.collector.domain.model.Period;
import com.sawsonh.opex.collector.domain.model.Repo;
import com.sawsonh.opex.collector.domain.model.TenantId;
import com.sawsonh.opex.collector.domain.model.WorkItem;
import com.sawsonh.opex.collector.infrastructure.messaging.dto.GitHubIngestPayload;
import com.sawsonh.opex.collector.infrastructure.messaging.dto.IngestEnvelope;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/** Keeps {@code asyncapi.yaml} and the message code in sync. */
class AsyncApiContractTest {

  static final ObjectMapper JSON = new ObjectMapper();
  static JsonNode doc;

  @BeforeAll
  static void loadContract() throws IOException {
    doc = new YAMLMapper().readTree(Path.of(System.getProperty("opex.asyncapi")).toFile());
  }

  static Set<String> fieldNames(JsonNode node) {
    Set<String> names = new TreeSet<>();
    node.fieldNames().forEachRemaining(names::add);
    return names;
  }

  static JsonNode resolve(JsonNode node) {
    JsonNode ref = node.get("$ref");
    if (ref == null) {
      return node;
    }
    JsonNode target = doc;
    for (String part : ref.asText().substring(2).split("/")) {
      target = target.get(part);
    }
    return resolve(target);
  }

  static JsonNode message(String name) {
    return resolve(doc.at("/components/messages/" + name));
  }

  static JsonNode payloadSchema(String message) {
    return resolve(message(message).get("payload"));
  }

  static IngestMessageParser parserWithToday(LocalDate today) {
    Clock clock = Clock.fixed(today.atStartOfDay(ZoneOffset.UTC).toInstant(), ZoneOffset.UTC);
    return new IngestMessageParser(Map.of("github", new GitHubPayloadParser()), clock, 7);
  }

  static ParseResult<IngestCommand> parse(IngestMessageParser parser, String body) {
    ParseResult<IngestEnvelope> envelope = parser.readEnvelope(body);
    if (envelope instanceof ParseResult.Rejected<IngestEnvelope> rejected) {
      return new ParseResult.Rejected<>(rejected.rejection());
    }
    return parser.toCommand(((ParseResult.Parsed<IngestEnvelope>) envelope).value());
  }

  @Nested
  class Document {

    // @spec MSG-DOC-001
    @Test
    void isAnAsyncApi3Document() {
      assertThat(doc.path("asyncapi").asText()).startsWith("3.0");
    }

    // @spec MSG-DOC-002
    @Test
    void hasTheTwoChannelsWithNoFixedAddress() {
      JsonNode channels = doc.path("channels");
      assertThat(fieldNames(channels)).containsExactly("aggregateWorkItems", "ingestWorkItems");
      for (String channel : List.of("ingestWorkItems", "aggregateWorkItems")) {
        JsonNode address = channels.path(channel).path("address");
        assertThat(address.isMissingNode() || address.isNull()).as(channel).isTrue();
      }
      assertThat(fieldNames(channels.path("ingestWorkItems").path("messages")))
          .containsExactly("IngestWorkItem");
      assertThat(fieldNames(channels.path("aggregateWorkItems").path("messages")))
          .containsExactly("AggregateWorkItem");
    }

    // @spec MSG-DOC-003
    @Test
    void hasTheThreeOperations() {
      JsonNode operations = doc.path("operations");
      assertThat(fieldNames(operations))
          .containsExactly("receiveIngestWorkItem", "sendAggregateWorkItem", "sendIngestWorkItem");
      assertOperation(operations, "receiveIngestWorkItem", "receive", "ingestWorkItems");
      assertOperation(operations, "sendIngestWorkItem", "send", "ingestWorkItems");
      assertOperation(operations, "sendAggregateWorkItem", "send", "aggregateWorkItems");
    }

    void assertOperation(JsonNode operations, String name, String action, String channel) {
      JsonNode operation = operations.path(name);
      assertThat(operation.path("action").asText()).as(name).isEqualTo(action);
      assertThat(operation.path("channel").path("$ref").asText())
          .as(name)
          .isEqualTo("#/channels/" + channel);
    }

    // @spec MSG-DOC-004
    @Test
    void describesSqsOnlyAsABinding() {
      for (String channel : List.of("ingestWorkItems", "aggregateWorkItems")) {
        JsonNode sqs = doc.path("channels").path(channel).path("bindings").path("sqs");
        assertThat(sqs.isMissingNode()).as(channel).isFalse();
        assertThat(sqs.path("queue").path("fifoQueue").asBoolean(true)).as(channel).isFalse();
        assertThat(sqs.path("queue").path("redrivePolicy").path("maxReceiveCount").asInt())
            .as(channel)
            .isEqualTo(4);
        assertThat(sqs.path("deadLetterQueue").isMissingNode()).as(channel).isFalse();
      }
    }

    // @spec MSG-DOC-005
    @Test
    void linksEachCollectorToItsPayloadSchema() {
      JsonNode collector = payloadSchema("IngestWorkItem").path("properties").path("collector");
      JsonNode links = collector.path("x-payload-schema");
      for (Collector value : Collector.values()) {
        String ref = links.path(value.value()).asText();
        assertThat(ref).as(value.value()).startsWith("#/components/schemas/");
        assertThat(resolve(JSON.createObjectNode().put("$ref", ref)).isMissingNode()).isFalse();
      }
      assertThat(links.path("github").asText())
          .isEqualTo("#/components/schemas/GitHubIngestPayload");
    }

    // @spec MSG-DOC-006
    @Test
    void hasAGitHubExampleForEachMessage() {
      for (String name : List.of("IngestWorkItem", "AggregateWorkItem")) {
        List<JsonNode> payloads = examplePayloads(name);
        assertThat(payloads).as(name).isNotEmpty();
        assertThat(payloads).as(name).anyMatch(p -> "github".equals(p.path("collector").asText()));
      }
    }

    // @spec MSG-DOC-007
    @Test
    void carriesASemanticVersion() {
      assertThat(doc.path("info").path("version").asText()).matches("\\d+\\.\\d+\\.\\d+");
    }

    // @spec MSG-DOC-008
    @Test
    void marksTheAggregateChannelAsCopiedFromTheAggregator() {
      JsonNode copied = doc.path("channels").path("aggregateWorkItems").path("x-copied-from");
      assertThat(copied.path("repo").asText()).isEqualTo("opex-aggregator-worker");
      assertThat(copied.path("version").asText()).matches("\\d+\\.\\d+\\.\\d+");
    }
  }

  static List<JsonNode> examplePayloads(String message) {
    List<JsonNode> payloads = new ArrayList<>();
    message(message).path("examples").forEach(example -> payloads.add(example.path("payload")));
    return payloads;
  }

  @Nested
  class Sync {

    // @spec MSG-SYNC-001
    @Test
    void envelopeRecordMatchesTheSchema() {
      JsonNode schema = payloadSchema("IngestWorkItem");
      Set<String> components =
          Arrays.stream(IngestEnvelope.class.getRecordComponents())
              .map(c -> c.getName())
              .collect(Collectors.toCollection(TreeSet::new));
      assertThat(fieldNames(schema.path("properties"))).isEqualTo(components);

      Set<String> required = new TreeSet<>();
      schema.path("required").forEach(r -> required.add(r.asText()));
      assertThat(required)
          .containsExactlyInAnyOrder(
              "tenantId", "collector", "jobType", "payloadString", "periodStart", "periodEnd");

      Set<String> collectors = new TreeSet<>();
      schema
          .path("properties")
          .path("collector")
          .path("enum")
          .forEach(e -> collectors.add(e.asText()));
      assertThat(collectors)
          .isEqualTo(
              Arrays.stream(Collector.values())
                  .map(Collector::value)
                  .collect(Collectors.toCollection(TreeSet::new)));

      assertThat(schema.at("/properties/jobType/const").asText()).isEqualTo("ingest");
      assertThat(schema.at("/properties/tenantId/pattern").asText()).isNotEmpty();
      assertThat(schema.at("/properties/correlationId/format").asText()).isEqualTo("uuid");
      assertThat(schema.at("/properties/periodStart/format").asText()).isEqualTo("date");
      assertThat(schema.at("/properties/periodEnd/format").asText()).isEqualTo("date");
    }

    // @spec MSG-SYNC-001
    @Test
    void gitHubPayloadRecordMatchesTheSchema() {
      JsonNode schema = doc.at("/components/schemas/GitHubIngestPayload");
      Set<String> components =
          Arrays.stream(GitHubIngestPayload.class.getRecordComponents())
              .map(c -> c.getName())
              .collect(Collectors.toCollection(TreeSet::new));
      assertThat(fieldNames(schema.path("properties"))).isEqualTo(components);
      assertThat(schema.path("required").toString()).isEqualTo("[\"repoUrl\"]");
      assertThat(schema.at("/properties/repoUrl/format").asText()).isEqualTo("uri");
    }

    // @spec MSG-SYNC-002
    @Test
    void everyIngestExampleParsesToACommand() {
      for (JsonNode example : examplePayloads("IngestWorkItem")) {
        LocalDate today = LocalDate.parse(example.path("periodEnd").asText()).plusDays(1);
        assertThat(parse(parserWithToday(today), example.toString()))
            .as(example.toString())
            .isInstanceOf(ParseResult.Parsed.class);
      }
    }

    // @spec MSG-SYNC-003
    @Test
    void everyMappingCategoryHasAFixtureThatProducesIt() throws IOException, URISyntaxException {
      Path dir = Path.of(getClass().getResource("/fixtures/messaging/rejected").toURI());
      IngestMessageParser parser = parserWithToday(LocalDate.parse("2026-11-24"));
      Set<RejectionCategory> produced = EnumSet.noneOf(RejectionCategory.class);
      try (Stream<Path> files = Files.list(dir)) {
        for (Path file : files.sorted().toList()) {
          String name = file.getFileName().toString();
          RejectionCategory expected =
              RejectionCategory.valueOf(name.substring(0, name.indexOf("--")));
          ParseResult<IngestCommand> result = parse(parser, Files.readString(file));
          assertThat(result).as(name).isInstanceOf(ParseResult.Rejected.class);
          assertThat(((ParseResult.Rejected<IngestCommand>) result).rejection().category())
              .as(name)
              .isEqualTo(expected);
          produced.add(expected);
        }
      }
      assertThat(produced)
          .containsExactlyInAnyOrder(
              RejectionCategory.ENVELOPE_UNPARSEABLE,
              RejectionCategory.INVALID_TENANT,
              RejectionCategory.WRONG_JOB_TYPE,
              RejectionCategory.UNKNOWN_COLLECTOR,
              RejectionCategory.INVALID_PERIOD,
              RejectionCategory.INVALID_PAYLOAD);
    }

    // @spec MSG-SYNC-004
    @Test
    void writtenBodiesValidateAgainstTheirSchemas() throws IOException {
      WorkItemWriter writer = new WorkItemWriter();
      TenantId tenant = new TenantId("6b0480d6e2f81b78584bc4d6");
      Period period = new Period(LocalDate.parse("2026-11-23"), LocalDate.parse("2026-11-23"));
      CorrelationId correlation =
          new CorrelationId(UUID.fromString("5f1d2c7e-3a9b-4e8f-9c61-2b7d0e4a8f13"));
      Map<String, WorkItem> items =
          Map.of(
              "IngestWorkItem",
              new IngestWorkItem(
                  tenant, Collector.GITHUB, period, new Repo("acme", "widgets"), correlation),
              "AggregateWorkItem",
              new AggregateWorkItem(
                  tenant, Collector.GITHUB, period, new Repo("Acme", "Widgets"), correlation));
      for (Map.Entry<String, WorkItem> entry : items.entrySet()) {
        JsonNode body = JSON.readTree(writer.write(entry.getValue()));
        JsonNode envelopeSchema = message(entry.getKey()).get("payload");
        assertThat(validate(envelopeSchema, body)).as(entry.getKey()).isEmpty();

        String payloadRef =
            resolve(envelopeSchema).at("/properties/collector/x-payload-schema/github").asText();
        JsonNode payload = JSON.readTree(body.path("payloadString").asText());
        assertThat(validate(JSON.createObjectNode().put("$ref", payloadRef), payload))
            .as(entry.getKey() + " payload")
            .isEmpty();
      }
    }

    // @spec MSG-SYNC-005
    @Test
    void aWrittenIngestWorkItemParsesBackToAnEqualCommand() {
      IngestWorkItem item =
          new IngestWorkItem(
              new TenantId("6b0480d6e2f81b78584bc4d6"),
              Collector.GITHUB,
              new Period(LocalDate.parse("2026-11-17"), LocalDate.parse("2026-11-23")),
              new Repo("Acme", "Widgets"),
              new CorrelationId(UUID.fromString("5f1d2c7e-3a9b-4e8f-9c61-2b7d0e4a8f13")));
      ParseResult<IngestCommand> result =
          parse(parserWithToday(LocalDate.parse("2026-11-24")), new WorkItemWriter().write(item));
      assertThat(result)
          .isEqualTo(
              new ParseResult.Parsed<>(
                  new IngestCommand(
                      item.tenant(), item.collector(), item.period(), item.target())));
    }
  }

  /** Validates {@code instance} against {@code schema}, resolving refs within the document. */
  static Set<ValidationMessage> validate(JsonNode schema, JsonNode instance) {
    ObjectNode rooted = schema.deepCopy();
    rooted.set("components", doc.path("components"));
    JsonSchema compiled =
        JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V7).getSchema(rooted);
    return compiled.validate(instance);
  }
}
