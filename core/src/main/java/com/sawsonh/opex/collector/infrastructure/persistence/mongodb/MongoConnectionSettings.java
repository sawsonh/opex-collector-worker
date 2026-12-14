package com.sawsonh.opex.collector.infrastructure.persistence.mongodb;

/** The environment's Atlas access, from the shared MongoDB secret. Never printed. */
public record MongoConnectionSettings(String uri, String user, String password, String database) {
  @Override
  public String toString() {
    return "MongoConnectionSettings[database=" + database + ", uri=***, user=***, password=***]";
  }
}
