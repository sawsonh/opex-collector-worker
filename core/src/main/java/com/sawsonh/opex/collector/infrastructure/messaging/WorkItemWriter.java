package com.sawsonh.opex.collector.infrastructure.messaging;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sawsonh.opex.collector.domain.model.IngestWorkItem;
import com.sawsonh.opex.collector.domain.model.Repo;
import com.sawsonh.opex.collector.domain.model.SourceTarget;
import com.sawsonh.opex.collector.domain.model.WorkItem;

/** Writes a domain work item as a message body. */
public final class WorkItemWriter {

  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  /** The JSON message body for {@code item}. */
  // @spec MSG-WRT-001, MSG-WRT-002, MSG-WRT-003, MSG-WRT-004, MSG-WRT-005
  public String write(WorkItem item) {
    ObjectNode body = MAPPER.createObjectNode();
    body.put("tenantId", item.tenant().value());
    body.put("correlationId", item.correlationId().toString());
    body.put("collector", item.collector().value());
    body.put("jobType", item instanceof IngestWorkItem ? "ingest" : "aggregate");
    body.put("payloadString", payload(item.target()).toString());
    body.put("periodStart", item.period().start().toString());
    body.put("periodEnd", item.period().end().toString());
    return body.toString();
  }

  private static ObjectNode payload(SourceTarget target) {
    if (target instanceof Repo repo) {
      return MAPPER.createObjectNode().put("repoUrl", repo.url());
    }
    throw new IllegalArgumentException("no payload for " + target.getClass().getSimpleName());
  }
}
