package com.sawsonh.opex.collector.aws;

import com.sawsonh.opex.collector.aws.messaging.DeadLetterSender;
import com.sawsonh.opex.collector.infrastructure.inbound.InboundDispatcher;
import com.sawsonh.opex.collector.infrastructure.inbound.WorkItemLease;
import java.io.InputStream;
import java.util.Map;
import java.util.function.Function;

/** The AWS host's composition root. Building it makes no AWS call and reads no secret. */
public final class AwsWiring {

  /** Builds from {@code System.getenv()} and the classpath's config files. */
  public static AwsWiring fromEnvironment() {
    throw new UnsupportedOperationException("not implemented");
  }

  AwsWiring(Map<String, String> env, Function<String, InputStream> resources) {
    throw new UnsupportedOperationException("not implemented");
  }

  public InboundDispatcher dispatcher() {
    throw new UnsupportedOperationException("not implemented");
  }

  public DeadLetterSender deadLetters() {
    throw new UnsupportedOperationException("not implemented");
  }

  /** A lease for a received message, from its receipt handle. */
  public Function<String, WorkItemLease> leases() {
    throw new UnsupportedOperationException("not implemented");
  }
}
