package com.alphapowertrading.portfolio.cli;

import com.alphapowertrading.portfolio.config.PortfolioProperties;
import com.alphapowertrading.portfolio.loader.DailyReturnsCsvLoader;
import com.alphapowertrading.portfolio.model.DailyReturnSeries;
import com.alphapowertrading.portfolio.model.PortfolioMonthResult;
import com.alphapowertrading.portfolio.service.PortfolioCsvWriter;
import com.alphapowertrading.portfolio.service.PortfolioSimulator;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;

@Component
public class PortfolioRunner implements CommandLineRunner {

  private final PortfolioProperties properties;
  private final DailyReturnsCsvLoader loader;
  private final PortfolioSimulator simulator;
  private final PortfolioCsvWriter writer;

  public PortfolioRunner(
      PortfolioProperties properties,
      DailyReturnsCsvLoader loader,
      PortfolioSimulator simulator,
      PortfolioCsvWriter writer) {
    this.properties = properties;
    this.loader = loader;
    this.simulator = simulator;
    this.writer = writer;
  }

  @Override
  public void run(String... args) throws Exception {
    Path dataDirectory = Path.of(properties.dataDirectory());
    Map<String, DailyReturnSeries> series = new LinkedHashMap<>();

    for (PortfolioProperties.Asset asset : properties.assets()) {
      DailyReturnSeries loaded = loader.load(asset, dataDirectory);
      if (series.put(asset.symbol(), loaded) != null) {
        throw new IllegalArgumentException("Duplicate portfolio symbol: " + asset.symbol());
      }
      System.out.printf(
          "Loaded %-8s %-12s %6d daily returns%n",
          asset.symbol(), asset.strategy(), loaded.dailyReturns().size());
    }

    PortfolioSimulator.Result result = simulator.simulate(properties, series);
    writer.write(properties, result);

    System.out.println();
    System.out.println("================ PORTFOLIO ================");
    System.out.printf("Assets: %d%n", properties.assets().size());
    System.out.printf("Training window: %d months%n", properties.trainingMonths());
    System.out.printf("Rebalance threshold: %.1f%%%n", properties.rebalanceThreshold() * 100.0);
    System.out.printf("Monthly decisions: %d%n", result.monthResults().size());
    System.out.printf("Allocation capital: %.2f%n", properties.allocationCapital());
    System.out.printf(
        "Rebalances: %d%n",
        result.monthResults().stream().filter(PortfolioMonthResult -> PortfolioMonthResult.rebalance()).count());

    if (!result.monthResults().isEmpty()) {
      PortfolioMonthResult latestMonth = result.monthResults().get(result.monthResults().size() - 1);
      System.out.println();
      System.out.printf("Latest month: %s%n", latestMonth.month());
      System.out.printf("Calculation date: %s%n", latestMonth.calculationDate());
      System.out.printf("Weights changed: %s%n", latestMonth.rebalance() ? "YES" : "NO");
      System.out.println("Asset weights and Sharpe used for calculation:");
      System.out.println("  Symbol     Sharpe      Target    Nominal      Real before    Real after");
      latestMonth.targetWeights().forEach(
          (symbol, targetWeight) ->
              System.out.printf(
                  "  %-8s %8.4f    %6.1f%%   %10.2f    %6.1f%%       %6.1f%%%n",
                  symbol,
                  latestMonth.sharpes().get(symbol),
                  targetWeight * 100.0,
                  properties.allocationCapital() * targetWeight,
                  latestMonth.realWeightsBefore().get(symbol) * 100.0,
                  latestMonth.realWeightsAfter().get(symbol) * 100.0));
    }

    System.out.println("============================================");
    System.out.println("Output: " + Path.of(properties.outputDirectory()).toAbsolutePath());
  }
}
