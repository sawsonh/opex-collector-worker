package com.sawsonh.opex.collector.application.port.in;

/** Why a work item can never succeed. */
public enum RejectionCategory {
  ENVELOPE_UNPARSEABLE,
  INVALID_TENANT,
  WRONG_JOB_TYPE,
  UNKNOWN_COLLECTOR,
  INVALID_PERIOD,
  INVALID_PAYLOAD,
  CORRELATION_ID_CONFLICT,
  SOURCE_UNIT_NOT_FOUND,
  SOURCE_UNIT_MOVED,
  SEARCH_LIMIT_EXCEEDED
}
