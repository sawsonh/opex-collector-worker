package com.sawsonh.opex.collector.infrastructure.github;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import com.sawsonh.opex.collector.application.port.out.GitHubPullRequest;
import com.sawsonh.opex.collector.application.port.out.SearchLimitExceededException;
import com.sawsonh.opex.collector.application.port.out.SourceAuthFailedException;
import com.sawsonh.opex.collector.application.port.out.SourceRateLimitedException;
import com.sawsonh.opex.collector.application.port.out.SourceUnavailableException;
import com.sawsonh.opex.collector.application.port.out.UnexpectedSourceResponseException;
import com.sawsonh.opex.collector.domain.model.Repo;
import com.sawsonh.opex.collector.testing.LogCapture;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * The GraphQL adapter against WireMock. Requests are {@code POST /graphql} with a JSON body of
 * {@code query} and {@code variables}: {@code owner} and {@code name} for the repository lookup,
 * {@code searchQuery} and {@code cursor} for a search, {@code id} and {@code cursor} for a
 * follow-up.
 */
class GitHubGraphQlClientTest {

  @RegisterExtension
  static final WireMockExtension GITHUB =
      WireMockExtension.newInstance().options(wireMockConfig().dynamicPort()).build();

  @RegisterExtension final LogCapture logs = new LogCapture();

  static final String TOKEN = "ghp_test_token_value";
  static final Repo REPO = new Repo("Acme", "Widgets");
  static final LocalDate DAY = LocalDate.parse("2026-11-23");
  static final String DAY_QUERY =
      "repo:Acme/Widgets is:pr is:merged merged:2026-11-23T00:00:00Z..2026-11-23T23:59:59Z";
  static final String RATE =
      "\"rateLimit\":{\"cost\":1,\"remaining\":4990,\"resetAt\":\"2026-11-23T03:00:00Z\"}";

  final List<Duration> sleeps = new ArrayList<>();

  GitHubGraphQlClient client() {
    GitHubGraphQlClient client =
        new GitHubGraphQlClient(
            URI.create(GITHUB.baseUrl()), () -> new GitHubToken(TOKEN), sleeps::add);
    client.startWorkItem();
    return client;
  }

  static String repository(String nameWithOwner) {
    return "{\"data\":{\"repository\":{\"nameWithOwner\":\"" + nameWithOwner + "\"}," + RATE + "}}";
  }

  static String connection(String nodes, String endCursor) {
    return "{\"pageInfo\":{\"hasNextPage\":"
        + (endCursor != null)
        + ",\"endCursor\":"
        + (endCursor == null ? "null" : "\"" + endCursor + "\"")
        + "},\"nodes\":["
        + nodes
        + "]}";
  }

  static String actor(String typename, long id) {
    return "{\"__typename\":\"" + typename + "\",\"databaseId\":" + id + "}";
  }

  static String pr(int number, String filesNextCursor) {
    return "{\"id\":\"PR_"
        + number
        + "\",\"number\":"
        + number
        + ",\"createdAt\":\"2026-11-22T09:00:00Z\",\"mergedAt\":\"2026-11-23T10:00:00Z\""
        + ",\"author\":"
        + actor("User", 5832190)
        + ",\"additions\":12,\"deletions\":3,\"changedFiles\":2"
        + ",\"files\":"
        + connection("{\"changeType\":\"ADDED\"},{\"changeType\":\"MODIFIED\"}", filesNextCursor)
        + ",\"timelineItems\":{\"nodes\":[{\"createdAt\":\"2026-11-22T09:30:00Z\"}]}"
        + ",\"commits\":{\"totalCount\":1,\"pageInfo\":{\"hasNextPage\":false,\"endCursor\":null},"
        + "\"nodes\":[{\"commit\":{\"committedDate\":\"2026-11-22T08:00:00Z\"}}]}"
        + ",\"reviews\":"
        + connection(
            "{\"author\":"
                + actor("User", 7710342)
                + ",\"state\":\"APPROVED\",\"submittedAt\":\"2026-11-23T09:00:00Z\",\"comments\":"
                + connection(
                    "{\"author\":"
                        + actor("User", 7710342)
                        + ",\"createdAt\":\"2026-11-23T08:59:00Z\"}",
                    null)
                + "}",
            null)
        + ",\"comments\":"
        + connection(
            "{\"author\":"
                + actor("Bot", 41898282)
                + ",\"createdAt\":\"2026-11-22T09:01:00Z\"},{\"author\":null,\"createdAt\":\"2026-11-22T10:00:00Z\"}",
            null)
        + "}";
  }

