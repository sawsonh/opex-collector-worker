package com.sawsonh.opex.collector.infrastructure.persistence.mongodb;

import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.Accumulators;
import com.mongodb.client.model.Aggregates;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.FindOneAndUpdateOptions;
import com.mongodb.client.model.ReturnDocument;
import com.mongodb.client.model.Sorts;
import com.sawsonh.opex.collector.application.port.out.CollectingOutcome;
import com.sawsonh.opex.collector.application.port.out.JobExecutionIdentity;
import com.sawsonh.opex.collector.application.port.out.JobExecutionRepository;
import com.sawsonh.opex.collector.domain.model.Collector;
import com.sawsonh.opex.collector.domain.model.CorrelationId;
import com.sawsonh.opex.collector.domain.model.SourceUnit;
import com.sawsonh.opex.collector.domain.model.TenantId;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.bson.types.ObjectId;

/** Job executions in {@code job_executions}, with atomic forward-only updates. */
public final class MongoJobExecutionRepository implements JobExecutionRepository {

  /** The statuses a collection status may replace; anything else is further along. */
  private static final List<String> REPLACEABLE =
      List.of("COLLECTING", "COLLECTION_FAILED", "COLLECTION_REJECTED");

  private final MongoClientHolder holder;

  public MongoJobExecutionRepository(MongoClientHolder holder) {
    this.holder = holder;
  }

  // @spec JOB-DOC-001, JOB-DOC-002, JOB-DOC-003, JOB-REC-004, PER-JE-001, PER-JE-002, PER-TEN-001
  @Override
  public CollectingOutcome recordCollecting(JobExecutionIdentity identity, Instant now) {
    Map<String, Object> fields =
        Map.of(
            "tenantId", new ObjectId(identity.tenant().value()),
            "collector", identity.collector().value(),
            "sourceUnit", identity.sourceUnit().key(),
            "periodStart", identity.period().start().toString(),
            "periodEnd", identity.period().end().toString());

    Document keepOrCreate = new Document();
    List<Document> sameChain = new ArrayList<>();
    fields.forEach(
        (name, value) -> {
          keepOrCreate.append(name, op("$ifNull", "$" + name, literal(value)));
          sameChain.add(op("$eq", "$" + name, literal(value)));
        });
    // The second stage sees the identity, so another chain's status is never touched.
    Document status = forwardOnly("COLLECTING");
    List<Document> update =
        List.of(
            new Document("$set", keepOrCreate),
            new Document(
                "$set",
                new Document(
                    "status", op("$cond", new Document("$and", sameChain), status, "$status"))));

    Document stored =
        MongoErrors.translating(
            () ->
                collection()
                    .findOneAndUpdate(
                        byId(identity.correlationId()),
                        update,
                        new FindOneAndUpdateOptions()
                            .upsert(true)
                            .returnDocument(ReturnDocument.AFTER)));
    boolean conflict =
        fields.entrySet().stream().anyMatch(f -> !f.getValue().equals(stored.get(f.getKey())));
    return conflict
        ? new CollectingOutcome.Conflict()
        : new CollectingOutcome.Started(stored.get("collectedAt") != null);
  }

  // @spec JOB-ST-002, PER-JE-004
  @Override
  public void recordCollected(CorrelationId correlationId, Instant now) {
    update(
        correlationId,
        new Document("status", forwardOnly("COLLECTED"))
            .append("collectedAt", op("$ifNull", "$collectedAt", Date.from(now))));
  }

  @Override
  public void recordCollectionFailed(CorrelationId correlationId, Instant now) {
    update(correlationId, new Document("status", forwardOnly("COLLECTION_FAILED")));
  }

  @Override
  public void recordCollectionRejected(CorrelationId correlationId, Instant now) {
    update(correlationId, new Document("status", forwardOnly("COLLECTION_REJECTED")));
  }

  // @spec JOB-PORT-002, PER-JE-005
  @Override
  public Map<SourceUnit, LocalDate> latestCollectedPeriodEnds(
      TenantId tenant, Collector collector, Set<SourceUnit> sourceUnits) {
    List<Bson> pipeline =
        List.of(
            Aggregates.match(
                Filters.and(
                    Filters.eq("tenantId", new ObjectId(tenant.value())),
                    Filters.eq("collector", collector.value()),
                    Filters.in("sourceUnit", sourceUnits.stream().map(SourceUnit::key).toList()),
                    Filters.exists("collectedAt"))),
            Aggregates.sort(Sorts.descending("periodEnd")),
            Aggregates.group("$sourceUnit", Accumulators.first("periodEnd", "$periodEnd")));
    return MongoErrors.translating(
        () -> {
          Map<SourceUnit, LocalDate> latest = new HashMap<>();
          for (Document group : collection().aggregate(pipeline)) {
            latest.put(
                new SourceUnit(group.getString("_id")),
                LocalDate.parse(group.getString("periodEnd")));
          }
          return latest;
        });
  }

  private void update(CorrelationId correlationId, Document fields) {
    MongoErrors.translating(
        () -> collection().updateOne(byId(correlationId), List.of(new Document("$set", fields))));
  }

  /** {@code status}, unless the chain has already moved past collecting. */
  // @spec JOB-ST-001, PER-JE-003
  private static Document forwardOnly(String status) {
    return op(
        "$cond",
        op("$in", op("$ifNull", "$status", REPLACEABLE.get(0)), REPLACEABLE),
        status,
        "$status");
  }

  private static Document op(String operator, Object... arguments) {
    return new Document(operator, List.of(arguments));
  }

  /** Stops a value that starts with {@code $} from being read as a field path. */
  private static Document literal(Object value) {
    return new Document("$literal", value);
  }

  private static Bson byId(CorrelationId correlationId) {
    return Filters.eq("_id", correlationId.toString());
  }

  private MongoCollection<Document> collection() {
    return holder.database().getCollection(CollectionNames.JOB_EXECUTIONS);
  }
}
