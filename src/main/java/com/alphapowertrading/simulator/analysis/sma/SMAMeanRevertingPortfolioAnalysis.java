package com.alphapowertrading.simulator.analysis.sma;

import com.alphapowertrading.simulator.analysis.sma.walkforward.WalkForwardResult;
import com.alphapowertrading.simulator.core.market.Candle;
import com.alphapowertrading.simulator.core.market.MarketData;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Builds date-aligned OOS daily returns from the selected walk-forward parameters
 * and searches diversified combinations of hourly strategies.
 */
public final class SMAMeanRevertingPortfolioAnalysis {

  private static final ZoneId MADRID_ZONE = ZoneId.of("Europe/Madrid");
  private static final double INITIAL_EQUITY = 10000.0;
  private static final double PIP_VALUE = 1.0;
  private static final SMAMeanRevertingAnalyzer TRADE_ANALYZER = new SMAMeanRevertingAnalyzer();

  private static final int MIN_STRATEGY_TRADES = 50;
  private static final int MIN_COMBINED_TRADES = 500;
  private static final int MAX_CANDIDATES = 10;
  private static final int MAX_STRATEGIES = 5;
  private static final int WEIGHT_STEP = 5;
  private static final int TOP_PORTFOLIOS_TO_EVALUATE_DD = 100;

  private SMAMeanRevertingPortfolioAnalysis() {}

  public static void writeWalkForwardFiles(
      List<WalkForwardResult> results, Path outputDirectory) throws IOException {
        writeWalkForwardResults(results, outputDirectory.resolve("walkforward_results.csv"));
        writeWalkForwardSummary(results, outputDirectory.resolve("walkforward_summary.csv"));
  }

  public static void writePortfolioAnalysis(
      MarketData marketData,
      List<WalkForwardResult> wfResults,
      Path outputDirectory) throws IOException {

    List<LocalDate> dates = buildDates(marketData, wfResults);
    Map<Integer, Map<LocalDate, Double>> dailyByHour = new LinkedHashMap<>();
    Map<Integer, Integer> tradesByHour = new LinkedHashMap<>();

    for (int hour = 0; hour < 24; hour++) {
      dailyByHour.put(hour, new HashMap<>());
      tradesByHour.put(hour, 0);
    }

    /*
     * Each WF window is non-overlapping. For every OOS window we replay
     * the selected parameters and store each closed trade on its exit date.
     */
    for (WalkForwardResult wf : wfResults) {
      int hour = wf.hour();
      DailySimulationResult daily =
          simulateDaily(marketData, wf.parameters(), wf.oosStart(), wf.oosEnd(), hour);

      Map<LocalDate, Double> target = dailyByHour.get(hour);
      for (Map.Entry<LocalDate, Double> entry : daily.pipsByDate().entrySet()) {
        target.merge(entry.getKey(), entry.getValue(), Double::sum);
      }
      tradesByHour.merge(hour, daily.trades(), Integer::sum);
    }

        writeDailyReturnsCsv(dates, dailyByHour, outputDirectory.resolve("strategy_daily_returns.csv"));
    writeStrategySummary(
                dates, dailyByHour, tradesByHour, outputDirectory.resolve("strategy_summary.csv"));

    List<Integer> candidates = selectCandidates(dates, dailyByHour, tradesByHour);

    System.out.println("Calculating correlation matrix...");
    CorrelationData correlationData =
        calculateCorrelationData(dates, candidates, dailyByHour);
    System.out.println("Finished calculating correlation matrix.");
    writeCorrelationCsv(
        candidates, correlationData, outputDirectory.resolve("correlation_matrix.csv"));

    System.out.println("Calculating portfolio combinations...");
    List<PortfolioResult> portfolios =
        searchPortfolios(
            dates, candidates, tradesByHour, correlationData);
    System.out.println("Finished calculating portfolio combinations.");

    writePortfolioCombinations(
                portfolios, outputDirectory.resolve("portfolio_combinations.csv"));

    List<PortfolioResult> best =
        portfolios.subList(0, Math.min(TOP_PORTFOLIOS_TO_EVALUATE_DD, portfolios.size()));

    for (PortfolioResult p : best) {
      p.maxDrawdownPips = calculateMaxDrawdown(p, dates, dailyByHour);
    }

    best.sort(
        Comparator.comparingDouble((PortfolioResult p) -> p.sharpe)
            .reversed()
            .thenComparingDouble(p -> p.maxDrawdownPips));

        writeBestPortfolios(best, outputDirectory.resolve("best_portfolios.csv"));

    if (!best.isEmpty()) {
      writeBestPortfolioDailyReturns(
          best.get(0), dates, dailyByHour,
                    outputDirectory.resolve("best_portfolio_daily_returns.csv"));
    }

    writeTradeDiagnostics(marketData, wfResults, outputDirectory);
  }


