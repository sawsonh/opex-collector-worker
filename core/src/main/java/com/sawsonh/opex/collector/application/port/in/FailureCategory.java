package com.sawsonh.opex.collector.application.port.in;

/** Why a work item failed transiently. */
public enum FailureCategory {
  UNEXPECTED,
  DATA_STORE_UNAVAILABLE,
  HANDOVER_FAILED,
  SOURCE_RATE_LIMITED,
  SOURCE_UNAVAILABLE,
  SOURCE_AUTH_FAILED
}
