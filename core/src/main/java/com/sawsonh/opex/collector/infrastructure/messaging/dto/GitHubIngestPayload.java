package com.sawsonh.opex.collector.infrastructure.messaging.dto;

/** The GitHub ingest payload, the JSON object inside {@code payloadString}. */
public record GitHubIngestPayload(String repoUrl) {}