  static String search(int issueCount, String nodes, String endCursor) {
    return "{\"data\":{\"search\":{\"issueCount\":"
        + issueCount
        + ",\"pageInfo\":{\"hasNextPage\":"
        + (endCursor != null)
        + ",\"endCursor\":"
        + (endCursor == null ? "null" : "\"" + endCursor + "\"")
        + "},\"nodes\":["
        + nodes
        + "]},"
        + RATE
        + "}}";
  }

  static void stubSearch(String searchQuery, String response) {
    GITHUB.stubFor(
        post(urlEqualTo("/graphql"))
            .withRequestBody(matchingJsonPath("$.variables.searchQuery", equalTo(searchQuery)))
            .willReturn(okJson(response)));
  }

  static void stubRepository(String response) {
    GITHUB.stubFor(
        post(urlEqualTo("/graphql"))
            .withRequestBody(matchingJsonPath("$.variables.owner", equalTo("Acme")))
            .willReturn(
                response.startsWith("{")
                    ? okJson(response)
                    : aResponse().withStatus(Integer.parseInt(response))));
  }

  @Nested
  class Repository {

    // @spec GHI-COL-001, GHI-API-006
    @Test
    void readsTheCanonicalNameWithTheTokenAndUserAgent() {
      stubRepository(repository("Acme/Widgets"));
      assertThat(client().canonicalName(REPO)).contains("Acme/Widgets");
      GITHUB.verify(
          postRequestedFor(urlEqualTo("/graphql"))
              .withHeader("Authorization", equalTo("Bearer " + TOKEN))
              .withHeader("User-Agent", equalTo("opex-collector-worker"))
              .withRequestBody(matchingJsonPath("$.variables.name", equalTo("Widgets")))
              .withRequestBody(matchingJsonPath("$.query", containing("nameWithOwner"))));
    }

    // @spec GHI-COL-002
    @Test
    void returnsNothingWhenGitHubReturnsNoRepository() {
      stubRepository(
          "{\"data\":{\"repository\":null,"
              + RATE
              + "},\"errors\":[{\"type\":\"NOT_FOUND\",\"path\":[\"repository\"]}]}");
      assertThat(client().canonicalName(REPO)).isEmpty();
    }

    // @spec CFG-WIR-004
    @Test
    void createsItsHttpClientOnFirstUse() {
      stubRepository(repository("Acme/Widgets"));
      GitHubGraphQlClient client = client();
      assertThat(client.httpClientCreated()).isFalse();
      client.canonicalName(REPO);
      assertThat(client.httpClientCreated()).isTrue();
    }
  }

  @Nested
  class Search {

    // @spec GHI-API-001, GHI-API-002
    @Test
    void searchesOneDayAndMapsEachPr() {
      stubSearch(DAY_QUERY, search(1, pr(1287, null), null));
      List<GitHubPullRequest> prs = client().mergedOn(REPO, DAY);

      GITHUB.verify(
          postRequestedFor(urlEqualTo("/graphql"))
              .withRequestBody(matchingJsonPath("$.query", containing("type: ISSUE")))
              .withRequestBody(matchingJsonPath("$.query", containing("first: 20")))
              .withRequestBody(matchingJsonPath("$.query", containing("first: 100")))
              .withRequestBody(matchingJsonPath("$.query", containing("READY_FOR_REVIEW_EVENT"))));
      assertThat(prs).hasSize(1);
      GitHubPullRequest pr = prs.get(0);
      assertThat(pr.number()).isEqualTo(1287);
      assertThat(pr.mergedAt()).isEqualTo(Instant.parse("2026-11-23T10:00:00Z"));
      assertThat(pr.author()).isEqualTo(new GitHubPullRequest.Actor("User", 5832190L));
      assertThat(pr.fileChangeTypes()).containsExactly("ADDED", "MODIFIED");
      assertThat(pr.lastReadyForReviewAt()).isEqualTo(Instant.parse("2026-11-22T09:30:00Z"));
      assertThat(pr.commitsTotal()).isEqualTo(1);
      assertThat(pr.reviews()).hasSize(1);
      assertThat(pr.reviews().get(0).comments()).hasSize(1);
      assertThat(pr.comments())
          .extracting(GitHubPullRequest.CommentData::author)
          .containsExactly(new GitHubPullRequest.Actor("Bot", 41898282L), null);
    }