  /**
   * Writes the selected OOS trades and a fixed-parameter OOS stop-loss sweep.
   *
   * <p>The stop-loss sweep is intentionally not re-optimized in-sample: each
   * OOS window keeps the parameters selected by the original walk-forward run
   * and only the SL is changed. This avoids using OOS results to select the SL.
   */
  private static void writeTradeDiagnostics(
      MarketData marketData,
      List<WalkForwardResult> wfResults,
      Path outputDirectory) throws IOException {

    int[] localHours = calculateLocalHours(marketData);
    Map<Integer, double[]> smaCache = new HashMap<>();
    for (WalkForwardResult wf : wfResults) {
      int length = wf.parameters().smaLength();
      if (!smaCache.containsKey(length)) {
        smaCache.put(length, calculateSma(marketData, length));
      }
    }

        Path tradesFile = outputDirectory.resolve("strategy_trades_oos.csv");
    try (BufferedWriter writer =
        Files.newBufferedWriter(tradesFile, StandardCharsets.UTF_8)) {

      writer.write(
          "window,hour,smaLength,distancePips,tpPips,slPips,exitAfterCandles,"
              + "entryDate,exitDate,entryPrice,exitPrice,grossPips,"
              + "transactionCostPips,netPips,MAE,MFE");
      writer.newLine();
      System.out.printf("Writing %s ...%n", tradesFile.getFileName());
      long tradeRows = 0;
      int wfDone = 0;

      for (WalkForwardResult wf : wfResults) {
        SMAMeanRevertingParameters p = wf.parameters();
        int start = findFirstIndexAtOrAfter(marketData, wf.oosStart());
        int end = findFirstIndexAtOrAfter(marketData, wf.oosEnd());
        if (start < 0 || end < 0 || start >= end) {
          continue;
        }

        List<SMATrade> trades =
            TRADE_ANALYZER.analyzeTrades(
                marketData, p, start, end - 1, localHours, smaCache.get(p.smaLength()));

        for (SMATrade trade : trades) {
          writer.write(
              String.format(
                  java.util.Locale.US,
                  "%d,%d,%d,%.4f,%.4f,%.4f,%d,%s,%s,%d,%d,%.6f,%.6f,%.6f,%.6f,%.6f",
                  wf.windowNumber(),
                  wf.hour(),
                  p.smaLength(),
                  p.distancePips(),
                  p.tpPips(),
                  p.slPips(),
                  p.exitAfterCandles(),
                  trade.entryDate(),
                  trade.exitDate(),
                  trade.entryPrice(),
                  trade.exitPrice(),
                  trade.grossPips(),
                  trade.transactionCostPips(),
                  trade.netPips(),
                  trade.maePips(),
                  trade.mfePips()));
          writer.newLine();
          tradeRows++;
          if (tradeRows % 1000 == 0) {
            System.out.printf("  %s: %,d trades written (WF window %d/%d)%n",
                tradesFile.getFileName(), tradeRows, wfDone + 1, wfResults.size());
          }
        }
        wfDone++;
        if (wfDone % 10 == 0 || wfDone == wfResults.size()) {
          System.out.printf("  %s: WF windows %d/%d, %,d trades%n",
              tradesFile.getFileName(), wfDone, wfResults.size(), tradeRows);
        }
      }
      System.out.printf("Finished %s: %,d rows%n", tradesFile.getFileName(), tradeRows);
    }

    double[] stopLosses = {999999.0, 5, 10, 15, 20, 25, 30, 35, 40, 50, 60};
        Path slFile = outputDirectory.resolve("stop_loss_analysis.csv");

    try (BufferedWriter writer =
        Files.newBufferedWriter(slFile, StandardCharsets.UTF_8)) {

      writer.write(
          "hour,slPips,trades,winningTrades,winRate,grossProfitPips,grossLossPips,"
              + "netPips,profitFactor,meanPipsPerTrade,sharpe,maxDrawdownPips,operationsPerYear");
      writer.newLine();
      System.out.printf("Writing %s ...%n", slFile.getFileName());
      int slRows = 0;

      for (int hour = 0; hour < 24; hour++) {
        List<WalkForwardResult> hourResults = new ArrayList<>();
        for (WalkForwardResult wf : wfResults) {
          if (wf.hour() == hour) {
            hourResults.add(wf);
          }
        }
        if (hourResults.isEmpty()) {
          continue;
        }

        int slIndex = 0;
        for (double sl : stopLosses) {
          List<Double> returns = new ArrayList<>();
          Map<LocalDate, Double> daily = new HashMap<>();
          int winning = 0;
          int tradesCount = 0;
          double grossProfit = 0.0;
          double grossLoss = 0.0;
          double netPips = 0.0;
          LocalDateTime first = null;
          LocalDateTime last = null;

          for (WalkForwardResult wf : hourResults) {
            SMAMeanRevertingParameters base = wf.parameters();
            SMAMeanRevertingParameters adjusted =
                new SMAMeanRevertingParameters(
                    base.smaLength(),
                    base.distancePips(),
                    base.tpPips(),
                    sl,
                    base.exitAfterCandles(),
                    base.transactionCostPips(),
                    base.tradingHours());

            int start = findFirstIndexAtOrAfter(marketData, wf.oosStart());
            int end = findFirstIndexAtOrAfter(marketData, wf.oosEnd());
            if (start < 0 || end < 0 || start >= end) {
              continue;
            }

            List<SMATrade> trades =
                TRADE_ANALYZER.analyzeTrades(
                    marketData,
                    adjusted,
                    start,
                    end - 1,
                    localHours,
                    smaCache.get(adjusted.smaLength()));

            for (SMATrade trade : trades) {
              double value = trade.netPips();
              returns.add(value);
              daily.merge(trade.exitDate().toLocalDate(), value, Double::sum);
              tradesCount++;
              netPips += value;
              if (value > 0.0) {
                winning++;
                grossProfit += value;
              } else if (value < 0.0) {
                grossLoss -= value;
              }
              if (first == null || trade.entryDate().isBefore(first)) {
                first = trade.entryDate();
              }
              if (last == null || trade.exitDate().isAfter(last)) {
                last = trade.exitDate();
              }
            }
          }

          double pf = grossLoss == 0.0
              ? (grossProfit > 0.0 ? Double.POSITIVE_INFINITY : 0.0)
              : grossProfit / grossLoss;

          double mean = returns.isEmpty() ? 0.0 : netPips / returns.size();
          double sharpe = calculateTradeSharpe(returns);
          double maxDd = calculateTradeDrawdown(returns);

          double years = 0.0;
          if (first != null && last != null) {
            years = java.time.Duration.between(first, last).toSeconds()
                / (365.25 * 24.0 * 60.0 * 60.0);
          }
          double opsPerYear = years > 0.0 ? tradesCount / years : 0.0;

          writer.write(
              String.format(
                  java.util.Locale.US,
                  "%d,%.2f,%d,%d,%.4f,%.6f,%.6f,%.6f,%.6f,%.6f,%.6f,%.6f,%.4f",
                  hour,
                  sl,
                  tradesCount,
                  winning,
                  tradesCount == 0 ? 0.0 : winning * 100.0 / tradesCount,
                  grossProfit,
                  grossLoss,
                  netPips,
                  pf,
                  mean,
                  sharpe,
                  maxDd,
                  opsPerYear));
          writer.newLine();
          slRows++;
          slIndex++;
          System.out.printf("  %s: hour %02d, SL %s (%d/%d), %,d rows%n",
              slFile.getFileName(), hour, formatStopLoss(sl), slIndex, stopLosses.length, slRows);
        }
      }
      System.out.printf("Finished %s: %,d rows%n", slFile.getFileName(), slRows);
    }
  }

