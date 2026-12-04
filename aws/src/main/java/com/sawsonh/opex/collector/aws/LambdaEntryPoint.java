package com.sawsonh.opex.collector.aws;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestStreamHandler;
import com.sawsonh.opex.collector.aws.messaging.DeadLetterSender;
import com.sawsonh.opex.collector.infrastructure.inbound.InboundDispatcher;
import com.sawsonh.opex.collector.infrastructure.inbound.WorkItemLease;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.function.Function;

/**
 * The Lambda handler: recognises an SQS event, {@code {"mode": "fan-out"}} or {@code {"mode":
 * "health-check"}} and calls the dispatcher.
 */
public final class LambdaEntryPoint implements RequestStreamHandler {

  private final InboundDispatcher dispatcher;
  private final DeadLetterSender deadLetters;
  private final Function<String, WorkItemLease> leases;

  /** Used by Lambda; the graph is built once per execution environment, during initialisation. */
  public LambdaEntryPoint() {
    this(Graph.WIRING.dispatcher(), Graph.WIRING.deadLetters(), Graph.WIRING.leases());
  }

  LambdaEntryPoint(
      InboundDispatcher dispatcher,
      DeadLetterSender deadLetters,
      Function<String, WorkItemLease> leases) {
    this.dispatcher = dispatcher;
    this.deadLetters = deadLetters;
    this.leases = leases;
  }

  @Override
  public void handleRequest(InputStream input, OutputStream output, Context context) {
    throw new UnsupportedOperationException("not implemented");
  }

  /** Holds the environment's graph; its static initialiser runs during Lambda initialisation. */
  private static final class Graph {
    static final AwsWiring WIRING = AwsWiring.fromEnvironment();
  }
}
