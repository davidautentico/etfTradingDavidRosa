package com.alphapowertrading.simulator.analysis.sma;

import com.alphapowertrading.simulator.analysis.sma.walkforward.SMAMeanRevertingWalkForwardAnalyzer;
import com.alphapowertrading.simulator.analysis.sma.walkforward.WalkForwardResult;
import com.alphapowertrading.simulator.core.loader.MarketDataCsvLoader;
import com.alphapowertrading.simulator.core.market.MarketData;
import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.ApplicationContext;

/**
 * Single entry point for SMA walk-forward and portfolio analysis.
 */
@SpringBootApplication(scanBasePackages = "com.alphapowertrading.simulator")
public class SMAMeanRevertingRunner {

  private static final String DEFAULT_FILE = "data/local/EURUSD_5m.csv";

  public static void main(String[] args) throws Exception {
    String file = args.length == 0 ? DEFAULT_FILE : args[0];

    System.out.println("========================================");
    System.out.println("SMA Mean Reverting - Walk Forward + Portfolio");
    System.out.println("========================================");
    System.out.println("File: " + file);
    System.out.println();

    ApplicationContext context =
        SpringApplication.run(SMAMeanRevertingRunner.class, args);

    List<MarketDataCsvLoader> loaders =
        new ArrayList<>(context.getBeansOfType(MarketDataCsvLoader.class).values());

    MarketData marketData = loadMarketData(Path.of(file), loaders);

    System.out.println("Candles loaded: " + marketData.size());
    System.out.println();

    // Precompute reusable market metadata once. This avoids allocating the
    // same arrays for every parameter combination and walk-forward window.
    int[] localHours = calculateLocalHours(marketData);
    int[] smaLengths = {4, 8, 12, 16, 20, 28, 36, 44};
    java.util.Map<Integer, double[]> smaCache = new java.util.HashMap<>();
    for (int length : smaLengths) {
      smaCache.put(length, calculateSma(marketData, length));
    }

    SMAMeanRevertingWalkForwardAnalyzer analyzer =
        new SMAMeanRevertingWalkForwardAnalyzer(
            24,
            1,
            1,
            new int[] {6,12,18,24,30,36,42,48},
            new double[] {10, 20, 30, 40, 50, 60},
            new double[] {999999},
            new double[] {999},
            new int[] {4, 8, 12, 16, 24, 32},
            new double[] {0.75},
            50,
            2.0,
            1.20);

    long start = System.currentTimeMillis();

    List<WalkForwardResult> results = new ArrayList<>();

    for (int hour = 0; hour < 24; hour++) {
      System.out.printf("Walk-forward hour %02d...%n", hour);
      results.addAll(
          analyzer.analyzeHour(
              marketData, hour, 10000.0, 1.0, localHours, smaCache));
    }

    long elapsed = System.currentTimeMillis() - start;

    Path outputDirectory = Path.of("output/sma");
    Files.createDirectories(outputDirectory);

    SMAMeanRevertingPortfolioAnalysis.writeWalkForwardFiles(results, outputDirectory);
    SMAMeanRevertingPortfolioAnalysis.writePortfolioAnalysis(
        marketData, results, outputDirectory);

    System.out.println();
    System.out.println("========================================");
    System.out.println("Analysis completed");
    System.out.println("========================================");
    System.out.println("Walk-forward windows: " + results.size());
    System.out.println("Elapsed: " + elapsed + " ms");
    System.out.println("Output directory: " + outputDirectory.toAbsolutePath());
    System.out.println();
    System.out.println("Generated:");
    System.out.println("  walkforward_results.csv");
    System.out.println("  walkforward_summary.csv");
    System.out.println("  strategy_daily_returns.csv");
    System.out.println("  strategy_summary.csv");
    System.out.println("  correlation_matrix.csv");
    System.out.println("  portfolio_combinations.csv");
    System.out.println("  best_portfolios.csv");
    System.out.println("  best_portfolio_daily_returns.csv");
    System.out.println("  strategy_trades_oos.csv");
    System.out.println("  stop_loss_analysis.csv");
  }

  private static MarketData loadMarketData(
      Path file, List<MarketDataCsvLoader> loaders) throws IOException {

    String header;

    try (BufferedReader reader =
        Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
      header = reader.readLine();
    }

    if (header == null || header.isBlank()) {
      throw new IllegalArgumentException("CSV file is empty: " + file);
    }

    for (MarketDataCsvLoader loader : loaders) {
      if (loader.supports(header)) {
        System.out.println("CSV loader: " + loader.getClass().getSimpleName());
        return loader.load(file);
      }
    }

    throw new IllegalArgumentException("No CSV loader supports header: " + header);
  }
  private static int[] calculateLocalHours(MarketData marketData) {
    int[] hours = new int[marketData.size()];
    java.time.ZoneId zone = java.time.ZoneId.of("Europe/Madrid");
    for (int i = 0; i < marketData.size(); i++) {
      hours[i] = marketData.get(i).date()
          .atZone(java.time.ZoneOffset.UTC)
          .withZoneSameInstant(zone)
          .getHour();
    }
    return hours;
  }

  private static double[] calculateSma(MarketData marketData, int length) {
    double[] sma = new double[marketData.size()];
    if (marketData.size() <= length) {
      return sma;
    }

    long sum = 0L;
    for (int i = 0; i < length; i++) {
      sum += marketData.get(i).close();
    }

    for (int i = length; i < marketData.size(); i++) {
      sma[i] = (double) sum / length;
      sum -= marketData.get(i - length).close();
      sum += marketData.get(i).close();
    }
    return sma;
  }

}
