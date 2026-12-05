package com.sawsonh.opex.collector.infrastructure.github;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.sawsonh.opex.collector.application.port.out.GitHubPullRequest;
import com.sawsonh.opex.collector.application.port.out.GitHubPullRequest.Actor;
import com.sawsonh.opex.collector.application.port.out.GitHubPullRequest.CommentData;
import com.sawsonh.opex.collector.application.port.out.GitHubPullRequest.ReviewData;
import com.sawsonh.opex.collector.application.port.out.GitHubPullRequestSource;
import com.sawsonh.opex.collector.application.port.out.SearchLimitExceededException;
import com.sawsonh.opex.collector.application.port.out.SourceAuthFailedException;
import com.sawsonh.opex.collector.application.port.out.SourceUnavailableException;
import com.sawsonh.opex.collector.domain.model.Repo;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The GitHub GraphQL adapter. Its rate-limit budget is per work item, and it serves one work item
 * at a time.
 */
public final class GitHubGraphQlClient implements GitHubPullRequestSource {

  private static final Logger LOG = LoggerFactory.getLogger(GitHubGraphQlClient.class);
  private static final JsonMapper MAPPER = JsonMapper.builder().build();
  private static final int SEARCH_CAP = 1000;

  private final URI endpoint;
  private final Supplier<GitHubToken> token;
  private final Sleeper sleeper;
  private HttpClient http;
  private RateLimitBudget budget = new RateLimitBudget();

  public GitHubGraphQlClient(URI apiBaseUrl, Supplier<GitHubToken> token, Sleeper sleeper) {
    this.endpoint = URI.create(apiBaseUrl.toString().replaceAll("/+$", "") + "/graphql");
    this.token = token;
    this.sleeper = sleeper;
  }

  // @spec GHI-RL-002
  @Override
  public void startWorkItem() {
    budget = new RateLimitBudget();
  }

  // @spec GHI-COL-001, GHI-COL-002
  @Override
  public Optional<String> canonicalName(Repo repo) {
    JsonNode data =
        execute(
            Operation.REPOSITORY_LOOKUP,
            Queries.REPOSITORY,
            Map.of("owner", repo.owner(), "name", repo.name()));
    if (data.path("repository").isNull()) {
      return Optional.empty();
    }
    return Optional.of(Json.text(Json.object(data, "repository"), "nameWithOwner"));
  }

  // @spec GHI-API-001, GHI-API-004, GHI-API-005
  @Override
  public List<GitHubPullRequest> mergedOn(Repo repo, LocalDate day) {
    Optional<List<GitHubPullRequest>> wholeDay =
        search(repo, day + "T00:00:00Z.." + day + "T23:59:59Z");
    if (wholeDay.isPresent()) {
      return wholeDay.get();
    }
    List<GitHubPullRequest> prs = new ArrayList<>();
    for (int hour = 0; hour < 24; hour++) {
      String prefix = String.format(Locale.ROOT, "%sT%02d:", day, hour);
      int searched = hour;
      prs.addAll(
          search(repo, prefix + "00:00Z.." + prefix + "59:59Z")
              .orElseThrow(() -> new SearchLimitExceededException(day, searched)));
    }
    return prs;
  }

  /** Every PR merged in the range, or empty if there are more than a search can return. */
  private Optional<List<GitHubPullRequest>> search(Repo repo, String mergedRange) {
    String query =
        "repo:" + repo.owner() + "/" + repo.name() + " is:pr is:merged merged:" + mergedRange;
    // Keyed by number, because a PR can appear on two pages if the index changes between them.
    Map<Integer, GitHubPullRequest> prs = new LinkedHashMap<>();
    String cursor = null;
    do {
      Map<String, Object> variables = new LinkedHashMap<>();
      variables.put("searchQuery", query);
      variables.put("cursor", cursor);
      JsonNode search = Json.object(execute(Operation.SEARCH, Queries.SEARCH, variables), "search");
      if (Json.integer(search, "issueCount") > SEARCH_CAP) {
        return Optional.empty();
      }
      for (JsonNode node : Json.array(search, "nodes")) {
        GitHubPullRequest pr = pullRequest(node);
        prs.putIfAbsent(pr.number(), pr);
      }
      cursor = nextCursor(search);
    } while (cursor != null);
    return Optional.of(List.copyOf(prs.values()));
  }

