package com.sawsonh.opex.collector.application.usecase;

import static org.assertj.core.api.Assertions.assertThat;

import com.sawsonh.opex.collector.application.port.in.FailureCategory;
import com.sawsonh.opex.collector.application.port.in.IngestCommand;
import com.sawsonh.opex.collector.application.port.in.RejectionCategory;
import com.sawsonh.opex.collector.application.port.in.Result;
import com.sawsonh.opex.collector.application.port.out.DataStoreUnavailableException;
import com.sawsonh.opex.collector.application.port.out.GitHubPullRequest;
import com.sawsonh.opex.collector.application.port.out.GitHubPullRequest.Actor;
import com.sawsonh.opex.collector.application.port.out.GitHubPullRequest.CommentData;
import com.sawsonh.opex.collector.application.port.out.GitHubPullRequest.ReviewData;
import com.sawsonh.opex.collector.application.port.out.GitHubPullRequestRepository;
import com.sawsonh.opex.collector.application.port.out.GitHubPullRequestSource;
import com.sawsonh.opex.collector.application.port.out.SearchLimitExceededException;
import com.sawsonh.opex.collector.application.port.out.SourceAuthFailedException;
import com.sawsonh.opex.collector.application.port.out.SourceRateLimitedException;
import com.sawsonh.opex.collector.application.port.out.SourceUnavailableException;
import com.sawsonh.opex.collector.application.port.out.UnexpectedSourceResponseException;
import com.sawsonh.opex.collector.domain.model.AggregateWorkItem;
import com.sawsonh.opex.collector.domain.model.Collector;
import com.sawsonh.opex.collector.domain.model.CorrelationId;
import com.sawsonh.opex.collector.domain.model.Period;
import com.sawsonh.opex.collector.domain.model.PullRequest;
import com.sawsonh.opex.collector.domain.model.PullRequest.CommentKind;
import com.sawsonh.opex.collector.domain.model.PullRequest.Participant;
import com.sawsonh.opex.collector.domain.model.Repo;
import com.sawsonh.opex.collector.domain.model.TenantId;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

class GitHubIngestHandlerTest {

  static final Instant NOW = Instant.parse("2026-11-24T02:00:41Z");
  static final TenantId TENANT = new TenantId("6b0480d6e2f81b78584bc4d6");
  static final Repo CONFIGURED = new Repo("acme", "widgets");
  static final Period TWO_DAYS =
      new Period(LocalDate.parse("2026-11-22"), LocalDate.parse("2026-11-23"));
  static final IngestCommand COMMAND =
      new IngestCommand(TENANT, Collector.GITHUB, TWO_DAYS, CONFIGURED);
  static final CorrelationId ID =
      new CorrelationId(UUID.fromString("5f1d2c7e-3a9b-4e8f-9c61-2b7d0e4a8f13"));

  final List<String> calls = new ArrayList<>();
  Optional<String> canonical = Optional.of("Acme/Widgets");
  final Map<LocalDate, List<GitHubPullRequest>> merged = new HashMap<>();
  final Map<LocalDate, Supplier<RuntimeException>> failingDays = new HashMap<>();
  Supplier<RuntimeException> resolveFailure;
  RuntimeException storeFailure;
  final List<List<PullRequest>> stored = new ArrayList<>();

  final GitHubPullRequestSource source =
      new GitHubPullRequestSource() {
        @Override
        public void startWorkItem() {
          calls.add("start");
        }

        @Override
        public Optional<String> canonicalName(Repo repo) {
          calls.add("resolve " + repo.owner() + "/" + repo.name());
          if (resolveFailure != null) {
            throw resolveFailure.get();
          }
          return canonical;
        }

        @Override
        public List<GitHubPullRequest> mergedOn(Repo repo, LocalDate day) {
          calls.add("pull " + day);
          if (failingDays.containsKey(day)) {
            throw failingDays.get(day).get();
          }
          return merged.getOrDefault(day, List.of());
        }
      };

  final GitHubPullRequestRepository repository =
      (tenant, repo, period, prs) -> {
        calls.add(
            "store "
                + tenant.value()
                + " "
                + repo.key()
                + " "
                + period.start()
                + ".."
                + period.end());
        if (storeFailure != null) {
          throw storeFailure;
        }
        stored.add(prs);
      };

  final GitHubIngestHandler handler =
      new GitHubIngestHandler(source, repository, Clock.fixed(NOW, ZoneOffset.UTC));

  static Actor user(long id) {
    return new Actor("User", id);
  }

  static GitHubPullRequest minimal(int number, String mergedAt) {
    return new GitHubPullRequest(
        number,
        Instant.parse(mergedAt).minusSeconds(7200),
        Instant.parse(mergedAt),
        user(1),
        10,
        2,
        1,
        List.of("MODIFIED"),
        null,
        1,
        List.of(Instant.parse(mergedAt).minusSeconds(9000)),
        List.of(),
        List.of());
  }

