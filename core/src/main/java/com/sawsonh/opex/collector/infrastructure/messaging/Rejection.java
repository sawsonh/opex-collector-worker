package com.sawsonh.opex.collector.infrastructure.messaging;

import com.sawsonh.opex.collector.application.port.in.RejectionCategory;

/** A categorised rejection; the detail names the failed field or rule, never its value. */
public record Rejection(RejectionCategory category, String detail) {}