    // @spec GHI-API-001
    @Test
    void pagesThroughTheResults() {
      GITHUB.stubFor(
          post(urlEqualTo("/graphql"))
              .withRequestBody(matchingJsonPath("$.variables.searchQuery", equalTo(DAY_QUERY)))
              .withRequestBody(matchingJsonPath("$.variables.cursor", equalTo("P1")))
              .atPriority(1)
              .willReturn(okJson(search(2, pr(2, null), null))));
      GITHUB.stubFor(
          post(urlEqualTo("/graphql"))
              .withRequestBody(matchingJsonPath("$.variables.searchQuery", equalTo(DAY_QUERY)))
              .atPriority(5)
              .willReturn(okJson(search(2, pr(1, null), "P1"))));
      assertThat(client().mergedOn(REPO, DAY))
          .extracting(GitHubPullRequest::number)
          .containsExactly(1, 2);
    }

    // @spec GHI-API-003
    @Test
    void completesALongConnectionWithFollowUps() {
      stubSearch(DAY_QUERY, search(1, pr(1, "F1"), null));
      GITHUB.stubFor(
          post(urlEqualTo("/graphql"))
              .withRequestBody(matchingJsonPath("$.variables.id", equalTo("PR_1")))
              .withRequestBody(matchingJsonPath("$.query", containing("node(id:")))
              .willReturn(
                  okJson(
                      "{\"data\":{\"node\":{\"files\":"
                          + connection("{\"changeType\":\"RENAMED\"}", null)
                          + "}},"
                          + RATE
                          + "}")));
      assertThat(client().mergedOn(REPO, DAY).get(0).fileChangeTypes())
          .containsExactly("ADDED", "MODIFIED", "RENAMED");
    }

    // @spec GHI-API-004
    @Test
    void splitsADayOverTheSearchCapIntoHours() {
      stubSearch(DAY_QUERY, search(1500, "", null));
      for (int hour = 0; hour < 24; hour++) {
        String h = String.format("%02d", hour);
        stubSearch(
            "repo:Acme/Widgets is:pr is:merged merged:2026-11-23T"
                + h
                + ":00:00Z..2026-11-23T"
                + h
                + ":59:59Z",
            search(1, hour == 10 ? pr(1287, null) : "", null));
      }
      assertThat(client().mergedOn(REPO, DAY))
          .extracting(GitHubPullRequest::number)
          .containsExactly(1287);
    }

    // @spec GHI-API-005
    @Test
    void reportsAnHourOverTheSearchCap() {
      stubSearch(DAY_QUERY, search(1500, "", null));
      for (int hour = 0; hour < 24; hour++) {
        String h = String.format("%02d", hour);
        stubSearch(
            "repo:Acme/Widgets is:pr is:merged merged:2026-11-23T"
                + h
                + ":00:00Z..2026-11-23T"
                + h
                + ":59:59Z",
            search(hour == 14 ? 1001 : 0, "", null));
      }
      assertThatThrownBy(() -> client().mergedOn(REPO, DAY))
          .isInstanceOfSatisfying(
              SearchLimitExceededException.class,
              e -> {
                assertThat(e.day()).isEqualTo(DAY);
                assertThat(e.hour()).isEqualTo(14);
              });
    }