  PullRequest storedOnly() {
    assertThat(stored).hasSize(1);
    assertThat(stored.get(0)).hasSize(1);
    return stored.get(0).get(0);
  }

  @Nested
  class Collecting {

    // @spec GHI-COL-001, GHI-COL-004, GHI-COL-006, GHI-COL-008
    @Test
    void resolvesThenPullsEachDayInOrderThenStoresOnce() {
      merged.put(LocalDate.parse("2026-11-22"), List.of(minimal(1, "2026-11-22T10:00:00Z")));
      merged.put(LocalDate.parse("2026-11-23"), List.of(minimal(2, "2026-11-23T10:00:00Z")));
      assertThat(handler.collect(COMMAND)).isEqualTo(Result.ok());
      assertThat(calls)
          .containsExactly(
              "start",
              "resolve acme/widgets",
              "pull 2026-11-22",
              "pull 2026-11-23",
              "store " + TENANT.value() + " acme/widgets 2026-11-22..2026-11-23");
      assertThat(stored.get(0)).extracting(PullRequest::number).containsExactly(1, 2);
    }

    // @spec GHI-COL-002, GHI-COL-009
    @Test
    void rejectsARepositoryGitHubDoesNotReturn() {
      canonical = Optional.empty();
      assertThat(handler.collect(COMMAND))
          .isEqualTo(
              new Result.Rejected<Void>(
                  RejectionCategory.SOURCE_UNIT_NOT_FOUND, "repository not found"));
      assertThat(calls).noneMatch(c -> c.startsWith("pull") || c.startsWith("store"));
    }

    // @spec GHI-COL-003, GHI-COL-009
    @Test
    void rejectsARenamedOrTransferredRepository() {
      canonical = Optional.of("Acme/Widgets-Legacy");
      assertThat(handler.collect(COMMAND))
          .isEqualTo(
              new Result.Rejected<Void>(
                  RejectionCategory.SOURCE_UNIT_MOVED, "renamed to another name"));
      assertThat(calls).noneMatch(c -> c.startsWith("store"));
    }

    // @spec GHI-COL-003
    @Test
    void acceptsADifferenceInCaseOnly() {
      canonical = Optional.of("ACME/widgets");
      assertThat(handler.collect(COMMAND)).isEqualTo(Result.ok());
    }

    // @spec GHI-COL-005
    @Test
    void dropsPrsMergedOutsideThePeriod() {
      merged.put(
          LocalDate.parse("2026-11-23"),
          List.of(
              minimal(1, "2026-11-21T23:59:59Z"),
              minimal(2, "2026-11-23T23:59:59Z"),
              minimal(3, "2026-11-24T00:00:00Z")));
      handler.collect(COMMAND);
      assertThat(stored.get(0)).extracting(PullRequest::number).containsExactly(2);
    }

    // @spec GHI-COL-006
    @Test
    void storesAnEmptyRange() {
      assertThat(handler.collect(COMMAND)).isEqualTo(Result.ok());
      assertThat(stored).containsExactly(List.of());
    }

    // @spec GHI-COL-007
    @Test
    void storesNothingIfAnyDayFails() {
      merged.put(LocalDate.parse("2026-11-22"), List.of(minimal(1, "2026-11-22T10:00:00Z")));
      failingDays.put(
          LocalDate.parse("2026-11-23"), () -> new SourceUnavailableException("502", null));
      assertThat(handler.collect(COMMAND))
          .isEqualTo(new Result.Failed<Void>(FailureCategory.SOURCE_UNAVAILABLE));
      assertThat(stored).isEmpty();
    }
  }

  @Nested
  class HandOver {

    // @spec GHI-HO-001, GHI-HO-002
    @Test
    void buildsTheAggregateWithTheCanonicalNameResolvedDuringCollect() {
      handler.collect(COMMAND);
      calls.clear();
      Result<AggregateWorkItem> result = handler.aggregateWorkItem(COMMAND, ID);
      assertThat(result)
          .isEqualTo(
              Result.ok(
                  new AggregateWorkItem(
                      TENANT, Collector.GITHUB, TWO_DAYS, new Repo("Acme", "Widgets"), ID)));
      assertThat(((Repo) ((Result.Ok<AggregateWorkItem>) result).value().target()).url())
          .isEqualTo("https://github.com/Acme/Widgets");
      assertThat(calls).noneMatch(c -> c.startsWith("resolve"));
    }

    // @spec GHI-HO-003
    @Test
    void resolvesAgainWhenCollectionWasSkipped() {
      Result<AggregateWorkItem> result = handler.aggregateWorkItem(COMMAND, ID);
      assertThat(result).isInstanceOf(Result.Ok.class);
      assertThat(calls).containsExactly("start", "resolve acme/widgets");
    }

