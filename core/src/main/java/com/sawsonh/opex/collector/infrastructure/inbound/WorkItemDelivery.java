package com.sawsonh.opex.collector.infrastructure.inbound;

/** One received work-item message, independent of the transport. */
public record WorkItemDelivery(String body, String messageId, int attempt, WorkItemLease lease) {}
