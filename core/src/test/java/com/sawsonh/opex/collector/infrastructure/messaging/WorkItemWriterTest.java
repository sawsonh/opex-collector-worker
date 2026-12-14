package com.sawsonh.opex.collector.infrastructure.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sawsonh.opex.collector.domain.model.AggregateWorkItem;
import com.sawsonh.opex.collector.domain.model.Collector;
import com.sawsonh.opex.collector.domain.model.CorrelationId;
import com.sawsonh.opex.collector.domain.model.IngestWorkItem;
import com.sawsonh.opex.collector.domain.model.Period;
import com.sawsonh.opex.collector.domain.model.Repo;
import com.sawsonh.opex.collector.domain.model.TenantId;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class WorkItemWriterTest {

  static final TenantId TENANT = new TenantId("6b0480d6e2f81b78584bc4d6");
  static final CorrelationId CORRELATION =
      new CorrelationId(UUID.fromString("5F1D2C7E-3A9B-4E8F-9C61-2B7D0E4A8F13"));
  static final Period PERIOD =
      new Period(LocalDate.parse("2026-11-17"), LocalDate.parse("2026-11-23"));

  final WorkItemWriter writer = new WorkItemWriter();
  final ObjectMapper json = new ObjectMapper();

  static IngestWorkItem ingest() {
    return new IngestWorkItem(
        TENANT, Collector.GITHUB, PERIOD, new Repo("acme", "WIDGETS"), CORRELATION);
  }

  static AggregateWorkItem aggregate() {
    return new AggregateWorkItem(
        TENANT, Collector.GITHUB, PERIOD, new Repo("Acme", "Widgets"), CORRELATION);
  }

  JsonNode write(Object item) throws Exception {
    return json.readTree(writer.write((com.sawsonh.opex.collector.domain.model.WorkItem) item));
  }

  // @spec MSG-WRT-001
  @Test
  void writesAnIngestWorkItemWithTheConfiguredRepoUrl() throws Exception {
    JsonNode body = write(ingest());
    assertThat(body.get("jobType").asText()).isEqualTo("ingest");
    assertThat(body.get("correlationId").asText())
        .isEqualTo("5f1d2c7e-3a9b-4e8f-9c61-2b7d0e4a8f13");
    assertThat(json.readTree(body.get("payloadString").asText()).get("repoUrl").asText())
        .isEqualTo("https://github.com/acme/WIDGETS");
  }

  // @spec MSG-WRT-002
  @Test
  void writesAnAggregateWorkItemWithTheSameIdentityAndCanonicalRepoUrl() throws Exception {
    JsonNode body = write(aggregate());
    assertThat(body.get("jobType").asText()).isEqualTo("aggregate");
    assertThat(body.get("tenantId").asText()).isEqualTo("6b0480d6e2f81b78584bc4d6");
    assertThat(body.get("collector").asText()).isEqualTo("github");
    assertThat(body.get("periodStart").asText()).isEqualTo("2026-11-17");
    assertThat(body.get("periodEnd").asText()).isEqualTo("2026-11-23");
    assertThat(body.get("correlationId").asText())
        .isEqualTo("5f1d2c7e-3a9b-4e8f-9c61-2b7d0e4a8f13");
    assertThat(json.readTree(body.get("payloadString").asText()).get("repoUrl").asText())
        .isEqualTo("https://github.com/Acme/Widgets");
  }

  // @spec MSG-WRT-003
  @Test
  void writesEveryRequiredFieldInCanonicalForm() throws Exception {
    for (Object item : new Object[] {ingest(), aggregate()}) {
      JsonNode body = write(item);
      assertThat(body.fieldNames())
          .toIterable()
          .containsExactlyInAnyOrder(
              "tenantId",
              "correlationId",
              "collector",
              "jobType",
              "payloadString",
              "periodStart",
              "periodEnd");
      assertThat(body.get("correlationId").asText()).isLowerCase();
      assertThat(body.get("periodStart").asText()).matches("\\d{4}-\\d{2}-\\d{2}");
    }
  }

  // @spec MSG-WRT-004
  @Test
  void neverWritesNull() throws Exception {
    for (Object item : new Object[] {ingest(), aggregate()}) {
      String raw = writer.write((com.sawsonh.opex.collector.domain.model.WorkItem) item);
      assertThat(raw).doesNotContain("null");
    }
  }

  // @spec MSG-WRT-005
  @Test
  void writesThePayloadAsAStringHoldingAnObject() throws Exception {
    JsonNode body = write(aggregate());
    assertThat(body.get("payloadString").isTextual()).isTrue();
    assertThat(json.readTree(body.get("payloadString").asText()).isObject()).isTrue();
  }
}
