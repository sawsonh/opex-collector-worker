package com.sawsonh.opex.collector.infrastructure.messaging;

import static com.sawsonh.opex.collector.application.port.in.RejectionCategory.INVALID_PAYLOAD;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sawsonh.opex.collector.domain.model.Repo;
import com.sawsonh.opex.collector.domain.model.SourceTarget;
import com.sawsonh.opex.collector.domain.model.SourceUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class GitHubPayloadParserTest {

  final GitHubPayloadParser parser = new GitHubPayloadParser();
  final ObjectMapper json = new ObjectMapper();

  ParseResult<SourceTarget> parse(String payload) throws Exception {
    return parser.parse(json.readTree(payload));
  }

  ParseResult<SourceTarget> parseUrl(String repoUrl) throws Exception {
    return parser.parse(json.createObjectNode().put("repoUrl", repoUrl));
  }

  void assertRejected(ParseResult<SourceTarget> result) {
    assertThat(result).isInstanceOf(ParseResult.Rejected.class);
    assertThat(((ParseResult.Rejected<SourceTarget>) result).rejection().category())
        .isEqualTo(INVALID_PAYLOAD);
  }

  Repo repo(ParseResult<SourceTarget> result) {
    assertThat(result).isInstanceOf(ParseResult.Parsed.class);
    return (Repo) ((ParseResult.Parsed<SourceTarget>) result).value();
  }

  // @spec MSG-GH-001
  @Test
  void rejectsAMissingOrNullRepoUrl() throws Exception {
    assertRejected(parse("{}"));
    assertRejected(parse("{\"repoUrl\": null}"));
    assertRejected(parse("{\"repoUrl\": 42}"));
  }

  // @spec MSG-GH-002
  @ParameterizedTest
  @ValueSource(
      strings = {
        "http://github.com/acme/widgets",
        "https://gitlab.com/acme/widgets",
        "https://api.github.com/acme/widgets",
        "https://github.com/acme",
        "https://github.com/acme/widgets/pulls",
        "https://github.com//widgets",
        "https://github.com/acme/",
        "github.com/acme/widgets",
        ""
      })
  void rejectsAUrlThatIsNotAGitHubRepo(String url) throws Exception {
    assertRejected(parseUrl(url));
  }

  // @spec MSG-GH-002
  @Test
  void acceptsTheHostInAnyCase() throws Exception {
    assertThat(repo(parseUrl("https://GitHub.COM/acme/widgets")))
        .isEqualTo(new Repo("acme", "widgets"));
  }

  // @spec MSG-GH-003
  @ParameterizedTest
  @ValueSource(
      strings = {
        "https://github.com/acme/widgets?tab=readme",
        "https://github.com/acme/widgets#top"
      })
  void rejectsAQueryOrFragment(String url) throws Exception {
    assertRejected(parseUrl(url));
  }

  // @spec MSG-GH-004, JOB-DOC-004
  @ParameterizedTest
  @ValueSource(
      strings = {
        "https://github.com/Acme/Widgets/",
        "https://github.com/Acme/Widgets.git",
        "https://github.com/Acme/Widgets"
      })
  void dropsATrailingSlashOrGitSuffix(String url) throws Exception {
    assertThat(repo(parseUrl(url))).isEqualTo(new Repo("Acme", "Widgets"));
  }

  // @spec MSG-GH-004
  @Test
  void acceptsOnlyASingleTrailingSlash() throws Exception {
    assertRejected(parseUrl("https://github.com/acme/widgets//"));
  }

  // @spec MSG-GH-005, JOB-DOC-004
  @CsvSource({
    "https://github.com/Acme/Widgets, Acme, Widgets, acme/widgets",
    "https://github.com/acme/widgets, acme, widgets, acme/widgets"
  })
  @ParameterizedTest
  void keepsTheGivenCasingAndDerivesALowercaseSourceUnit(
      String url, String owner, String name, String key) throws Exception {
    Repo repo = repo(parseUrl(url));
    assertThat(repo).isEqualTo(new Repo(owner, name));
    assertThat(repo.sourceUnit()).isEqualTo(new SourceUnit(key));
  }
}
