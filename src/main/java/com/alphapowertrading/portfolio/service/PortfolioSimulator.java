package com.alphapowertrading.portfolio.service;

import com.alphapowertrading.portfolio.config.PortfolioProperties;
import com.alphapowertrading.portfolio.model.DailyReturnSeries;
import com.alphapowertrading.portfolio.model.PortfolioMonthResult;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class PortfolioSimulator {

  private final SharpeCalculator sharpeCalculator;
  private final PortfolioWeightCalculator weightCalculator;

  public PortfolioSimulator(
      SharpeCalculator sharpeCalculator, PortfolioWeightCalculator weightCalculator) {
    this.sharpeCalculator = sharpeCalculator;
    this.weightCalculator = weightCalculator;
  }

  public Result simulate(
      PortfolioProperties properties, Map<String, DailyReturnSeries> seriesBySymbol) {
    List<LocalDate> dates = allDates(seriesBySymbol, properties.startDate(), properties.endDate());
    if (dates.isEmpty()) {
      throw new IllegalArgumentException("No dates available for the configured portfolio");
    }

    Map<YearMonth, LocalDate> calculationDates = lastAvailableDateByMonth(dates);
    Map<String, Double> realWeights = new LinkedHashMap<>();
    Map<LocalDate, Double> portfolioReturns = new LinkedHashMap<>();
    List<PortfolioMonthResult> monthResults = new ArrayList<>();
    double pendingTransactionCost = 0.0;
    Map<String, Double> pendingWeights = null;

    for (int index = 0; index < dates.size(); index++) {
      LocalDate date = dates.get(index);

      if (pendingWeights != null) {
        realWeights = new LinkedHashMap<>(pendingWeights);
        pendingWeights = null;
      }

      double grossDailyReturn = 0.0;
      for (Map.Entry<String, Double> entry : realWeights.entrySet()) {
        grossDailyReturn += entry.getValue()
            * seriesBySymbol.get(entry.getKey()).dailyReturns().getOrDefault(date, 0.0);
      }

      double dailyReturn = grossDailyReturn - pendingTransactionCost;
      portfolioReturns.put(date, dailyReturn);
      pendingTransactionCost = 0.0;

      YearMonth month = YearMonth.from(date);
      if (date.equals(calculationDates.get(month))) {
        LocalDate trainingEnd = date;
        LocalDate trainingStart = month.minusMonths(properties.trainingMonths()).atDay(1);

        Map<String, Double> sharpes = new LinkedHashMap<>();
        for (Map.Entry<String, DailyReturnSeries> entry : seriesBySymbol.entrySet()) {
          sharpes.put(
              entry.getKey(),
              sharpeCalculator.calculate(
                  entry.getValue().dailyReturns(), trainingStart, trainingEnd));
        }

        Map<String, Double> targetWeights = weightCalculator.calculate(
            sharpes, properties.minimumWeight(), properties.weightPrecision());

        Map<String, Double> realBefore = realWeights.isEmpty()
            ? new LinkedHashMap<>(targetWeights)
            : new LinkedHashMap<>(realWeights);

        boolean rebalance = realWeights.isEmpty()
            || targetWeights.entrySet().stream()
                .anyMatch(entry -> Math.abs(entry.getValue() - realBefore.get(entry.getKey()))
                    >= properties.rebalanceThreshold());

        double turnover = 0.0;
        double transactionCost = 0.0;
        Map<String, Double> realAfter = new LinkedHashMap<>(realBefore);
        if (rebalance) {
          if (!realWeights.isEmpty()) {
            turnover = targetWeights.keySet().stream()
                .mapToDouble(symbol -> Math.abs(
                    targetWeights.get(symbol) - realBefore.get(symbol)))
                .sum();
            double tradedCapital = turnover / 2.0;
            transactionCost = tradedCapital
                * (properties.buyCost()
                    + properties.sellCost()
                    + properties.spreadSlippage());
          }
          realAfter = new LinkedHashMap<>(targetWeights);
          pendingWeights = new LinkedHashMap<>(realAfter);
          pendingTransactionCost = transactionCost;
        }

        monthResults.add(new PortfolioMonthResult(
            month,
            date,
            Map.copyOf(sharpes),
            Map.copyOf(targetWeights),
            Map.copyOf(realBefore),
            Map.copyOf(realAfter),
            rebalance,
            turnover,
            transactionCost));
      }

      if (!realWeights.isEmpty()) {
        realWeights = driftWeights(realWeights, date, seriesBySymbol, grossDailyReturn);
      }
    }

    return new Result(portfolioReturns, monthResults);
  }

  private static Map<String, Double> driftWeights(
      Map<String, Double> weights,
      LocalDate date,
      Map<String, DailyReturnSeries> seriesBySymbol,
      double portfolioReturn) {
    Map<String, Double> drifted = new LinkedHashMap<>();
    double denominator = 1.0 + portfolioReturn;
    for (Map.Entry<String, Double> entry : weights.entrySet()) {
      double assetReturn = seriesBySymbol.get(entry.getKey()).dailyReturns().getOrDefault(date, 0.0);
      drifted.put(entry.getKey(), entry.getValue() * (1.0 + assetReturn) / denominator);
    }
    return drifted;
  }

  private static Map<YearMonth, LocalDate> lastAvailableDateByMonth(List<LocalDate> dates) {
    Map<YearMonth, LocalDate> result = new LinkedHashMap<>();
    for (LocalDate date : dates) {
      result.put(YearMonth.from(date), date);
    }
    return result;
  }

  private static List<LocalDate> allDates(
      Map<String, DailyReturnSeries> seriesBySymbol, LocalDate startDate, LocalDate endDate) {
    return seriesBySymbol.values().stream()
        .flatMap(series -> series.dailyReturns().keySet().stream())
        .distinct()
        .filter(date -> startDate == null || !date.isBefore(startDate))
        .filter(date -> endDate == null || !date.isAfter(endDate))
        .sorted(Comparator.naturalOrder())
        .toList();
  }

  public record Result(
      Map<LocalDate, Double> portfolioReturns,
      List<PortfolioMonthResult> monthResults) {}
}
