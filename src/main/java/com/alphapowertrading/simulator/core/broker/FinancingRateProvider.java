package com.alphapowertrading.simulator.core.broker;

import java.time.LocalDate;

/**
 * Supplies an annualized financing rate for a simulation date.
 */
@FunctionalInterface
public interface FinancingRateProvider {

    double annualRate(LocalDate date);

    static FinancingRateProvider zero() {
        return date -> 0.0;
    }
}
