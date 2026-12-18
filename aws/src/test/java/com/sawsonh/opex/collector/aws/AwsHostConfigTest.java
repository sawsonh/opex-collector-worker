package com.sawsonh.opex.collector.aws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sawsonh.opex.collector.wiring.ConfigurationException;
import com.sawsonh.opex.collector.wiring.Profile;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import software.amazon.awssdk.regions.Region;

class AwsHostConfigTest {

  static Function<String, InputStream> serving(String file, String yaml) {
    return name ->
        name.equals(file) ? new ByteArrayInputStream(yaml.getBytes(StandardCharsets.UTF_8)) : null;
  }

  static AwsHostConfig loadQa(String yaml) {
    return AwsHostConfig.load(Profile.QA, serving("config/aws-qa.yaml", yaml));
  }

  static Function<String, InputStream> classpath() {
    return name -> AwsHostConfigTest.class.getClassLoader().getResourceAsStream(name);
  }

  // @spec AWS-WIR-003
  @Test
  void readsBothOptionalKeys() {
    assertThat(loadQa("endpointOverride: http://localhost:4566\nregion: eu-west-1\n"))
        .isEqualTo(new AwsHostConfig(URI.create("http://localhost:4566"), Region.EU_WEST_1));
  }

  // @spec AWS-WIR-003
  @ParameterizedTest
  @ValueSource(strings = {"", "{}\n", "# no overrides\n"})
  void acceptsAFileWithNoOverrides(String yaml) {
    assertThat(loadQa(yaml)).isEqualTo(new AwsHostConfig(null, null));
  }

  // @spec AWS-WIR-003
  @Test
  void stopsStartUpOnAnUnknownKey() {
    assertThatThrownBy(() -> loadQa("queueUrl: http://localhost:4566/q\n"))
        .isInstanceOf(ConfigurationException.class)
        .hasMessageContaining("queueUrl")
        .hasMessageContaining("aws-qa.yaml");
  }

  // @spec AWS-WIR-003
  @ParameterizedTest
  @ValueSource(strings = {"not a url", "localhost:4566", "/relative", "ftp://localhost:4566"})
  void stopsStartUpOnAMalformedEndpoint(String value) {
    assertThatThrownBy(() -> loadQa("endpointOverride: \"" + value + "\"\n"))
        .isInstanceOf(ConfigurationException.class)
        .hasMessageContaining("endpointOverride");
  }

  // @spec AWS-WIR-003
  @ParameterizedTest
  @ValueSource(strings = {"mars-north-1", "EU-WEST-1", "eu_west_1", "\"\""})
  void stopsStartUpOnAnUnknownRegion(String value) {
    assertThatThrownBy(() -> loadQa("region: " + value + "\n"))
        .isInstanceOf(ConfigurationException.class)
        .hasMessageContaining("region");
  }

  // @spec AWS-WIR-003
  @Test
  void stopsStartUpOnAMissingOrUnreadableFile() {
    assertThatThrownBy(() -> AwsHostConfig.load(Profile.QA, name -> null))
        .isInstanceOf(ConfigurationException.class)
        .hasMessageContaining("aws-qa.yaml");
    assertThatThrownBy(() -> loadQa("region: [unclosed"))
        .isInstanceOf(ConfigurationException.class)
        .hasMessageContaining("aws-qa.yaml");
  }

  // @spec AWS-WIR-003, AWS-WIR-005
  @Test
  void localPointsAtMiniStackAndLeavesTheRegionToAwsRegion() {
    AwsHostConfig local = AwsHostConfig.load(Profile.LOCAL, classpath());
    assertThat(local.endpointOverride()).isNotNull();
    assertThat(local.endpointOverride().getHost()).isIn("localhost", "127.0.0.1");
    assertThat(local.region()).isNull();
  }

  // @spec AWS-WIR-003
  @ParameterizedTest
  @EnumSource(
      value = Profile.class,
      names = {"QA", "PROD"})
  void deployedProfilesOverrideNothing(Profile profile) {
    assertThat(AwsHostConfig.load(profile, classpath())).isEqualTo(new AwsHostConfig(null, null));
  }
}