  private static String formatStopLoss(double sl) {
    return sl >= 999999.0 ? "NONE" : String.format(java.util.Locale.US, "%.0f", sl);
  }

  private static double calculateTradeSharpe(List<Double> returns) {
    if (returns.size() < 2) {
      return 0.0;
    }
    double mean = 0.0;
    for (double value : returns) {
      mean += value;
    }
    mean /= returns.size();

    double variance = 0.0;
    for (double value : returns) {
      double d = value - mean;
      variance += d * d;
    }
    variance /= returns.size() - 1;
    double std = Math.sqrt(variance);
    return std == 0.0 ? 0.0 : mean / std * Math.sqrt(252.0);
  }

  private static double calculateTradeDrawdown(List<Double> returns) {
    double equity = 0.0;
    double peak = 0.0;
    double maxDd = 0.0;
    for (double value : returns) {
      equity += value;
      peak = Math.max(peak, equity);
      maxDd = Math.max(maxDd, peak - equity);
    }
    return maxDd;
  }

  private static List<LocalDate> buildDates(
      MarketData marketData, List<WalkForwardResult> results) {

    LocalDate start = null;
    LocalDate end = null;

    for (WalkForwardResult r : results) {
      LocalDate s = r.oosStart().toLocalDate();
      LocalDate e = r.oosEnd().toLocalDate().minusDays(1);
      if (start == null || s.isBefore(start)) {
        start = s;
      }
      if (end == null || e.isAfter(end)) {
        end = e;
      }
    }

    List<LocalDate> dates = new ArrayList<>();
    if (start == null || end == null) {
      return dates;
    }

    for (LocalDate d = start; !d.isAfter(end); d = d.plusDays(1)) {
      dates.add(d);
    }
    return dates;
  }