    // @spec GHI-API-007
    @Test
    void neverAsksForTextLoginsEmailsOrFileNames() {
      stubSearch(DAY_QUERY, search(1, pr(1, null), null));
      client().mergedOn(REPO, DAY);
      for (var request : GITHUB.findAll(postRequestedFor(urlEqualTo("/graphql")))) {
        String query = request.getBodyAsString().replace("\\n", " ");
        assertThat(query)
            .doesNotContainPattern("\\btitle\\b")
            .doesNotContainPattern("\\bbody(Text|HTML)?\\b")
            .doesNotContainPattern("\\blogin\\b")
            .doesNotContainPattern("\\bemail\\b")
            .doesNotContainPattern("\\bpath\\b")
            .doesNotContainPattern("\\bfilename\\b");
      }
    }
  }

  @Nested
  class RateLimits {

    void stubSequence(String... responses) {
      for (int i = 0; i < responses.length; i++) {
        String state = i == 0 ? Scenario.STARTED : "step" + i;
        String r = responses[i];
        var response =
            r.startsWith("{")
                ? okJson(r)
                : aResponse().withStatus(Integer.parseInt(r.split(";")[0]));
        if (r.contains(";retry=")) {
          response = response.withHeader("Retry-After", r.split(";retry=")[1]);
        }
        if (r.startsWith("403")) {
          response =
              response
                  .withHeader("x-ratelimit-remaining", "0")
                  .withHeader(
                      "x-ratelimit-reset",
                      String.valueOf(Instant.now().plusSeconds(3600).getEpochSecond()));
        }
        GITHUB.stubFor(
            post(urlEqualTo("/graphql"))
                .inScenario("sequence")
                .whenScenarioStateIs(state)
                .willSetStateTo("step" + (i + 1))
                .willReturn(response));
      }
    }

    // @spec GHI-RL-001
    @Test
    void backsOffExponentially() {
      stubSequence("429", "429", "429", repository("Acme/Widgets"));
      assertThat(client().canonicalName(REPO)).contains("Acme/Widgets");
      assertThat(sleeps)
          .containsExactly(Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ofSeconds(4));
    }

    // @spec GHI-RL-001
    @Test
    void usesRetryAfterWhenItFitsTheBudget() {
      stubSequence("429;retry=3", repository("Acme/Widgets"));
      client().canonicalName(REPO);
      assertThat(sleeps).containsExactly(Duration.ofSeconds(3));
    }

    // @spec GHI-RL-001
    @Test
    void treatsAGraphQlRateLimitErrorAsARateLimit() {
      stubSequence(
          "{\"data\":null,\"errors\":[{\"type\":\"RATE_LIMITED\",\"message\":\"API rate limit exceeded\"}]}",
          repository("Acme/Widgets"));
      assertThat(client().canonicalName(REPO)).contains("Acme/Widgets");
      assertThat(sleeps).containsExactly(Duration.ofSeconds(1));
    }

    // @spec GHI-RL-002, GHI-RL-003
    @Test
    void givesUpOnceTenSecondsOfWaitingAreSpent() {
      GITHUB.stubFor(post(urlEqualTo("/graphql")).willReturn(aResponse().withStatus(429)));
      assertThatThrownBy(() -> client().canonicalName(REPO))
          .isInstanceOf(SourceRateLimitedException.class);
      assertThat(sleeps.stream().mapToLong(Duration::toMillis).sum()).isLessThanOrEqualTo(10_000);
      assertThat(sleeps)
          .containsExactly(Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ofSeconds(4));
    }

    // @spec GHI-RL-002
    @Test
    void theBudgetIsPerWorkItem() {
      GITHUB.stubFor(post(urlEqualTo("/graphql")).willReturn(aResponse().withStatus(429)));
      GitHubGraphQlClient client = client();
      assertThatThrownBy(() -> client.canonicalName(REPO))
          .isInstanceOf(SourceRateLimitedException.class);
      assertThatThrownBy(() -> client.canonicalName(REPO))
          .isInstanceOf(SourceRateLimitedException.class);
      assertThat(sleeps).hasSize(3);
      client.startWorkItem();
      assertThatThrownBy(() -> client.canonicalName(REPO))
          .isInstanceOf(SourceRateLimitedException.class);
      assertThat(sleeps).hasSize(6);
    }

