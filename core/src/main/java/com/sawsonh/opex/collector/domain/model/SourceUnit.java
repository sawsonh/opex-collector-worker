package com.sawsonh.opex.collector.domain.model;

/**
 * What fan-out tracks within one external source, normalised (for GitHub, lowercase owner/repo).
 */
public record SourceUnit(String key) {}