  private static DailySimulationResult simulateDaily(
      MarketData marketData,
      SMAMeanRevertingParameters parameters,
      LocalDateTime start,
      LocalDateTime end,
      int hour) {

    int startIndex = findFirstIndexAtOrAfter(marketData, start);
    int endIndex = findFirstIndexAtOrAfter(marketData, end);

    Map<LocalDate, Double> daily = new HashMap<>();
    if (startIndex < 0 || endIndex < 0 || startIndex >= endIndex) {
      return new DailySimulationResult(daily, 0);
    }

    int[] localHours = calculateLocalHours(marketData);
    double[] sma = calculateSma(marketData, parameters.smaLength());

    long distance = Math.round(parameters.distancePips() * 10.0);
    long tpDistance = Math.round(parameters.tpPips() * 10.0);
    long slDistance = Math.round(parameters.slPips() * 10.0);
    double cost = parameters.transactionCostPips();

    Position[] positions = new Position[3];
    int trades = 0;

    for (int index = startIndex; index < endIndex; index++) {
      Candle candle = marketData.get(index);

      for (int slot = 0; slot < positions.length; slot++) {
        Position p = positions[slot];
        if (p == null) {
          continue;
        }

        long exit = findExitPrice(candle, index, sma, p);
        if (exit == Long.MIN_VALUE) {
          continue;
        }

        double netPips = (p.entry - exit) / 10.0 - cost;
        LocalDate exitDate = candle.date().toLocalDate();
        daily.merge(exitDate, netPips, Double::sum);
        positions[slot] = null;
        trades++;
      }

      if (localHours[index] != hour || index < parameters.smaLength()) {
        continue;
      }

      long entryLevel = Math.round(sma[index]) + distance;
      if (candle.open() < entryLevel) {
        continue;
      }

      int slot = -1;
      for (int i = 0; i < positions.length; i++) {
        if (positions[i] == null) {
          slot = i;
          break;
        }
      }
      if (slot < 0) {
        continue;
      }

      Position p = new Position();
      p.entry = candle.open();
      p.tp = p.entry - tpDistance;
      p.sl = p.entry + slDistance;
      p.maximumIndex = index + parameters.exitAfterCandles();
      positions[slot] = p;
    }

    return new DailySimulationResult(daily, trades);
  }