    // @spec GHI-RL-003
    @Test
    void failsAtOnceWhenTheResetIsBeyondTheBudget() {
      stubSequence("403");
      assertThatThrownBy(() -> client().canonicalName(REPO))
          .isInstanceOf(SourceRateLimitedException.class);
      assertThat(sleeps).isEmpty();
    }

    // @spec GHI-RL-004
    @Test
    void failsBeforeARequestTheRemainingBudgetCannotCover() {
      stubRepository(
          "{\"data\":{\"repository\":{\"nameWithOwner\":\"Acme/Widgets\"},"
              + "\"rateLimit\":{\"cost\":1,\"remaining\":0,\"resetAt\":\"2026-11-23T03:00:00Z\"}}}");
      GitHubGraphQlClient client = client();
      client.canonicalName(REPO);
      assertThatThrownBy(() -> client.mergedOn(REPO, DAY))
          .isInstanceOf(SourceRateLimitedException.class);
      assertThat(GITHUB.findAll(postRequestedFor(urlEqualTo("/graphql")))).hasSize(1);
      assertThat(sleeps).isEmpty();
    }
  }

  @Nested
  class Errors {

    // @spec GHI-ERR-001
    @Test
    void aServerErrorIsUnavailable() {
      GITHUB.stubFor(post(urlEqualTo("/graphql")).willReturn(aResponse().withStatus(502)));
      assertThatThrownBy(() -> client().canonicalName(REPO))
          .isInstanceOf(SourceUnavailableException.class);
    }

    // @spec GHI-ERR-001
    @Test
    void aRefusedConnectionIsUnavailable() {
      GitHubGraphQlClient client =
          new GitHubGraphQlClient(
              URI.create("http://localhost:1"), () -> new GitHubToken(TOKEN), sleeps::add);
      client.startWorkItem();
      assertThatThrownBy(() -> client.canonicalName(REPO))
          .isInstanceOf(SourceUnavailableException.class);
    }

    // @spec GHI-ERR-001
    @Test
    void aGraphQlInternalErrorIsUnavailable() {
      GITHUB.stubFor(
          post(urlEqualTo("/graphql"))
              .willReturn(
                  okJson(
                      "{\"data\":null,\"errors\":[{\"message\":\"Something went wrong while executing your query.\"}]}")));
      assertThatThrownBy(() -> client().canonicalName(REPO))
          .isInstanceOf(SourceUnavailableException.class);
    }

    // @spec GHI-ERR-002
    @Test
    void aRefusedTokenIsAnAuthFailure() {
      GITHUB.stubFor(post(urlEqualTo("/graphql")).willReturn(aResponse().withStatus(401)));
      assertThatThrownBy(() -> client().canonicalName(REPO))
          .isInstanceOf(SourceAuthFailedException.class);
    }

    // @spec GHI-ERR-003
    @Test
    void anUnexpectedShapeIsUnexpected() {
      GITHUB.stubFor(
          post(urlEqualTo("/graphql"))
              .willReturn(okJson("{\"data\":{\"search\":{\"nodes\":\"oops\"}}}")));
      assertThatThrownBy(() -> client().mergedOn(REPO, DAY))
          .isInstanceOf(UnexpectedSourceResponseException.class);

      GITHUB.stubFor(
          post(urlEqualTo("/graphql")).willReturn(aResponse().withStatus(200).withBody("<html>")));
      assertThatThrownBy(() -> client().canonicalName(REPO))
          .isInstanceOf(UnexpectedSourceResponseException.class);
    }

    // @spec GHI-ERR-005
    @Test
    void logsOperationAndStatusButNeverTokenQueryOrBody() {
      stubSearch(DAY_QUERY, search(1, pr(1, null), null));
      client().mergedOn(REPO, DAY);
      String logged = logs.everything();
      assertThat(logs.events())
          .anyMatch(
              e ->
                  e.getFormattedMessage().contains("search")
                      && e.getFormattedMessage().contains("200"));
      assertThat(logged)
          .doesNotContain(TOKEN)
          .doesNotContain("is:merged")
          .doesNotContain("5832190")
          .doesNotContain("nameWithOwner");
    }
  }
}
