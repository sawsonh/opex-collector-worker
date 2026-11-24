package com.sawsonh.opex.collector.application.port.out;

/** What {@code recordCollecting} found. */
public sealed interface CollectingOutcome {

  /** The chain is recorded as collecting, or was already collected. */
  record Started(boolean alreadyCollected) implements CollectingOutcome {}

  /** The correlation ID already names a different chain; nothing was changed. */
  record Conflict() implements CollectingOutcome {}
}