  private static long findExitPrice(
      Candle candle, int index, double[] sma, Position p) {

    long open = candle.open();

    if (open >= p.sl) {
      return open;
    }
    if (candle.high() >= p.sl) {
      return p.sl;
    }
    if (open <= p.tp) {
      return open;
    }
    if (candle.low() <= p.tp) {
      return p.tp;
    }
    if (open < sma[index]) {
      return open;
    }
    if (index >= p.maximumIndex) {
      return open;
    }

    return Long.MIN_VALUE;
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

  private static int[] calculateLocalHours(MarketData marketData) {
    int[] hours = new int[marketData.size()];
    for (int i = 0; i < marketData.size(); i++) {
      hours[i] =
          marketData.get(i).date()
              .atZone(ZoneOffset.UTC)
              .withZoneSameInstant(MADRID_ZONE)
              .getHour();
    }
    return hours;
  }

  private static int findFirstIndexAtOrAfter(MarketData marketData, LocalDateTime date) {
    int low = 0;
    int high = marketData.size() - 1;
    int result = -1;

    while (low <= high) {
      int middle = (low + high) >>> 1;
      if (!marketData.get(middle).date().isBefore(date)) {
        result = middle;
        high = middle - 1;
      } else {
        low = middle + 1;
      }
    }
    return result;
  }

  private static List<Integer> selectCandidates(
      List<LocalDate> dates,
      Map<Integer, Map<LocalDate, Double>> dailyByHour,
      Map<Integer, Integer> tradesByHour) {

    List<Integer> hours = new ArrayList<>();
    for (int hour = 0; hour < 24; hour++) {
      if (tradesByHour.get(hour) >= MIN_STRATEGY_TRADES) {
        hours.add(hour);
      }
    }

    hours.sort(
        Comparator.comparingDouble(
                (Integer h) -> calculateSharpe(dates, dailyByHour.get(h)))
            .reversed());

    if (hours.size() > MAX_CANDIDATES) {
      return new ArrayList<>(hours.subList(0, MAX_CANDIDATES));
    }
    return hours;
  }

  private static List<PortfolioResult> searchPortfolios(
      List<LocalDate> dates,
      List<Integer> candidates,
      Map<Integer, Integer> tradesByHour,
      CorrelationData correlationData) {

    List<PortfolioResult> results = new ArrayList<>();

    for (int size = 1; size <= Math.min(MAX_STRATEGIES, candidates.size()); size++) {
      int[] selected = new int[size];
      generateCombinations(
          candidates, 0, selected, 0, tradesByHour, correlationData, results);
    }

    results.sort(Comparator.comparingDouble((PortfolioResult p) -> p.sharpe).reversed());
    return results;
  }

  private static void generateCombinations(
      List<Integer> candidates,
      int start,
      int[] selected,
      int depth,
      Map<Integer, Integer> tradesByHour,
      CorrelationData correlationData,
      List<PortfolioResult> results) {

    if (depth == selected.length) {
      generateWeights(
          selected, 0, 100, new int[selected.length],
          tradesByHour, correlationData, results);
      return;
    }

    for (int i = start; i <= candidates.size() - (selected.length - depth); i++) {
      selected[depth] = candidates.get(i);
      generateCombinations(
          candidates, i + 1, selected, depth + 1,
          tradesByHour, correlationData, results);
    }
  }

  private static void generateWeights(
      int[] hours,
      int depth,
      int remaining,
      int[] weights,
      Map<Integer, Integer> tradesByHour,
      CorrelationData correlationData,
      List<PortfolioResult> results) {

    if (depth == weights.length - 1) {
      if (remaining < WEIGHT_STEP || remaining % WEIGHT_STEP != 0) {
        return;
      }

      weights[depth] = remaining;
      int trades = 0;
      for (int hour : hours) {
        trades += tradesByHour.get(hour);
      }
      if (trades < MIN_COMBINED_TRADES) {
        return;
      }

      double[] means = new double[hours.length];
      double[][] covariance = new double[hours.length][hours.length];

      for (int i = 0; i < hours.length; i++) {
        int indexI = correlationData.indexByHour().get(hours[i]);
        means[i] = correlationData.means()[indexI];
        for (int j = 0; j < hours.length; j++) {
          int indexJ = correlationData.indexByHour().get(hours[j]);
          covariance[i][j] = correlationData.covariance()[indexI][indexJ];
        }
      }

      double[] w = new double[weights.length];
      for (int i = 0; i < weights.length; i++) {
        w[i] = weights[i] / 100.0;
      }

      double mean = 0.0;
      for (int i = 0; i < w.length; i++) {
        mean += w[i] * means[i];
      }

      double variance = 0.0;
      for (int i = 0; i < w.length; i++) {
        for (int j = 0; j < w.length; j++) {
          variance += w[i] * w[j] * covariance[i][j];
        }
      }

      double std = Math.sqrt(Math.max(variance, 0.0));
      double sharpe = std == 0.0 ? 0.0 : mean / std * Math.sqrt(252.0);

      PortfolioResult p =
          new PortfolioResult(
              Arrays.copyOf(hours, hours.length),
              Arrays.copyOf(weights, weights.length),
              trades,
              mean * 252.0,
              std * Math.sqrt(252.0),
              sharpe,
              0.0);
      results.add(p);
      return;
    }

    for (int weight = WEIGHT_STEP;
        weight <= remaining - WEIGHT_STEP * (weights.length - depth - 1);
        weight += WEIGHT_STEP) {
      weights[depth] = weight;
      generateWeights(
          hours, depth + 1, remaining - weight, weights,
          tradesByHour, correlationData, results);
    }
  }

  private static double meanReturn(
      List<LocalDate> dates, Map<LocalDate, Double> daily) {

    if (dates.isEmpty()) {
      return 0.0;
    }

    double sum = 0.0;
    for (LocalDate date : dates) {
      sum += daily.getOrDefault(date, 0.0) / INITIAL_EQUITY;
    }
    return sum / dates.size();
  }

  private static double covariance(
      List<LocalDate> dates,
      Map<LocalDate, Double> a,
      Map<LocalDate, Double> b) {

    if (dates.size() < 2) {
      return 0.0;
    }

    double meanA = meanReturn(dates, a);
    double meanB = meanReturn(dates, b);
    double sum = 0.0;

    for (LocalDate date : dates) {
      double x = a.getOrDefault(date, 0.0) / INITIAL_EQUITY - meanA;
      double y = b.getOrDefault(date, 0.0) / INITIAL_EQUITY - meanB;
      sum += x * y;
    }
    return sum / (dates.size() - 1);
  }

  private static double calculateSharpe(
      List<LocalDate> dates, Map<LocalDate, Double> daily) {

    if (dates.size() < 2) {
      return 0.0;
    }

    double mean = meanReturn(dates, daily);
    double variance = covariance(dates, daily, daily);
    double std = Math.sqrt(Math.max(variance, 0.0));

    return std == 0.0 ? 0.0 : mean / std * Math.sqrt(252.0);
  }

  private static double calculateMaxDrawdown(
      PortfolioResult p,
      List<LocalDate> dates,
      Map<Integer, Map<LocalDate, Double>> dailyByHour) {

    double equity = INITIAL_EQUITY;
    double peak = INITIAL_EQUITY;
    double maxDd = 0.0;

    for (LocalDate date : dates) {
      double dayPips = 0.0;
      for (int i = 0; i < p.hours.length; i++) {
        dayPips +=
            p.weights[i] / 100.0
                * dailyByHour.get(p.hours[i]).getOrDefault(date, 0.0);
      }

      equity += dayPips * PIP_VALUE;
      peak = Math.max(peak, equity);
      maxDd = Math.max(maxDd, peak - equity);
    }

    return maxDd;
  }

  private static void writeDailyReturnsCsv(
      List<LocalDate> dates,
      Map<Integer, Map<LocalDate, Double>> dailyByHour,
      Path file) throws IOException {

    System.out.printf("Writing %s ...%n", file.getFileName());
    try (BufferedWriter writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
      writer.write("date");
      for (int hour = 0; hour < 24; hour++) {
        writer.write(",hour" + String.format("%02d", hour));
      }
      writer.newLine();

      int row = 0;
      for (LocalDate date : dates) {
        writer.write(date.toString());
        for (int hour = 0; hour < 24; hour++) {
          writer.write(
              String.format(
                  java.util.Locale.US,
                  ",%.6f",
                  dailyByHour.get(hour).getOrDefault(date, 0.0)));
        }
        writer.newLine();
        row++;
        if (row % 500 == 0 || row == dates.size()) {
          System.out.printf("  %s: %d/%d rows%n", file.getFileName(), row, dates.size());
        }
      }
    }
    System.out.printf("Finished %s%n", file.getFileName());
  }

  private static void writeStrategySummary(
      List<LocalDate> dates,
      Map<Integer, Map<LocalDate, Double>> dailyByHour,
      Map<Integer, Integer> tradesByHour,
      Path file) throws IOException {
    System.out.printf("Writing %s ...%n", file.getFileName());

    try (BufferedWriter writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
      writer.write(
          "hour,trades,meanDailyPips,dailyStdPips,sharpe,totalPips,annualizedPips");
      writer.newLine();

      for (int hour = 0; hour < 24; hour++) {
        double mean = meanReturn(dates, dailyByHour.get(hour)) * INITIAL_EQUITY;
        double std = Math.sqrt(covariance(dates, dailyByHour.get(hour), dailyByHour.get(hour)))
            * INITIAL_EQUITY;
        double sharpe = std == 0.0 ? 0.0 : mean / std * Math.sqrt(252.0);

        double total = 0.0;
        for (LocalDate date : dates) {
          total += dailyByHour.get(hour).getOrDefault(date, 0.0);
        }

        writer.write(
            String.format(
                java.util.Locale.US,
                "%d,%d,%.6f,%.6f,%.6f,%.6f,%.6f",
                hour, tradesByHour.get(hour), mean, std, sharpe, total, mean * 252.0));
        writer.newLine();
      }
    }
  }

  private static void writeCorrelationCsv(
      List<Integer> candidates, CorrelationData data, Path file) throws IOException {
    System.out.printf("Writing %s ...%n", file.getFileName());

    try (BufferedWriter writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
      writer.write("hour");
      for (int hour : candidates) {
        writer.write(",hour" + String.format("%02d", hour));
      }
      writer.newLine();

      for (int i = 0; i < candidates.size(); i++) {
        writer.write("hour" + String.format("%02d", candidates.get(i)));
        for (int j = 0; j < candidates.size(); j++) {
          writer.write(String.format(
              java.util.Locale.US, ",%.6f", data.correlation()[i][j]));
        }
        writer.newLine();
      }
    }
    System.out.printf("Finished %s%n", file.getFileName());
  }

  private static CorrelationData calculateCorrelationData(
      List<LocalDate> dates,
      List<Integer> candidates,
      Map<Integer, Map<LocalDate, Double>> dailyByHour) {

    int size = candidates.size();
    double[] means = new double[size];
    double[][] covariance = new double[size][size];
    double[][] correlation = new double[size][size];
    Map<Integer, Integer> indexByHour = new HashMap<>();

    for (int i = 0; i < size; i++) {
      indexByHour.put(candidates.get(i), i);
      means[i] = meanReturn(dates, dailyByHour.get(candidates.get(i)));
    }

    if (dates.size() >= 2) {
      for (int i = 0; i < size; i++) {
        Map<LocalDate, Double> a = dailyByHour.get(candidates.get(i));
        for (int j = i; j < size; j++) {
          Map<LocalDate, Double> b = dailyByHour.get(candidates.get(j));
          double sum = 0.0;
          for (LocalDate date : dates) {
            double x = a.getOrDefault(date, 0.0) / INITIAL_EQUITY - means[i];
            double y = b.getOrDefault(date, 0.0) / INITIAL_EQUITY - means[j];
            sum += x * y;
          }
          double value = sum / (dates.size() - 1);
          covariance[i][j] = value;
          covariance[j][i] = value;
        }
      }
    }

    for (int i = 0; i < size; i++) {
      double stdI = Math.sqrt(Math.max(covariance[i][i], 0.0));
      for (int j = 0; j < size; j++) {
        double stdJ = Math.sqrt(Math.max(covariance[j][j], 0.0));
        correlation[i][j] =
            stdI == 0.0 || stdJ == 0.0
                ? 0.0
                : covariance[i][j] / (stdI * stdJ);
      }
    }

    return new CorrelationData(means, covariance, correlation, indexByHour);
  }

  private record CorrelationData(
      double[] means,
      double[][] covariance,
      double[][] correlation,
      Map<Integer, Integer> indexByHour) {}

  private static void writePortfolioCombinations(
      List<PortfolioResult> portfolios, Path file) throws IOException {
    System.out.printf("Writing %s ...%n", file.getFileName());

    try (BufferedWriter writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
      writer.write(
          "rank,strategies,weights,trades,annualizedMeanPips,annualizedVolPips,sharpe");
      writer.newLine();

      int rank = 1;
      for (PortfolioResult p : portfolios) {
        writer.write(
            String.format(
                java.util.Locale.US,
                "%d,%s,%s,%d,%.6f,%.6f,%.6f",
                rank++,
                formatHours(p.hours),
                formatWeights(p.weights),
                p.trades,
                p.annualizedMeanPips,
                p.annualizedVolPips,
                p.sharpe));
        writer.newLine();
      }
    }
  }

  private static void writeBestPortfolios(
      List<PortfolioResult> portfolios, Path file) throws IOException {
    System.out.printf("Writing %s ...%n", file.getFileName());

    try (BufferedWriter writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
      writer.write(
          "rank,strategies,weights,trades,annualizedMeanPips,annualizedVolPips,sharpe,maxDrawdownPips");
      writer.newLine();

      int rank = 1;
      for (PortfolioResult p : portfolios) {
        writer.write(
            String.format(
                java.util.Locale.US,
                "%d,%s,%s,%d,%.6f,%.6f,%.6f,%.6f",
                rank++,
                formatHours(p.hours),
                formatWeights(p.weights),
                p.trades,
                p.annualizedMeanPips,
                p.annualizedVolPips,
                p.sharpe,
                p.maxDrawdownPips));
        writer.newLine();
      }
    }
  }

  private static void writeBestPortfolioDailyReturns(
      PortfolioResult p,
      List<LocalDate> dates,
      Map<Integer, Map<LocalDate, Double>> dailyByHour,
      Path file) throws IOException {
    System.out.printf("Writing %s ...%n", file.getFileName());

    try (BufferedWriter writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
      writer.write("date,dailyPips,equity");
      writer.newLine();

      double equity = INITIAL_EQUITY;
      for (LocalDate date : dates) {
        double dayPips = 0.0;
        for (int i = 0; i < p.hours.length; i++) {
          dayPips +=
              p.weights[i] / 100.0
                  * dailyByHour.get(p.hours[i]).getOrDefault(date, 0.0);
        }
        equity += dayPips * PIP_VALUE;

        writer.write(
            String.format(
                java.util.Locale.US,
                "%s,%.6f,%.6f",
                date, dayPips, equity));
        writer.newLine();
      }
    }
  }

  private static String formatHours(int[] hours) {
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < hours.length; i++) {
      if (i > 0) {
        sb.append("+");
      }
      sb.append(String.format("%02d", hours[i]));
    }
    return sb.toString();
  }