    // @spec GHI-HO-003
    @Test
    void appliesTheRepositoryRulesWhenResolvingAgain() {
      canonical = Optional.of("Acme/Gizmos");
      assertThat(handler.aggregateWorkItem(COMMAND, ID))
          .isEqualTo(
              new Result.Rejected<AggregateWorkItem>(
                  RejectionCategory.SOURCE_UNIT_MOVED, "renamed to another name"));
      canonical = Optional.empty();
      assertThat(handler.aggregateWorkItem(COMMAND, ID))
          .isEqualTo(
              new Result.Rejected<AggregateWorkItem>(
                  RejectionCategory.SOURCE_UNIT_NOT_FOUND, "repository not found"));
    }
  }

  @Nested
  class Failures {

    Result<Void> collectFailingWith(RuntimeException failure) {
      resolveFailure = () -> failure;
      return handler.collect(COMMAND);
    }

    // @spec GHI-RL-003, GHI-RL-004
    @Test
    void rateLimitingIsTransient() {
      assertThat(collectFailingWith(new SourceRateLimitedException("limited", null)))
          .isEqualTo(new Result.Failed<Void>(FailureCategory.SOURCE_RATE_LIMITED));
    }

    // @spec GHI-ERR-001
    @Test
    void anUnavailableSourceIsTransient() {
      assertThat(collectFailingWith(new SourceUnavailableException("502", null)))
          .isEqualTo(new Result.Failed<Void>(FailureCategory.SOURCE_UNAVAILABLE));
    }

    // @spec GHI-ERR-002
    @Test
    void aRefusedTokenIsTransient() {
      assertThat(collectFailingWith(new SourceAuthFailedException("401", null)))
          .isEqualTo(new Result.Failed<Void>(FailureCategory.SOURCE_AUTH_FAILED));
    }

    // @spec GHI-ERR-003
    @Test
    void anUnexpectedResponseIsTransient() {
      assertThat(collectFailingWith(new UnexpectedSourceResponseException("shape", null)))
          .isEqualTo(new Result.Failed<Void>(FailureCategory.UNEXPECTED));
    }

    // @spec GHI-API-005, GHI-COL-009
    @Test
    void aSearchOverTheLimitIsRejectedWithTheHour() {
      failingDays.put(
          LocalDate.parse("2026-11-22"),
          () -> new SearchLimitExceededException(LocalDate.parse("2026-11-22"), 14));
      assertThat(handler.collect(COMMAND))
          .isEqualTo(
              new Result.Rejected<Void>(
                  RejectionCategory.SEARCH_LIMIT_EXCEEDED,
                  "hour 14 on 2026-11-22 over 1000 results"));
    }

    // @spec GHI-ERR-004
    @Test
    void anUnavailableStoreIsTransient() {
      storeFailure = new DataStoreUnavailableException("down", null);
      assertThat(handler.collect(COMMAND))
          .isEqualTo(new Result.Failed<Void>(FailureCategory.DATA_STORE_UNAVAILABLE));
    }
  }

  @Nested
  class Curation {

    final GitHubPullRequest full =
        new GitHubPullRequest(
            1287,
            Instant.parse("2026-11-20T09:15:03Z"),
            Instant.parse("2026-11-22T15:42:10Z"),
            user(5832190),
            412,
            87,
            9,
            List.of(
                "ADDED",
                "COPIED",
                "ADDED",
                "DELETED",
                "MODIFIED",
                "CHANGED",
                "MODIFIED",
                "MODIFIED",
                "RENAMED"),
            Instant.parse("2026-11-20T11:02:47Z"),
            6,
            List.of(
                Instant.parse("2026-11-21T10:00:00Z"),
                Instant.parse("2026-11-19T16:20:11Z"),
                Instant.parse("2026-11-22T14:58:30Z")),
            List.of(
                new ReviewData(
                    user(7710342),
                    "COMMENTED",
                    Instant.parse("2026-11-20T13:30:00Z"),
                    List.of(new CommentData(user(7710342), Instant.parse("2026-11-20T13:29:51Z")))),
                new ReviewData(
                    user(7710342), "PENDING", Instant.parse("2026-11-21T09:00:00Z"), List.of()),
                new ReviewData(null, "APPROVED", Instant.parse("2026-11-22T10:05:44Z"), List.of())),
            List.of(
                new CommentData(new Actor("Bot", 41898282L), Instant.parse("2026-11-20T09:16:10Z")),
                new CommentData(null, Instant.parse("2026-11-21T08:00:00Z"))));

    PullRequest curated() {
      merged.put(LocalDate.parse("2026-11-22"), List.of(full));
      handler.collect(COMMAND);
      return storedOnly();
    }

