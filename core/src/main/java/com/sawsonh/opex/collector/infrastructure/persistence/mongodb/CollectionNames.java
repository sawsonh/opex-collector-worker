package com.sawsonh.opex.collector.infrastructure.persistence.mongodb;

/** The collection names, the same in every environment. */
public final class CollectionNames {
  public static final String RAW_GITHUB_PRS = "raw_github_prs";
  public static final String JOB_EXECUTIONS = "job_executions";
  public static final String TENANT_CONFIGURATIONS = "tenant_configurations";

  private CollectionNames() {}
}