  private static String formatWeights(int[] weights) {
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < weights.length; i++) {
      if (i > 0) {
        sb.append("+");
      }
      sb.append(weights[i]).append("%");
    }
    return sb.toString();
  }

  private static void writeWalkForwardResults(
      List<WalkForwardResult> results, Path file) throws IOException {
    System.out.printf("Writing %s ...%n", file.getFileName());

    try (BufferedWriter writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
      writer.write(
          "window,hour,isStart,isEnd,oosStart,oosEnd,smaLength,distancePips,tpPips,slPips,"
              + "exitAfterCandles,transactionCostPips,isOperations,isAveragePips,isProfitFactor,"
              + "isSharpe,oosOperations,oosWinRate,oosNetPips,oosAveragePips,oosProfitFactor,"
              + "oosSharpe,oosMaxDrawdownPips,equityBefore,equityAfter,cumulativePips");
      writer.newLine();

      for (WalkForwardResult result : results) {
        SMAMeanRevertingParameters p = result.parameters();
        SMAMeanRevertingResult is = result.isResult();
        SMAMeanRevertingResult oos = result.oosResult();

        writer.write(
            String.format(
                java.util.Locale.US,
                "%d,%d,%s,%s,%s,%s,%d,%.4f,%.4f,%.4f,%d,%.4f,%d,%.6f,%.6f,"
                    + "%.6f,%d,%.6f,%.6f,%.6f,%.6f,%.6f,%.6f,%.2f,%.2f,%.6f",
                result.windowNumber(), result.hour(), result.isStart(), result.isEnd(),
                result.oosStart(), result.oosEnd(), p.smaLength(), p.distancePips(),
                p.tpPips(), p.slPips(), p.exitAfterCandles(), p.transactionCostPips(),
                is.operations(), is.averagePips(), is.profitFactor(), is.sharpeRatio(),
                oos.operations(), oos.winRate(), oos.netPips(), oos.averagePips(),
                oos.profitFactor(), oos.sharpeRatio(), oos.maxDrawdownPips(),
                result.equityBefore(), result.equityAfter(), result.cumulativePips()));
        writer.newLine();
      }
    }
  }

  private static void writeWalkForwardSummary(
      List<WalkForwardResult> results, Path file) throws IOException {
    System.out.printf("Writing %s ...%n", file.getFileName());

    try (BufferedWriter writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
      writer.write(
          "hour,windows,oosOperations,totalOosPips,avgOosPips,positiveWindowsPct,avgOosPF");
      writer.newLine();

      for (int hour = 0; hour < 24; hour++) {
        int windows = 0;
        int operations = 0;
        int positive = 0;
        double total = 0.0;
        double avg = 0.0;
        double pf = 0.0;
        int pfCount = 0;

        for (WalkForwardResult r : results) {
          if (r.hour() != hour) {
            continue;
          }
          windows++;
          operations += r.oosResult().operations();
          total += r.oosResult().netPips();
          avg += r.oosResult().averagePips();
          if (r.oosResult().netPips() > 0.0) {
            positive++;
          }
          if (Double.isFinite(r.oosResult().profitFactor())) {
            pf += r.oosResult().profitFactor();
            pfCount++;
          }
        }

        if (windows == 0) {
          continue;
        }

        writer.write(
            String.format(
                java.util.Locale.US,
                "%d,%d,%d,%.6f,%.6f,%.4f,%.6f",
                hour, windows, operations, total, avg / windows,
                positive * 100.0 / windows,
                pfCount == 0 ? 0.0 : pf / pfCount));
        writer.newLine();
      }
    }
  }

  private static final class Position {
    private long entry;
    private long tp;
    private long sl;
    private int maximumIndex;
  }

  private record DailySimulationResult(
      Map<LocalDate, Double> pipsByDate, int trades) {}

  private static final class PortfolioResult {
    private final int[] hours;
    private final int[] weights;
    private final int trades;
    private final double annualizedMeanPips;
    private final double annualizedVolPips;
    private final double sharpe;
    private double maxDrawdownPips;

    private PortfolioResult(
        int[] hours,
        int[] weights,
        int trades,
        double annualizedMeanPips,
        double annualizedVolPips,
        double sharpe,
        double maxDrawdownPips) {
      this.hours = hours;
      this.weights = weights;
      this.trades = trades;
      this.annualizedMeanPips = annualizedMeanPips;
      this.annualizedVolPips = annualizedVolPips;
      this.sharpe = sharpe;
      this.maxDrawdownPips = maxDrawdownPips;
    }
  }

  /**
   * Prints CSV writing progress in 5% increments.
   *
   * @param fileName CSV file name
   * @param writtenRows number of rows already written
   * @param totalRows total number of rows to write
   * @param state mutable two-element array containing the last reported percentage
   */
  private static void printCsvProgress(
      String fileName, int writtenRows, int totalRows, int[] state) {
    if (totalRows <= 0) {
      return;
    }

    int percent = Math.min(100, (int) ((writtenRows * 100L) / totalRows));
    int nextThreshold = state[0] + 5;

    if (percent >= nextThreshold || writtenRows >= totalRows) {
      int reported = Math.min(100, (percent / 5) * 5);
      if (reported > state[0] || writtenRows >= totalRows) {
        state[0] = reported;
        System.out.printf(
            "  %s: %d%% (%d / %d rows)%n",
            fileName, reported, writtenRows, totalRows);
      }
    }
  }


  private static void printCsvStarting(String fileName) {
    System.out.println("STARTING " + fileName);
  }

  private static void printCsvFinished(String fileName) {
    System.out.println("FINISHED " + fileName);
  }


  private static void csvStarting(String fileName) {
    System.out.println("STARTING " + fileName);
  }

  private static void csvFinished(String fileName) {
    System.out.println("FINISHED " + fileName);
  }

}
