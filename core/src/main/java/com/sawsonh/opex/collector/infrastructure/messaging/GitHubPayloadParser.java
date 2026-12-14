package com.sawsonh.opex.collector.infrastructure.messaging;

import com.fasterxml.jackson.databind.JsonNode;
import com.sawsonh.opex.collector.application.port.in.RejectionCategory;
import com.sawsonh.opex.collector.domain.model.Repo;
import com.sawsonh.opex.collector.domain.model.SourceTarget;
import com.sawsonh.opex.collector.infrastructure.messaging.dto.GitHubIngestPayload;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Optional;

/** Parses {@code GitHubIngestPayload}. */
public final class GitHubPayloadParser implements CollectorPayloadParser {

  // @spec MSG-GH-001, MSG-GH-002, MSG-GH-003, MSG-GH-004, MSG-GH-005
  @Override
  public ParseResult<SourceTarget> parse(JsonNode payload) {
    GitHubIngestPayload dto = new GitHubIngestPayload(StrictJson.text(payload, "repoUrl"));
    Optional<Repo> repo = repo(dto.repoUrl());
    if (repo.isEmpty()) {
      return new ParseResult.Rejected<>(
          new Rejection(RejectionCategory.INVALID_PAYLOAD, "repoUrl"));
    }
    return new ParseResult.Parsed<>(repo.get());
  }

  private static Optional<Repo> repo(String repoUrl) {
    if (repoUrl == null) {
      return Optional.empty();
    }
    URI uri;
    try {
      uri = new URI(repoUrl);
    } catch (URISyntaxException e) {
      return Optional.empty();
    }
    if (!"https".equals(uri.getScheme())
        || !"github.com".equalsIgnoreCase(uri.getRawAuthority())
        || uri.getRawQuery() != null
        || uri.getRawFragment() != null) {
      return Optional.empty();
    }
    String path = withoutSuffix(withoutSuffix(uri.getRawPath(), "/"), ".git");
    String[] segments = path.split("/", -1);
    // The path starts with "/", so the first segment is always empty.
    if (segments.length != 3 || segments[1].isEmpty() || segments[2].isEmpty()) {
      return Optional.empty();
    }
    return Optional.of(new Repo(segments[1], segments[2]));
  }

  private static String withoutSuffix(String text, String suffix) {
    return text.endsWith(suffix) ? text.substring(0, text.length() - suffix.length()) : text;
  }
}
