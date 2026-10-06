package com.alphapowertrading.simulator.core.broker;

import java.time.LocalDate;
import java.util.Map;
import java.util.TreeMap;

/**
 * Federal Funds Effective Rate proxy for historical leverage financing.
 *
 * <p>The embedded annual values are annual averages from the Federal Funds
 * Effective Rate series published by the Federal Reserve/FRED. They are a
 * historical proxy, not a broker margin schedule. A broker-specific spread
 * can be added separately through the simulator configuration.
 *
 * <p>The provider can later be replaced by a daily/monthly CSV-backed provider
 * without changing the broker or strategy APIs.
 */
public final class FedFundsRateProvider implements FinancingRateProvider {

    private static final Map<Integer, Double> ANNUAL_RATES = createAnnualRates();

    @Override
    public double annualRate(LocalDate date) {
        if (date == null) {
            return 0.0;
        }

        Double rate = ANNUAL_RATES.get(date.getYear());
        if (rate != null) {
            return rate;
        }

        if (date.getYear() > 2026) {
            return ANNUAL_RATES.get(2026);
        }

        return 0.0;
    }

    private static Map<Integer, Double> createAnnualRates() {
        TreeMap<Integer, Double> rates = new TreeMap<>();

        rates.put(1985, 0.0810);
        rates.put(1986, 0.0680);
        rates.put(1987, 0.0666);
        rates.put(1988, 0.0757);
        rates.put(1989, 0.0921);
        rates.put(1990, 0.0810);
        rates.put(1991, 0.0569);
        rates.put(1992, 0.0352);
        rates.put(1993, 0.0302);
        rates.put(1994, 0.0421);
        rates.put(1995, 0.0583);
        rates.put(1996, 0.0530);
        rates.put(1997, 0.0546);
        rates.put(1998, 0.0535);
        rates.put(1999, 0.0497);
        rates.put(2000, 0.0624);
        rates.put(2001, 0.0388);
        rates.put(2002, 0.0167);
        rates.put(2003, 0.0113);
        rates.put(2004, 0.0135);
        rates.put(2005, 0.0322);
        rates.put(2006, 0.0497);
        rates.put(2007, 0.0502);
        rates.put(2008, 0.0192);
        rates.put(2009, 0.0016);
        rates.put(2010, 0.0018);
        rates.put(2011, 0.0010);
        rates.put(2012, 0.0014);
        rates.put(2013, 0.0011);
        rates.put(2014, 0.0009);
        rates.put(2015, 0.0013);
        rates.put(2016, 0.0039);
        rates.put(2017, 0.0100);
        rates.put(2018, 0.0183);
        rates.put(2019, 0.0216);
        rates.put(2020, 0.0037);
        rates.put(2021, 0.0008);
        rates.put(2022, 0.0169);
        rates.put(2023, 0.0503);
        rates.put(2024, 0.0514);
        rates.put(2025, 0.0421);
        rates.put(2026, 0.0363);

        return Map.copyOf(rates);
    }
}
