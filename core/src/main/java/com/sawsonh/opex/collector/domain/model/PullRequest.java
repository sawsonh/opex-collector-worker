package com.sawsonh.opex.collector.domain.model;

import java.time.Instant;
import java.util.List;

/** A curated merged pull request: what the metrics need, and no personal text. */
public record PullRequest(
    String prKey,
    int number,
    Participant author,
    Instant createdAt,
    Instant mergedAt,
    Instant readyForReviewAt,
    Size size,
    Commits commits,
    List<Review> reviews,
    List<Comment> comments,
    Instant ingestedAt) {

  /** A user or bot; {@code id} is null for a deleted account. */
  public record Participant(Long id, boolean isBot) {}

  public record Size(int additions, int deletions, int changedFiles, FileChanges files) {}

  public record FileChanges(int added, int removed, int modified, int renamed) {}

  /** Commit count, and the earliest and latest committer dates (null with no commits). */
  public record Commits(int count, Instant firstCommittedAt, Instant lastCommittedAt) {}

  public record Review(Participant reviewer, String state, Instant submittedAt) {}

  public record Comment(Participant author, CommentKind kind, Instant createdAt) {}

  public enum CommentKind {
    ISSUE,
    REVIEW
  }
}