  // @spec GHI-API-002
  private GitHubPullRequest pullRequest(JsonNode node) {
    JsonNode readyEvents = Json.array(Json.object(node, "timelineItems"), "nodes");
    return new GitHubPullRequest(
        Json.integer(node, "number"),
        Json.instant(node, "createdAt"),
        Json.instant(node, "mergedAt"),
        actor(node),
        Json.integer(node, "additions"),
        Json.integer(node, "deletions"),
        Json.integer(node, "changedFiles"),
        all(node, "PullRequest", Queries.FILES, file -> Json.text(file, "changeType")),
        readyEvents.isEmpty() ? null : Json.instant(readyEvents.get(0), "createdAt"),
        Json.integer(Json.object(node, "commits"), "totalCount"),
        all(
            node,
            "PullRequest",
            Queries.COMMITS,
            commit -> Json.instant(Json.object(commit, "commit"), "committedDate")),
        all(node, "PullRequest", Queries.REVIEWS, this::review),
        all(node, "PullRequest", Queries.COMMENTS, GitHubGraphQlClient::comment));
  }

  private ReviewData review(JsonNode node) {
    return new ReviewData(
        actor(node),
        Json.text(node, "state"),
        // A pending review hasn't been submitted.
        Json.isNull(node.path("submittedAt")) ? null : Json.instant(node, "submittedAt"),
        all(node, "PullRequestReview", Queries.COMMENTS, GitHubGraphQlClient::comment));
  }

  private static CommentData comment(JsonNode node) {
    return new CommentData(actor(node), Json.instant(node, "createdAt"));
  }

  private static Actor actor(JsonNode node) {
    JsonNode author = node.path("author");
    if (Json.isNull(author)) {
      return null;
    }
    JsonNode id = author.path("databaseId");
    return new Actor(
        Json.text(author, "__typename"), id.isIntegralNumber() ? id.longValue() : null);
  }

  /** Every item of a node's connection, fetching the pages after the first. */
  // @spec GHI-API-003
  private <T> List<T> all(
      JsonNode node, String nodeType, String connection, Function<JsonNode, T> mapper) {
    List<T> items = new ArrayList<>();
    if (node.path(connection).isNull()) {
      // GitHub reports no files connection for some PRs.
      return items;
    }
    JsonNode page = Json.object(node, connection);
    while (true) {
      for (JsonNode item : Json.array(page, "nodes")) {
        items.add(mapper.apply(item));
      }
      String cursor = nextCursor(page);
      if (cursor == null) {
        return items;
      }
      JsonNode data =
          execute(
              Operation.FOLLOW_UP,
              Queries.followUp(nodeType, connection),
              Map.of("id", Json.text(node, "id"), "cursor", cursor));
      page = Json.object(Json.object(data, "node"), connection);
    }
  }

  private static String nextCursor(JsonNode connection) {
    JsonNode pageInfo = Json.object(connection, "pageInfo");
    return Json.flag(pageInfo, "hasNextPage") ? Json.text(pageInfo, "endCursor") : null;
  }

  /** Sends one query, waiting out short rate limits, and returns its {@code data}. */
  // @spec GHI-RL-001, GHI-RL-003, GHI-RL-004, GHI-ERR-001, GHI-ERR-002, GHI-ERR-003
  private JsonNode execute(Operation operation, String query, Map<String, ?> variables) {
    String body = MAPPER.valueToTree(Map.of("query", query, "variables", variables)).toString();
    while (true) {
      budget.requireCover(operation);
      HttpResponse<String> response = send(operation, body);
      int status = response.statusCode();
      if (status == 401) {
        throw new SourceAuthFailedException("GitHub refused the token", null);
      }
      if (status >= 500) {
        throw new SourceUnavailableException("GitHub answered " + status, null);
      }
      if (isRateLimited(response)) {
        waitOut(response);
        continue;
      }
      if (status != 200) {
        throw Json.unexpected("status " + status);
      }
      JsonNode root = parse(response.body());
      if (hasError(root, "RATE_LIMITED")) {
        waitOut(response);
        continue;
      }
      JsonNode data = root.path("data");
      checkErrors(root, data);
      JsonNode rate = data.path("rateLimit");
      if (rate.isObject()) {
        budget.reported(operation, Json.integer(rate, "cost"), Json.integer(rate, "remaining"));
      }
      return Json.object(root, "data");
    }
  }

