package com.sawsonh.opex.collector.aws;

import com.fasterxml.jackson.databind.JsonNode;
import com.sawsonh.opex.collector.wiring.Profile;
import com.sawsonh.opex.collector.wiring.SettingsFile;
import java.io.InputStream;
import java.net.URI;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;
import software.amazon.awssdk.regions.Region;

/**
 * Host settings from {@code config/aws-<profile>.yaml}. Both are optional and null when not set.
 */
public record AwsHostConfig(URI endpointOverride, Region region) {

  private static final String ENDPOINT_OVERRIDE = "endpointOverride";
  private static final String REGION = "region";

  /** Loads and validates the profile's host config, reading files through {@code resources}. */
  // @spec AWS-WIR-003
  public static AwsHostConfig load(Profile profile, Function<String, InputStream> resources) {
    SettingsFile file =
        SettingsFile.load(
            "config/aws-" + profile.name().toLowerCase(Locale.ROOT) + ".yaml",
            resources,
            Set.of(ENDPOINT_OVERRIDE, REGION));
    return new AwsHostConfig(
        file.optional(ENDPOINT_OVERRIDE, AwsHostConfig::httpUrl).orElse(null),
        file.optional(REGION, AwsHostConfig::knownRegion).orElse(null));
  }

  private static URI httpUrl(JsonNode value) {
    URI url = URI.create(value.textValue());
    boolean http = "http".equals(url.getScheme()) || "https".equals(url.getScheme());
    return http && url.getHost() != null ? url : null;
  }

  private static Region knownRegion(JsonNode value) {
    return Region.regions().stream()
        .filter(region -> region.id().equals(value.textValue()))
        .findFirst()
        .orElse(null);
  }
}
