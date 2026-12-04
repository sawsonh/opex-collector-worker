package com.sawsonh.opex.collector.infrastructure.persistence.mongodb;

import com.sawsonh.opex.collector.domain.model.PullRequest;
import com.sawsonh.opex.collector.domain.model.SourceUnit;
import com.sawsonh.opex.collector.domain.model.TenantId;
import java.time.Instant;
import java.util.Date;
import org.bson.Document;
import org.bson.types.ObjectId;

/** Maps curated PRs to {@code raw_github_prs} documents. */
// @spec PER-PR-001, PER-PR-002, PER-PR-003, PER-PR-004, PER-TEN-001
final class PullRequestDocuments {

  private PullRequestDocuments() {}

  static Document toDocument(TenantId tenant, SourceUnit repo, PullRequest pr) {
    PullRequest.Size size = pr.size();
    return new Document("mergedAt", date(pr.mergedAt()))
        .append(
            "meta",
            new Document("tenantId", new ObjectId(tenant.value())).append("repo", repo.key()))
        .append("prKey", pr.prKey())
        .append("number", pr.number())
        .append("author", new Document("id", pr.author().id()).append("isBot", pr.author().isBot()))
        .append("createdAt", date(pr.createdAt()))
        .append("readyForReviewAt", date(pr.readyForReviewAt()))
        .append(
            "size",
            new Document("additions", size.additions())
                .append("deletions", size.deletions())
                .append("changedFiles", size.changedFiles())
                .append(
                    "files",
                    new Document("added", size.files().added())
                        .append("removed", size.files().removed())
                        .append("modified", size.files().modified())
                        .append("renamed", size.files().renamed())))
        .append(
            "commits",
            new Document("count", pr.commits().count())
                .append("firstCommittedAt", date(pr.commits().firstCommittedAt()))
                .append("lastCommittedAt", date(pr.commits().lastCommittedAt())))
        .append("reviews", pr.reviews().stream().map(PullRequestDocuments::review).toList())
        .append("comments", pr.comments().stream().map(PullRequestDocuments::comment).toList())
        .append("ingestedAt", date(pr.ingestedAt()));
  }

  private static Document review(PullRequest.Review review) {
    return new Document("reviewerId", review.reviewer().id())
        .append("reviewerIsBot", review.reviewer().isBot())
        .append("state", review.state())
        .append("submittedAt", date(review.submittedAt()));
  }

  private static Document comment(PullRequest.Comment comment) {
    return new Document("authorId", comment.author().id())
        .append("authorIsBot", comment.author().isBot())
        .append("kind", comment.kind().name())
        .append("createdAt", date(comment.createdAt()));
  }

  private static Date date(Instant instant) {
    return instant == null ? null : Date.from(instant);
  }
}
