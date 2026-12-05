package com.sawsonh.opex.collector.application.port.out;

import java.time.Instant;
import java.util.List;

/**
 * A merged pull request as GitHub reports it, before curation. Holds no text, logins or file names.
 */
public record GitHubPullRequest(
    int number,
    Instant createdAt,
    Instant mergedAt,
    Actor author,
    int additions,
    int deletions,
    int changedFiles,
    List<String> fileChangeTypes,
    Instant lastReadyForReviewAt,
    int commitsTotal,
    List<Instant> committedDates,
    List<ReviewData> reviews,
    List<CommentData> comments) {

  /** {@code __typename} and {@code databaseId}; the whole actor is null for a deleted account. */
  public record Actor(String typename, Long databaseId) {}

  public record ReviewData(
      Actor author, String state, Instant submittedAt, List<CommentData> comments) {}

  public record CommentData(Actor author, Instant createdAt) {}
}
