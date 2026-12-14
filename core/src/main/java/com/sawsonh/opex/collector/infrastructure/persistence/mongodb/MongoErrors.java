package com.sawsonh.opex.collector.infrastructure.persistence.mongodb;

import com.mongodb.MongoException;
import com.mongodb.MongoExecutionTimeoutException;
import com.mongodb.MongoNodeIsRecoveringException;
import com.mongodb.MongoNotPrimaryException;
import com.mongodb.MongoSocketException;
import com.mongodb.MongoTimeoutException;
import com.sawsonh.opex.collector.application.port.out.DataStoreUnavailableException;
import java.util.function.Supplier;

/**
 * Keeps driver exceptions inside the adapter. Only their type and code are kept, because their
 * messages can hold document values, host names and the database user.
 */
// @spec PER-ERR-001, PER-ERR-002
final class MongoErrors {

  private MongoErrors() {}

  static <T> T translating(Supplier<T> operation) {
    try {
      return operation.get();
    } catch (MongoException e) {
      String summary = e.getClass().getSimpleName() + ", code " + e.getCode();
      if (isUnavailable(e)) {
        throw new DataStoreUnavailableException("data store unavailable: " + summary, null);
      }
      throw new IllegalStateException("data store operation failed: " + summary);
    }
  }

  private static boolean isUnavailable(MongoException e) {
    return e instanceof MongoTimeoutException
        || e instanceof MongoExecutionTimeoutException
        || e instanceof MongoSocketException
        || e instanceof MongoNotPrimaryException
        || e instanceof MongoNodeIsRecoveringException;
  }
}
