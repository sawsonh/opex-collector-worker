package com.sawsonh.opex.collector.infrastructure.github;

import java.util.Map;

/** The GraphQL documents. They request no text, logins, emails or file names. */
// @spec GHI-API-001, GHI-API-002, GHI-API-007
final class Queries {

  private static final String RATE = " rateLimit { cost remaining resetAt }";
  private static final String PAGE = " pageInfo { hasNextPage endCursor }";
  private static final String ACTOR =
      " author { __typename ... on User { databaseId } ... on Bot { databaseId } }";
  private static final String COMMENT_NODES = PAGE + " nodes {" + ACTOR + " createdAt }";

  static final String FILES = "files";
  static final String COMMITS = "commits";
  static final String REVIEWS = "reviews";
  static final String COMMENTS = "comments";

  /** What each connection of a pull request selects. */
  private static final Map<String, String> SELECTIONS =
      Map.of(
          FILES, PAGE + " nodes { changeType }",
          COMMITS, " totalCount" + PAGE + " nodes { commit { committedDate } }",
          REVIEWS,
              PAGE
                  + " nodes { id"
                  + ACTOR
                  + " state submittedAt comments(first: 100) {"
                  + COMMENT_NODES
                  + " } }",
          COMMENTS, COMMENT_NODES);

  static final String REPOSITORY =
      "query($owner: String!, $name: String!) {"
          + " repository(owner: $owner, name: $name) { nameWithOwner }"
          + RATE
          + " }";

  static final String SEARCH =
      "query($searchQuery: String!, $cursor: String) {"
          + " search(type: ISSUE, query: $searchQuery, first: 20, after: $cursor) { issueCount"
          + PAGE
          + " nodes { ... on PullRequest { id number createdAt mergedAt"
          + ACTOR
          + " additions deletions changedFiles"
          + " timelineItems(itemTypes: READY_FOR_REVIEW_EVENT, last: 1)"
          + " { nodes { ... on ReadyForReviewEvent { createdAt } } }"
          + firstPage(FILES)
          + firstPage(COMMITS)
          + firstPage(REVIEWS)
          + firstPage(COMMENTS)
          + " } } }"
          + RATE
          + " }";

  private Queries() {}

  private static String firstPage(String connection) {
    return " " + connection + "(first: 100) {" + SELECTIONS.get(connection) + " }";
  }

  /** The next page of one connection of a node, such as a pull request's files. */
  static String followUp(String nodeType, String connection) {
    return "query($id: ID!, $cursor: String!) { node(id: $id) { ... on "
        + nodeType
        + " { "
        + connection
        + "(first: 100, after: $cursor) {"
        + SELECTIONS.get(connection)
        + " } } }"
        + RATE
        + " }";
  }
}