  /** Only "no such repository" is an answer; any other error fails the request. */
  private static void checkErrors(JsonNode root, JsonNode data) {
    for (JsonNode error : root.path("errors")) {
      String type = error.path("type").asText("");
      if (type.equals("NOT_FOUND") && data.path("repository").isNull()) {
        continue;
      }
      if (type.isEmpty()) {
        throw new SourceUnavailableException("GitHub reported an internal error", null);
      }
      throw Json.unexpected("errors");
    }
  }

  private static boolean hasError(JsonNode root, String type) {
    for (JsonNode error : root.path("errors")) {
      if (type.equals(error.path("type").asText())) {
        return true;
      }
    }
    return false;
  }

  private static JsonNode parse(String body) {
    try {
      return MAPPER.readTree(body);
    } catch (JsonProcessingException e) {
      // The cause could quote the response, so it's left out.
      throw Json.unexpected("body");
    }
  }

  private static boolean isRateLimited(HttpResponse<String> response) {
    return response.statusCode() == 429
        || (response.statusCode() == 403
            && (isExhausted(response)
                || response.headers().firstValue("retry-after").isPresent()
                || response.body().toLowerCase(Locale.ROOT).contains("rate limit")));
  }

  private static boolean isExhausted(HttpResponse<String> response) {
    return response.headers().firstValue("x-ratelimit-remaining").filter("0"::equals).isPresent();
  }

  private void waitOut(HttpResponse<String> response) {
    Duration retryAfter = seconds(response, "retry-after").map(Duration::ofSeconds).orElse(null);
    Duration resetIn =
        isExhausted(response)
            ? seconds(response, "x-ratelimit-reset")
                .map(at -> Duration.between(Instant.now(), Instant.ofEpochSecond(at)))
                .orElse(null)
            : null;
    try {
      sleeper.sleep(budget.nextWait(retryAfter, resetIn));
    } catch (InterruptedException e) {
      throw interrupted(e);
    }
  }

  private static Optional<Long> seconds(HttpResponse<String> response, String header) {
    return response
        .headers()
        .firstValue(header)
        .filter(value -> value.matches("[0-9]{1,12}"))
        .map(Long::valueOf);
  }

  // @spec GHI-API-006, GHI-ERR-001, GHI-ERR-005
  private HttpResponse<String> send(Operation operation, String body) {
    HttpRequest request =
        HttpRequest.newBuilder(endpoint)
            .timeout(Duration.ofSeconds(30))
            .header("Authorization", "Bearer " + token.get().value())
            .header("User-Agent", "opex-collector-worker")
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
    try {
      HttpResponse<String> response =
          httpClient().send(request, HttpResponse.BodyHandlers.ofString());
      LOG.info("GitHub {}: status {}", operation, response.statusCode());
      return response;
    } catch (IOException e) {
      LOG.warn("GitHub {}: no response", operation);
      throw new SourceUnavailableException("GitHub didn't answer", e);
    } catch (InterruptedException e) {
      throw interrupted(e);
    }
  }

  private static SourceUnavailableException interrupted(InterruptedException e) {
    Thread.currentThread().interrupt();
    return new SourceUnavailableException("interrupted while calling GitHub", e);
  }

  // @spec CFG-WIR-004
  private HttpClient httpClient() {
    if (http == null) {
      http =
          HttpClient.newBuilder()
              .version(HttpClient.Version.HTTP_1_1)
              .connectTimeout(Duration.ofSeconds(5))
              .build();
    }
    return http;
  }

  /** Whether the HTTP client has been created yet (it is created on first use). */
  boolean httpClientCreated() {
    return http != null;
  }
}
