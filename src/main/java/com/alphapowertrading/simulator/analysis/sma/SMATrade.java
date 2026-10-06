package com.alphapowertrading.simulator.analysis.sma;

import java.time.LocalDateTime;

/** One closed SMA mean-reversion trade. */
public record SMATrade(
    int entryIndex,
    int exitIndex,
    LocalDateTime entryDate,
    LocalDateTime exitDate,
    long entryPrice,
    long exitPrice,
    double grossPips,
    double transactionCostPips,
    double netPips,
    double maePips,
    double mfePips) {}
