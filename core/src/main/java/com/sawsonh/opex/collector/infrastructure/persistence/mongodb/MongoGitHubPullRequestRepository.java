package com.sawsonh.opex.collector.infrastructure.persistence.mongodb;

import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.InsertManyOptions;
import com.sawsonh.opex.collector.application.port.out.GitHubPullRequestRepository;
import com.sawsonh.opex.collector.domain.model.Period;
import com.sawsonh.opex.collector.domain.model.PullRequest;
import com.sawsonh.opex.collector.domain.model.SourceUnit;
import com.sawsonh.opex.collector.domain.model.TenantId;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.List;
import org.bson.Document;
import org.bson.types.ObjectId;

/** Curated PRs in {@code raw_github_prs}, replaced range by range. */
public final class MongoGitHubPullRequestRepository implements GitHubPullRequestRepository {

  private static final int BATCH_SIZE = 500;

  private final MongoClientHolder holder;

  public MongoGitHubPullRequestRepository(MongoClientHolder holder) {
    this.holder = holder;
  }

  // @spec PER-RNG-001, PER-RNG-002, PER-RNG-003, PER-RNG-004
  @Override
  public void replaceRange(TenantId tenant, SourceUnit repo, Period period, List<PullRequest> prs) {
    List<Document> documents =
        prs.stream().map(pr -> PullRequestDocuments.toDocument(tenant, repo, pr)).toList();
    MongoErrors.translating(
        () -> {
          MongoCollection<Document> collection =
              holder.database().getCollection(CollectionNames.RAW_GITHUB_PRS);
          collection.deleteMany(
              Filters.and(
                  Filters.eq("meta.tenantId", new ObjectId(tenant.value())),
                  Filters.eq("meta.repo", repo.key()),
                  Filters.gte("mergedAt", startOf(period.start())),
                  Filters.lt("mergedAt", startOf(period.end().plusDays(1)))));
          for (int from = 0; from < documents.size(); from += BATCH_SIZE) {
            collection.insertMany(
                documents.subList(from, Math.min(from + BATCH_SIZE, documents.size())),
                new InsertManyOptions().ordered(false));
          }
          return null;
        });
  }

  private static Date startOf(LocalDate day) {
    return Date.from(day.atStartOfDay(ZoneOffset.UTC).toInstant());
  }
}