    // @spec GHI-CUR-001
    @Test
    void copiesTheReportedNumbersAndTimes() {
      PullRequest pr = curated();
      assertThat(pr.number()).isEqualTo(1287);
      assertThat(pr.createdAt()).isEqualTo(Instant.parse("2026-11-20T09:15:03Z"));
      assertThat(pr.mergedAt()).isEqualTo(Instant.parse("2026-11-22T15:42:10Z"));
      assertThat(pr.size().additions()).isEqualTo(412);
      assertThat(pr.size().deletions()).isEqualTo(87);
      assertThat(pr.size().changedFiles()).isEqualTo(9);
    }

    // @spec GHI-CUR-002
    @Test
    void takesIdsFromDatabaseIdAndBotsFromTheTypename() {
      PullRequest pr = curated();
      assertThat(pr.author()).isEqualTo(new Participant(5832190L, false));
      assertThat(pr.comments().get(0).author()).isEqualTo(new Participant(41898282L, true));
    }

    // @spec GHI-CUR-003
    @Test
    void keepsDeletedAccountsWithANullId() {
      PullRequest pr = curated();
      assertThat(pr.reviews()).anyMatch(r -> r.reviewer().equals(new Participant(null, false)));
      assertThat(pr.comments()).anyMatch(c -> c.author().equals(new Participant(null, false)));
    }

    // @spec GHI-CUR-003
    @Test
    void keepsAPrWhoseAuthorWasDeleted() {
      GitHubPullRequest orphan =
          new GitHubPullRequest(
              5,
              NOW.minusSeconds(90000),
              Instant.parse("2026-11-22T10:00:00Z"),
              null,
              1,
              0,
              1,
              List.of("MODIFIED"),
              null,
              1,
              List.of(NOW.minusSeconds(95000)),
              List.of(),
              List.of());
      merged.put(LocalDate.parse("2026-11-22"), List.of(orphan));
      handler.collect(COMMAND);
      assertThat(storedOnly().author()).isEqualTo(new Participant(null, false));
    }

    // @spec GHI-CUR-004
    @Test
    void takesTheLatestReadyForReviewTimeOrNull() {
      assertThat(curated().readyForReviewAt()).isEqualTo(Instant.parse("2026-11-20T11:02:47Z"));
      stored.clear();
      merged.put(LocalDate.parse("2026-11-22"), List.of(minimal(7, "2026-11-22T10:00:00Z")));
      handler.collect(COMMAND);
      assertThat(storedOnly().readyForReviewAt()).isNull();
    }

    // @spec GHI-CUR-005
    @Test
    void countsFilesByChangeType() {
      assertThat(curated().size().files()).isEqualTo(new PullRequest.FileChanges(3, 1, 4, 1));
    }

    // @spec GHI-CUR-006
    @Test
    void summarisesCommits() {
      PullRequest.Commits commits = curated().commits();
      assertThat(commits.count()).isEqualTo(6);
      assertThat(commits.firstCommittedAt()).isEqualTo(Instant.parse("2026-11-19T16:20:11Z"));
      assertThat(commits.lastCommittedAt()).isEqualTo(Instant.parse("2026-11-22T14:58:30Z"));
    }

    // @spec GHI-CUR-006
    @Test
    void leavesCommitTimesNullWithNoCommits() {
      GitHubPullRequest none =
          new GitHubPullRequest(
              5,
              NOW.minusSeconds(90000),
              Instant.parse("2026-11-22T10:00:00Z"),
              user(1),
              0,
              0,
              0,
              List.of(),
              null,
              0,
              List.of(),
              List.of(),
              List.of());
      merged.put(LocalDate.parse("2026-11-22"), List.of(none));
      handler.collect(COMMAND);
      assertThat(storedOnly().commits()).isEqualTo(new PullRequest.Commits(0, null, null));
    }

    // @spec GHI-CUR-007
    @Test
    void keepsEveryReviewExceptPending() {
      assertThat(curated().reviews())
          .extracting(PullRequest.Review::state)
          .containsExactly("COMMENTED", "APPROVED");
    }

    // @spec GHI-CUR-008
    @Test
    void keepsConversationAndReviewComments() {
      assertThat(curated().comments())
          .extracting(PullRequest.Comment::kind)
          .containsExactlyInAnyOrder(CommentKind.ISSUE, CommentKind.ISSUE, CommentKind.REVIEW);
    }

    // @spec GHI-CUR-009
    @Test
    void setsTheKeyAndIngestionTime() {
      PullRequest pr = curated();
      assertThat(pr.prKey()).isEqualTo("6b0480d6e2f81b78584bc4d6:acme/widgets:1287");
      assertThat(pr.ingestedAt()).isEqualTo(NOW);
    }
  }
}
