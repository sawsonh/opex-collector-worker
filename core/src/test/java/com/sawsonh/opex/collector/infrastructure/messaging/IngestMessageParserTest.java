package com.sawsonh.opex.collector.infrastructure.messaging;

import static com.sawsonh.opex.collector.application.port.in.RejectionCategory.ENVELOPE_UNPARSEABLE;
import static com.sawsonh.opex.collector.application.port.in.RejectionCategory.INVALID_PAYLOAD;
import static com.sawsonh.opex.collector.application.port.in.RejectionCategory.INVALID_PERIOD;
import static com.sawsonh.opex.collector.application.port.in.RejectionCategory.INVALID_TENANT;
import static com.sawsonh.opex.collector.application.port.in.RejectionCategory.UNKNOWN_COLLECTOR;
import static com.sawsonh.opex.collector.application.port.in.RejectionCategory.WRONG_JOB_TYPE;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sawsonh.opex.collector.application.port.in.IngestCommand;
import com.sawsonh.opex.collector.application.port.in.RejectionCategory;
import com.sawsonh.opex.collector.domain.model.Collector;
import com.sawsonh.opex.collector.domain.model.Period;
import com.sawsonh.opex.collector.domain.model.Repo;
import com.sawsonh.opex.collector.domain.model.TenantId;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class IngestMessageParserTest {

  /** Today is 2026-11-24 (UTC), so yesterday is 2026-11-23. */
  static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-24T10:00:00Z"), ZoneOffset.UTC);

  static final ObjectMapper JSON = new ObjectMapper();

  final IngestMessageParser parser =
      new IngestMessageParser(Map.of("github", new GitHubPayloadParser()), CLOCK, 7);

  static ObjectNode validEnvelope() {
    ObjectNode node = JSON.createObjectNode();
    node.put("tenantId", "6b0480d6e2f81b78584bc4d6");
    node.put("correlationId", "5f1d2c7e-3a9b-4e8f-9c61-2b7d0e4a8f13");
    node.put("collector", "github");
    node.put("jobType", "ingest");
    node.put("payloadString", "{\"repoUrl\": \"https://github.com/Acme/Widgets\"}");
    node.put("periodStart", "2026-11-23");
    node.put("periodEnd", "2026-11-23");
    return node;
  }

  static String body(Consumer<ObjectNode> change) {
    ObjectNode node = validEnvelope();
    change.accept(node);
    return node.toString();
  }

  ParseResult<IngestCommand> parse(String body) {
    ParseResult<IngestEnvelope> envelope = parser.readEnvelope(body);
    if (envelope instanceof ParseResult.Rejected<IngestEnvelope> rejected) {
      return new ParseResult.Rejected<>(rejected.rejection());
    }
    return parser.toCommand(((ParseResult.Parsed<IngestEnvelope>) envelope).value());
  }

  static Rejection rejection(ParseResult<?> result) {
    assertThat(result).isInstanceOf(ParseResult.Rejected.class);
    return ((ParseResult.Rejected<?>) result).rejection();
  }

  static IngestCommand command(ParseResult<IngestCommand> result) {
    assertThat(result).isInstanceOf(ParseResult.Parsed.class);
    return ((ParseResult.Parsed<IngestCommand>) result).value();
  }

  void assertRejected(String body, RejectionCategory category) {
    assertThat(rejection(parse(body)).category()).isEqualTo(category);
  }

  @Nested
  class ReadingTheEnvelope {

    // @spec MSG-ENV-001
    @ParameterizedTest
    @ValueSource(strings = {"", "not json", "[]", "42", "\"text\"", "null", "{\"tenantId\": "})
    void rejectsABodyThatIsNotAJsonObject(String body) {
      assertThat(rejection(parser.readEnvelope(body)).category()).isEqualTo(ENVELOPE_UNPARSEABLE);
    }

    // @spec MSG-ENV-002
    @Test
    void rejectsARepeatedKey() {
      String body =
          validEnvelope().toString().replace("{", "{\"tenantId\": \"6b0480d6e2f81b78584bc4d6\",");
      assertThat(rejection(parser.readEnvelope(body)).category()).isEqualTo(ENVELOPE_UNPARSEABLE);
    }

    // @spec MSG-ENV-003
    @Test
    void exposesTheRawTenantAndCorrelationIdsBeforeValidation() {
      String body =
          body(
              n -> {
                n.put("tenantId", "6B0480D6E2F81B78584BC4D6");
                n.put("correlationId", "not-a-uuid");
                n.put("jobType", "aggregate");
              });
      IngestEnvelope envelope =
          ((ParseResult.Parsed<IngestEnvelope>) parser.readEnvelope(body)).value();
      assertThat(envelope.rawTenantId()).contains("6B0480D6E2F81B78584BC4D6");
      assertThat(envelope.rawCorrelationId()).contains("not-a-uuid");
    }
  }

  @Nested
  class Validation {

    // @spec MSG-ENV-018
    @Test
    void mapsAValidEnvelopeToACommandOfDomainTypes() {
      IngestCommand command = command(parse(validEnvelope().toString()));
      assertThat(command.tenant()).isEqualTo(new TenantId("6b0480d6e2f81b78584bc4d6"));
      assertThat(command.collector()).isEqualTo(Collector.GITHUB);
      assertThat(command.period())
          .isEqualTo(new Period(LocalDate.parse("2026-11-23"), LocalDate.parse("2026-11-23")));
      assertThat(command.target()).isEqualTo(new Repo("Acme", "Widgets"));
    }

    // @spec MSG-ENV-004
    @Test
    void ignoresUnknownFieldsInTheEnvelopeAndThePayload() {
      String body =
          body(
              n -> {
                n.put("priority", "high");
                n.put(
                    "payloadString",
                    "{\"repoUrl\": \"https://github.com/Acme/Widgets\", \"branch\": \"main\"}");
              });
      assertThat(command(parse(body)).target()).isEqualTo(new Repo("Acme", "Widgets"));
    }

    // @spec MSG-ENV-005
    @Test
    void treatsNullAsAbsent() {
      assertRejected(body(n -> n.putNull("tenantId")), INVALID_TENANT);
      assertThat(parse(body(n -> n.putNull("correlationId"))))
          .isInstanceOf(ParseResult.Parsed.class);
    }

    // @spec MSG-ENV-006
    @ParameterizedTest
    @ValueSource(
        strings = {
          "",
          "6b0480d6e2f81b78584bc4d",
          "6b0480d6e2f81b78584bc4d6a",
          "6b0480d6e2f81b78584bc4dz",
          " 6b0480d6e2f81b78584bc4d6",
          "5f1d2c7e-3a9b-4e8f-9c61-2b7d0e4a8f13"
        })
    void rejectsAnInvalidTenant(String tenantId) {
      assertRejected(body(n -> n.put("tenantId", tenantId)), INVALID_TENANT);
    }

    // @spec MSG-ENV-006
    @Test
    void rejectsAMissingOrNonStringTenant() {
      assertRejected(body(n -> n.remove("tenantId")), INVALID_TENANT);
      assertRejected(body(n -> n.put("tenantId", 42)), INVALID_TENANT);
    }

    // @spec MSG-ENV-007
    @Test
    void holdsTheTenantInLowercase() {
      IngestCommand command =
          command(parse(body(n -> n.put("tenantId", "6B0480D6E2F81B78584BC4D6"))));
      assertThat(command.tenant().value()).isEqualTo("6b0480d6e2f81b78584bc4d6");
    }

    // @spec MSG-ENV-008
    @ParameterizedTest
    @ValueSource(strings = {"aggregate", "Ingest", "INGEST", " ingest", ""})
    void rejectsAJobTypeOtherThanIngest(String jobType) {
      assertRejected(body(n -> n.put("jobType", jobType)), WRONG_JOB_TYPE);
    }

    // @spec MSG-ENV-008
    @Test
    void rejectsAMissingJobType() {
      assertRejected(body(n -> n.remove("jobType")), WRONG_JOB_TYPE);
    }

    // @spec MSG-ENV-009
    @ParameterizedTest
    @ValueSource(strings = {"jira", "GitHub", "GITHUB", "github ", ""})
    void rejectsACollectorWithNoRegisteredParser(String collector) {
      assertRejected(body(n -> n.put("collector", collector)), UNKNOWN_COLLECTOR);
    }

    // @spec MSG-ENV-009
    @Test
    void rejectsAMissingCollector() {
      assertRejected(body(n -> n.remove("collector")), UNKNOWN_COLLECTOR);
    }

    // @spec MSG-ENV-010
    @ParameterizedTest
    @ValueSource(
        strings = {
          "2026-11-2",
          "2026-2-01",
          "2026-02-30",
          "2026-11-23T00:00:00Z",
          "23/11/2026",
          ""
        })
    void rejectsAPeriodBoundThatIsNotAStrictDate(String date) {
      assertRejected(body(n -> n.put("periodStart", date)), INVALID_PERIOD);
      assertRejected(body(n -> n.put("periodEnd", date)), INVALID_PERIOD);
    }

    // @spec MSG-ENV-010
    @Test
    void rejectsAMissingPeriodBound() {
      assertRejected(body(n -> n.remove("periodStart")), INVALID_PERIOD);
      assertRejected(body(n -> n.remove("periodEnd")), INVALID_PERIOD);
    }

    // @spec MSG-ENV-011
    @Test
    void rejectsAPeriodEndingBeforeItStarts() {
      assertRejected(
          body(
              n -> {
                n.put("periodStart", "2026-11-23");
                n.put("periodEnd", "2026-11-22");
              }),
          INVALID_PERIOD);
    }

    // @spec MSG-ENV-012
    @ParameterizedTest
    @ValueSource(strings = {"2026-11-24", "2026-11-25"})
    void rejectsAPeriodEndingTodayOrLater(String periodEnd) {
      assertRejected(
          body(
              n -> {
                n.put("periodStart", "2026-11-23");
                n.put("periodEnd", periodEnd);
              }),
          INVALID_PERIOD);
    }

    // @spec MSG-ENV-013
    @Test
    void acceptsAPeriodOfExactlyTheRecoveryWindow() {
      String body =
          body(
              n -> {
                n.put("periodStart", "2026-11-17");
                n.put("periodEnd", "2026-11-23");
              });
      assertThat(command(parse(body)).period().days()).isEqualTo(7);
    }

    // @spec MSG-ENV-013
    @Test
    void rejectsAPeriodLongerThanTheRecoveryWindow() {
      assertRejected(
          body(
              n -> {
                n.put("periodStart", "2026-11-16");
                n.put("periodEnd", "2026-11-23");
              }),
          INVALID_PERIOD);
    }

    // @spec MSG-ENV-014
    @ParameterizedTest
    @ValueSource(
        strings = {
          "",
          "not json",
          "[]",
          "\"https://github.com/Acme/Widgets\"",
          "{\"repoUrl\": \"https://github.com/a/b\", \"repoUrl\": \"https://github.com/c/d\"}"
        })
    void rejectsAPayloadStringThatIsNotASingleJsonObject(String payload) {
      assertRejected(body(n -> n.put("payloadString", payload)), INVALID_PAYLOAD);
    }

    // @spec MSG-ENV-014
    @Test
    void rejectsAMissingOrNonStringPayload() {
      assertRejected(body(n -> n.remove("payloadString")), INVALID_PAYLOAD);
      assertRejected(
          body(n -> n.putObject("payloadString").put("repoUrl", "https://github.com/a/b")),
          INVALID_PAYLOAD);
    }

    // @spec MSG-ENV-015
    @Test
    void decidesTheCategoryByTheFirstFailingCheck() {
      assertRejected(
          body(
              n -> {
                n.put("tenantId", "bad");
                n.put("jobType", "aggregate");
              }),
          INVALID_TENANT);
      assertRejected(
          body(
              n -> {
                n.put("jobType", "aggregate");
                n.put("collector", "jira");
              }),
          WRONG_JOB_TYPE);
      assertRejected(
          body(
              n -> {
                n.put("collector", "jira");
                n.put("periodEnd", "bad");
              }),
          UNKNOWN_COLLECTOR);
      assertRejected(
          body(
              n -> {
                n.put("periodEnd", "bad");
                n.put("payloadString", "bad");
              }),
          INVALID_PERIOD);
    }

    // @spec MSG-ENV-016
    @Test
    void namesTheFieldButNeverItsValueInTheDetail() {
      String secretLooking = "6b0480d6e2f81b78584bc4dX";
      Rejection rejection = rejection(parse(body(n -> n.put("tenantId", secretLooking))));
      assertThat(rejection.detail()).contains("tenantId").doesNotContain(secretLooking);

      Rejection period = rejection(parse(body(n -> n.put("periodEnd", "2026-02-30"))));
      assertThat(period.detail()).contains("periodEnd").doesNotContain("2026-02-30");
    }

    // @spec MSG-ENV-017
    @Test
    void neitherTrimsNorFoldsCaseOfOtherStrings() {
      assertRejected(body(n -> n.put("collector", " github")), UNKNOWN_COLLECTOR);
      assertRejected(body(n -> n.put("periodStart", " 2026-11-23")), INVALID_PERIOD);
      IngestCommand command = command(parse(validEnvelope().toString()));
      assertThat(((Repo) command.target()).owner()).isEqualTo("Acme");
    }
  }
}
