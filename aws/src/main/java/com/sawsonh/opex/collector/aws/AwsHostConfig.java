package com.sawsonh.opex.collector.aws;

import com.sawsonh.opex.collector.wiring.Profile;
import java.io.InputStream;
import java.net.URI;
import java.util.function.Function;
import software.amazon.awssdk.regions.Region;

/**
 * Host settings from {@code config/aws-<profile>.yaml}. Both are optional and null when not set.
 */
public record AwsHostConfig(URI endpointOverride, Region region) {

  /** Loads and validates the profile's host config, reading files through {@code resources}. */
  public static AwsHostConfig load(Profile profile, Function<String, InputStream> resources) {
    throw new UnsupportedOperationException("not implemented");
  }
}
