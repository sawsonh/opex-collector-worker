package com.sawsonh.opex.collector.aws.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.ChangeMessageVisibilityRequest;
import software.amazon.awssdk.services.sqs.model.ChangeMessageVisibilityResponse;

class SqsWorkItemLeaseTest {

  static final String QUEUE = "https://sqs.eu-west-1.amazonaws.com/000000000000/collector";

  static final class FakeSqs implements SqsClient {
    final List<ChangeMessageVisibilityRequest> changes = new ArrayList<>();
    boolean fail;

    @Override
    public ChangeMessageVisibilityResponse changeMessageVisibility(
        ChangeMessageVisibilityRequest request) {
      changes.add(request);
      if (fail) {
        throw SdkClientException.create("receipt handle expired");
      }
      return ChangeMessageVisibilityResponse.builder().build();
    }

    @Override
    public String serviceName() {
      return "sqs";
    }

    @Override
    public void close() {}
  }

  final FakeSqs sqs = new FakeSqs();

  // @spec AWS-LEASE-001
  @ParameterizedTest
  @CsvSource({
    "PT0S, 0",
    "PT0.001S, 1",
    "PT1.2S, 2",
    "PT1M, 60",
    "PT4M, 240",
    "PT12H, 43200",
    "PT13H, 43200",
    "PT-5S, 0"
  })
  void setsTheVisibilityRoundedUpAndWithinRange(Duration delay, int seconds) {
    new SqsWorkItemLease(sqs, QUEUE, "rh-1").setRetryDelay(delay);
    assertThat(sqs.changes)
        .singleElement()
        .satisfies(
            r -> {
              assertThat(r.queueUrl()).isEqualTo(QUEUE);
              assertThat(r.receiptHandle()).isEqualTo("rh-1");
              assertThat(r.visibilityTimeout()).isEqualTo(seconds);
            });
  }

  // @spec AWS-LEASE-001
  @Test
  void throwsAnSdkError() {
    sqs.fail = true;
    assertThatThrownBy(
            () -> new SqsWorkItemLease(sqs, QUEUE, "rh-1").setRetryDelay(Duration.ofMinutes(1)))
        .isInstanceOf(SdkClientException.class);
  }
}
