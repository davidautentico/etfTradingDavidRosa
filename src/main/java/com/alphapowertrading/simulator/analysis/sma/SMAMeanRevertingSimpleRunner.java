package com.alphapowertrading.simulator.analysis.sma;

import com.alphapowertrading.simulator.core.loader.MarketDataCsvLoader;
import com.alphapowertrading.simulator.core.market.Candle;
import com.alphapowertrading.simulator.core.market.MarketData;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.ApplicationContext;

/**
 * Runs a single SMA mean-reversion backtest without the walk-forward analysis.
 *
 * <p>Use this runner for quick strategy experiments. The trading logic remains
 * in {@link SMAMeanRevertingAnalyzer}, so the direct backtest and walk-forward
 * analysis use the same strategy implementation.
 */
@SpringBootApplication(scanBasePackages = "com.alphapowertrading.simulator")
public class SMAMeanRevertingSimpleRunner {

  private static final String DEFAULT_FILE = "data/local/EURUSD_5m.csv";

  private static final String START_DATE = "2019-11-01T00:00:00";
  private static final String END_DATE = "2026-03-31T23:59:59";

  /*
   * Add one or more hours here. Each hour is tested independently.
   *
   * Examples:
   *   {1}
   *   {0, 1, 3, 12}
   */
  private static final int[] HOURS = {0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21,22};

  // Parameter ranges. The upper bound is inclusive.
  private static final int SMA_MIN = 12;
  private static final int SMA_MAX = 120;
  private static final int SMA_STEP = 12;

  private static final double DISTANCE_MIN_PIPS = 10.0;
  private static final double DISTANCE_MAX_PIPS = 30.0;
  private static final double DISTANCE_STEP_PIPS = 5.0;

  // Keep SL fixed at 30 pips by default.
  private static final double SL_MIN_PIPS = 10.0;
  private static final double SL_MAX_PIPS = 10.0;
  private static final double SL_STEP_PIPS = 5.0;

  private static final int EXIT_MIN_CANDLES = 24;
  private static final int EXIT_MAX_CANDLES = 24;
  private static final int EXIT_STEP_CANDLES = 4;

  private static final double TP_PIPS = 999999.0;
  private static final double TRANSACTION_COST_PIPS = 0.75;

  private static final double INITIAL_EQUITY = 10000.0;

  /** Percentage of current equity risked per trade. The SL defines the position size. */
  private static final double RISK_PER_TRADE_PERCENT = 1.0;

  private static final double TRADING_DAYS_PER_YEAR = 252.0;

  private static final ZoneId MADRID_ZONE = ZoneId.of("Europe/Madrid");

  public static void main(String[] args) throws Exception {
    String file = args.length == 0 ? DEFAULT_FILE : args[0];

    System.out.println("========================================");
    System.out.println("SMA Mean Reverting - Simple Backtest");
    System.out.println("========================================");
    System.out.println("File: " + file);
    System.out.println("Period: " + START_DATE + " -> " + END_DATE);
    System.out.println("Hours: " + formatHours(HOURS));
    System.out.println("SMA range: " + SMA_MIN + " -> " + SMA_MAX + " step " + SMA_STEP);
    System.out.println("Distance range: " + DISTANCE_MIN_PIPS + " -> " + DISTANCE_MAX_PIPS
        + " pips step " + DISTANCE_STEP_PIPS);
    System.out.println("SL range: " + SL_MIN_PIPS + " -> " + SL_MAX_PIPS
        + " pips step " + SL_STEP_PIPS);
    System.out.println("Exit range: " + EXIT_MIN_CANDLES + " -> " + EXIT_MAX_CANDLES
        + " candles step " + EXIT_STEP_CANDLES);
    System.out.println("TP: " + TP_PIPS + " pips");
    System.out.println("Transaction cost: " + TRANSACTION_COST_PIPS + " pips");
    System.out.println("Risk per trade: " + RISK_PER_TRADE_PERCENT
        + "% of equity, position size defined by SL");
    System.out.println();

    ApplicationContext context =
        SpringApplication.run(SMAMeanRevertingSimpleRunner.class, args);

    try {
      List<MarketDataCsvLoader> loaders =
          new ArrayList<>(context.getBeansOfType(MarketDataCsvLoader.class).values());

      MarketData marketData = loadMarketData(Path.of(file), loaders);

      System.out.println("Candles loaded: " + marketData.size());

      int startIndex = findFirstIndex(marketData, LocalDateTime.parse(START_DATE));
      int endIndex = findLastIndex(marketData, LocalDateTime.parse(END_DATE));

      if (startIndex < 0 || endIndex < 0 || startIndex > endIndex) {
        throw new IllegalArgumentException(
            "No market data found in requested period: "
                + START_DATE
                + " -> "
                + END_DATE);
      }

      int[] localHours = calculateLocalHours(marketData);
      SMAMeanRevertingAnalyzer analyzer = new SMAMeanRevertingAnalyzer();

      Path outputDirectory = Path.of("output/sma/simple");
      Files.createDirectories(outputDirectory);

      Path resultsFile = outputDirectory.resolve("parameter_sweep_summary.csv");
      writeSweepHeader(resultsFile);

      List<Integer> smaLengths = intRange(SMA_MIN, SMA_MAX, SMA_STEP);
      List<Double> distances = doubleRange(
          DISTANCE_MIN_PIPS, DISTANCE_MAX_PIPS, DISTANCE_STEP_PIPS);
      List<Double> stopLosses = doubleRange(
          SL_MIN_PIPS, SL_MAX_PIPS, SL_STEP_PIPS);
      List<Integer> exits = intRange(
          EXIT_MIN_CANDLES, EXIT_MAX_CANDLES, EXIT_STEP_CANDLES);

      int total = HOURS.length * smaLengths.size() * distances.size()
          * stopLosses.size() * exits.size();
      System.out.println("Parameter combinations: " + total);

      int completed = 0;
      for (int smaLength : smaLengths) {
        double[] sma = calculateSma(marketData, smaLength);

        for (double distance : distances) {
          for (double sl : stopLosses) {
            for (int exitAfterCandles : exits) {
              for (int hour : HOURS) {
                completed++;
                runConfiguration(
                    analyzer, marketData, localHours, sma, startIndex, endIndex,
                    outputDirectory, resultsFile, hour, smaLength, distance,
                    TP_PIPS, sl, exitAfterCandles, completed, total);
              }
            }
          }
        }
      }

      printResultsTable(resultsFile);

      System.out.println();
      System.out.println("========================================");
      System.out.println("Simple backtest completed");
      System.out.println("========================================");
      System.out.println("Output directory: " + outputDirectory.toAbsolutePath());
    } finally {
      SpringApplication.exit(context);
    }
  }

  private static void runConfiguration(
      SMAMeanRevertingAnalyzer analyzer,
      MarketData marketData,
      int[] localHours,
      double[] sma,
      int startIndex,
      int endIndex,
      Path outputDirectory,
      Path resultsFile,
      int hour,
      int smaLength,
      double distancePips,
      double tpPips,
      double slPips,
      int exitAfterCandles,
      int completed,
      int total)
      throws IOException {

    int[] tradingHours = new int[24];
    tradingHours[hour] = 1;

    SMAMeanRevertingParameters parameters =
        new SMAMeanRevertingParameters(
            smaLength,
            distancePips,
            tpPips,
            slPips,
            exitAfterCandles,
            TRANSACTION_COST_PIPS,
            tradingHours);

    long start = System.currentTimeMillis();

    List<SMATrade> trades = analyzer.analyzeTrades(
        marketData, parameters, startIndex, endIndex, localHours, sma);
    trades.sort(Comparator.comparing(SMATrade::entryDate));

    DailyData dailyData = buildDailyData(trades, marketData, startIndex, endIndex);
    double netPips = totalNetPips(trades);
    double pf = profitFactor(trades);
    RiskData riskData = buildRiskData(trades, dailyData, slPips);
    double sharpe = dailySharpe(riskData.dailyReturns);
    double maxDd = riskData.maxDrawdownPercent;
    double years = Math.max(1.0 / TRADING_DAYS_PER_YEAR,
        java.time.temporal.ChronoUnit.DAYS.between(
            dailyData.dates.get(0), dailyData.dates.get(dailyData.dates.size() - 1)) / 365.25);
    double finalEquity = riskData.finalEquity;
    double cagr = finalEquity > 0.0
        ? (Math.pow(finalEquity / INITIAL_EQUITY, 1.0 / years) - 1.0) * 100.0
        : -100.0;
    double operationsPerYear = trades.size() / years;
    double elapsed = System.currentTimeMillis() - start;

    appendSweepResult(
        resultsFile, hour, smaLength, distancePips, tpPips, slPips,
        exitAfterCandles, trades, netPips, pf, sharpe, maxDd, cagr,
        operationsPerYear, finalEquity);

    String prefix = buildFilePrefix(hour, smaLength, distancePips, slPips, exitAfterCandles);
    writeTradesCsv(trades, outputDirectory.resolve(prefix + "_trades.csv"));
    writeDailyReturnsCsv(dailyData, slPips, outputDirectory.resolve(prefix + "_daily_returns.csv"));

    System.out.printf(
        Locale.US,
        "[%d/%d] h%02d SMA=%d dist=%.1f SL=%.1f exit=%d -> trades=%d PF=%.3f Sharpe=%.3f net=%.2f pips (%.0f ms)%n",
        completed, total, hour, smaLength, distancePips, slPips, exitAfterCandles,
        trades.size(), pf, sharpe, netPips, elapsed);
  }

  private static void printResultsTable(Path file) throws IOException {
    List<String[]> rows = new ArrayList<>();
    try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
      String line = reader.readLine();
      while ((line = reader.readLine()) != null) {
        if (!line.isBlank()) {
          rows.add(line.split(","));
        }
      }
    }

    rows.sort((a, b) -> {
      double cagrA = Double.parseDouble(a[13]);
      double cagrB = Double.parseDouble(b[13]);
      int comparison = Double.compare(cagrB, cagrA);
      if (comparison != 0) {
        return comparison;
      }
      double sharpeA = Double.parseDouble(a[11]);
      double sharpeB = Double.parseDouble(b[11]);
      comparison = Double.compare(sharpeB, sharpeA);
      if (comparison != 0) {
        return comparison;
      }
      return Integer.compare(Integer.parseInt(b[6]), Integer.parseInt(a[6]));
    });

    System.out.println();
    System.out.println("========================================================================================================");
    System.out.println("                         PARAMETER SWEEP - ORDERED BY CAGR DESCENDING");
    System.out.println("========================================================================================================");
    System.out.printf(
        Locale.US,
        "%-4s %-5s %-6s %-8s %-7s %-7s %-9s %-9s %-8s %-12s %-12s %-12s%n",
        "#", "Hour", "SMA", "Dist", "SL", "Exit", "Ops", "Ops/Year",
        "PF", "DailySharpe", "CAGR", "FinalEq");
    System.out.println("--------------------------------------------------------------------------------------------------------");

    int rank = 1;
    for (String[] row : rows) {
      double pf = Double.parseDouble(row[10]);
      if (pf < 1.20) {
        continue;
      }
      System.out.printf(
          Locale.US,
          "%-4d %-5s %-6s %-8s %-7s %-7s %-9s %-9.2f %-8s %-12.3f %-12.2f%% %-12.2f%n",
          rank++, row[0], row[1], row[2], row[4], row[5], row[6],
          Double.parseDouble(row[7]), formatPf(pf), Double.parseDouble(row[11]),
          Double.parseDouble(row[13]), Double.parseDouble(row[14]));
    }
    System.out.println("========================================================================================================");
  }

  private static String formatPf(double pf) {
    return Double.isInfinite(pf) ? "INF" : String.format(Locale.US, "%.2f", pf);
  }

  private static void writeSweepHeader(Path file) throws IOException {
    try (BufferedWriter writer = Files.newBufferedWriter(
        file, StandardCharsets.UTF_8)) {
      writer.write(
          "hour,smaLength,distancePips,tpPips,slPips,exitAfterCandles,operations,operationsPerYear,netPips,averagePips,profitFactor,dailySharpe,maxDrawdownPercent,cagrPercent,finalEquity");
      writer.newLine();
    }
  }

  private static void appendSweepResult(
      Path file, int hour, int smaLength, double distancePips, double tpPips,
      double slPips, int exitAfterCandles, List<SMATrade> trades, double netPips,
      double pf, double sharpe, double maxDd, double cagr,
      double operationsPerYear, double finalEquity) throws IOException {

    double averagePips = trades.isEmpty() ? 0.0 : netPips / trades.size();

    try (BufferedWriter writer = Files.newBufferedWriter(
        file, StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.APPEND)) {
      writer.write(String.format(
          Locale.US,
          "%d,%d,%.6f,%.6f,%.6f,%d,%d,%.6f,%.6f,%.6f,%.6f,%.6f,%.6f,%.6f,%.6f",
          hour, smaLength, distancePips, tpPips, slPips, exitAfterCandles,
          trades.size(), operationsPerYear, netPips, averagePips, pf, sharpe,
          maxDd, cagr, finalEquity));
      writer.newLine();
    }
  }

  private static DailyData buildDailyData(
      List<SMATrade> trades,
      MarketData marketData,
      int startIndex,
      int endIndex) {

    Map<LocalDate, Double> pipsByDate = new HashMap<>();

    LocalDate firstDate =
        marketData.get(startIndex).date().toLocalDate();
    LocalDate lastDate =
        marketData.get(endIndex).date().toLocalDate();

    LocalDate date = firstDate;
    List<LocalDate> dates = new ArrayList<>();

    while (!date.isAfter(lastDate)) {
      dates.add(date);
      pipsByDate.put(date, 0.0);
      date = date.plusDays(1);
    }

    for (SMATrade trade : trades) {
      LocalDate tradeDate =
          toMadrid(trade.exitDate()).toLocalDate();
      pipsByDate.merge(tradeDate, trade.netPips(), Double::sum);
    }

    return new DailyData(dates, pipsByDate, trades);
  }

  private static void writeTradesCsv(List<SMATrade> trades, Path file)
      throws IOException {

    System.out.println("Writing " + file.getFileName() + " ...");

    try (BufferedWriter writer =
        Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {

      writer.write(
          "entryIndex,exitIndex,entryDate,exitDate,entryPrice,exitPrice,"
              + "grossPips,transactionCostPips,netPips,maePips,mfePips");
      writer.newLine();

      for (SMATrade trade : trades) {
        writer.write(
            String.format(
                Locale.US,
                "%d,%d,%s,%s,%d,%d,%.6f,%.6f,%.6f,%.6f,%.6f",
                trade.entryIndex(),
                trade.exitIndex(),
                toMadrid(trade.entryDate()),
                toMadrid(trade.exitDate()),
                trade.entryPrice(),
                trade.exitPrice(),
                trade.grossPips(),
                trade.transactionCostPips(),
                trade.netPips(),
                trade.maePips(),
                trade.mfePips()));
        writer.newLine();
      }
    }

    System.out.println("Finished " + file.getFileName());
  }

  private static void writeDailyReturnsCsv(DailyData dailyData, double slPips, Path file)
      throws IOException {

    System.out.println("Writing " + file.getFileName() + " ...");

    try (BufferedWriter writer =
        Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {

      writer.write("date,dailyPips,dailyReturn,equity");
      writer.newLine();

      RiskData riskData = buildRiskData(dailyData.trades, dailyData, slPips);

      for (LocalDate date : dailyData.dates) {
        double dailyPips = dailyData.dailyPips.getOrDefault(date, 0.0);
        double dailyReturn = riskData.dailyReturns.getOrDefault(date, 0.0);
        double equity = riskData.dailyEquity.getOrDefault(date, INITIAL_EQUITY);

        writer.write(
            String.format(
                Locale.US,
                "%s,%.6f,%.10f,%.6f",
                date,
                dailyPips,
                dailyReturn,
                equity));
        writer.newLine();
      }
    }

    System.out.println("Finished " + file.getFileName());
  }

  private static double totalNetPips(List<SMATrade> trades) {
    double total = 0.0;
    for (SMATrade trade : trades) {
      total += trade.netPips();
    }
    return total;
  }

  private static double profitFactor(List<SMATrade> trades) {
    double grossProfit = 0.0;
    double grossLoss = 0.0;

    for (SMATrade trade : trades) {
      if (trade.netPips() > 0.0) {
        grossProfit += trade.netPips();
      } else if (trade.netPips() < 0.0) {
        grossLoss -= trade.netPips();
      }
    }

    if (grossLoss == 0.0) {
      return grossProfit > 0.0 ? Double.POSITIVE_INFINITY : 0.0;
    }

    return grossProfit / grossLoss;
  }

  /**
   * Builds the equity curve using position sizing defined by risk per trade and SL.
   *
   * <p>At each entry, the position is sized so that an SL hit would lose exactly
   * RISK_PER_TRADE_PERCENT of the equity available at that entry. Trade P&L is
   * therefore netPips / slPips multiplied by that risk amount.
   */
  private static RiskData buildRiskData(
      List<SMATrade> trades, DailyData dailyData, double slPips) {

    if (slPips <= 0.0) {
      throw new IllegalArgumentException("SL must be > 0 for risk-based sizing");
    }

    List<SMATrade> byEntry = new ArrayList<>(trades);
    byEntry.sort(Comparator.comparing(SMATrade::entryDate));

    // Positions are sized at entry using the equity available at that moment.
    // Closed positions are realized before a new position on the same timestamp,
    // matching the analyzer's exit-before-entry processing order.
    PriorityQueue<TradeCashFlow> openTrades = new PriorityQueue<>(
        Comparator.comparing(flow -> flow.trade().exitDate()));
    List<TradeCashFlow> sizedTrades = new ArrayList<>();
    double balance = INITIAL_EQUITY;

    for (SMATrade trade : byEntry) {
      while (!openTrades.isEmpty()
          && !openTrades.peek().trade().exitDate().isAfter(trade.entryDate())) {
        balance += openTrades.poll().pnl();
      }

      double riskAmount = balance * RISK_PER_TRADE_PERCENT / 100.0;
      double pnl = riskAmount * trade.netPips() / slPips;
      TradeCashFlow cashFlow = new TradeCashFlow(trade, pnl);
      sizedTrades.add(cashFlow);
      openTrades.add(cashFlow);
    }

    while (!openTrades.isEmpty()) {
      openTrades.poll();
    }

    sizedTrades.sort(Comparator.comparing(flow -> flow.trade().exitDate()));

    Map<LocalDate, Double> dailyPnl = new HashMap<>();
    for (TradeCashFlow flow : sizedTrades) {
      dailyPnl.merge(
          toMadrid(flow.trade().exitDate()).toLocalDate(), flow.pnl(), Double::sum);
    }

    Map<LocalDate, Double> dailyReturns = new HashMap<>();
    Map<LocalDate, Double> dailyEquity = new HashMap<>();
    double equity = INITIAL_EQUITY;
    double peak = INITIAL_EQUITY;
    double maxDdPercent = 0.0;

    for (LocalDate date : dailyData.dates) {
      double dayPnl = dailyPnl.getOrDefault(date, 0.0);
      double startEquity = equity;
      equity += dayPnl;
      double dailyReturn = startEquity == 0.0 ? 0.0 : dayPnl / startEquity;
      dailyReturns.put(date, dailyReturn);
      dailyEquity.put(date, equity);
      peak = Math.max(peak, equity);
      if (peak > 0.0) {
        maxDdPercent = Math.max(maxDdPercent, (peak - equity) / peak * 100.0);
      }
    }

    return new RiskData(dailyReturns, dailyEquity, equity, maxDdPercent);
  }

  private static double dailySharpe(
      Map<LocalDate, Double> dailyPips) {

    if (dailyPips.size() < 2) {
      return 0.0;
    }

    double mean = 0.0;
    for (double value : dailyPips.values()) {
      mean += value;
    }
    mean /= dailyPips.size();

    double variance = 0.0;
    for (double value : dailyPips.values()) {
      double diff = value - mean;
      variance += diff * diff;
    }

    variance /= dailyPips.size() - 1;
    double std = Math.sqrt(variance);

    return std == 0.0 ? 0.0 : mean / std * Math.sqrt(TRADING_DAYS_PER_YEAR);
  }

  private static double maxDrawdownPips(
      Map<LocalDate, Double> dailyPips) {

    double equity = 0.0;
    double peak = 0.0;
    double maxDrawdown = 0.0;

    for (double value : dailyPips.values()) {
      equity += value;
      peak = Math.max(peak, equity);
      maxDrawdown = Math.max(maxDrawdown, peak - equity);
    }

    return maxDrawdown;
  }

  private static int findFirstIndex(MarketData marketData, LocalDateTime dateTime) {
    for (int i = 0; i < marketData.size(); i++) {
      if (!marketData.get(i).date().isBefore(dateTime)) {
        return i;
      }
    }
    return -1;
  }

  private static int findLastIndex(MarketData marketData, LocalDateTime dateTime) {
    for (int i = marketData.size() - 1; i >= 0; i--) {
      if (!marketData.get(i).date().isAfter(dateTime)) {
        return i;
      }
    }
    return -1;
  }

  /**
   * Converts the UTC-based LocalDateTime stored by the market data model to
   * Europe/Madrid for human-readable output. The conversion uses the real
   * Madrid timezone rules, including daylight-saving changes.
   */
  private static LocalDateTime toMadrid(LocalDateTime utcDateTime) {
    return utcDateTime
        .atZone(ZoneOffset.UTC)
        .withZoneSameInstant(MADRID_ZONE)
        .toLocalDateTime();
  }

  private static MarketData loadMarketData(
      Path file,
      List<MarketDataCsvLoader> loaders)
      throws IOException {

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

    throw new IllegalArgumentException(
        "No CSV loader supports header: " + header);
  }

  private static int[] calculateLocalHours(MarketData marketData) {
    int[] hours = new int[marketData.size()];

    for (int i = 0; i < marketData.size(); i++) {
      hours[i] =
          marketData.get(i).date()
              .atZone(ZoneOffset.UTC)
              .withZoneSameInstant(java.time.ZoneId.of("Europe/Madrid"))
              .getHour();
    }

    return hours;
  }

  private static double[] calculateSma(
      MarketData marketData,
      int length) {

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

  private static String buildFilePrefix(
      int hour, int smaLength, double distancePips, double slPips, int exitAfterCandles) {
    return String.format(
        Locale.US,
        "SMA_h%02d_sma%d_dist%s_sl%s_exit%d",
        hour,
        smaLength,
        formatNumber(distancePips),
        formatNumber(slPips),
        exitAfterCandles);
  }

  private static List<Integer> intRange(int min, int max, int step) {
    if (step <= 0 || min > max) {
      throw new IllegalArgumentException("Invalid integer range");
    }
    List<Integer> values = new ArrayList<>();
    for (int value = min; value <= max; value += step) {
      values.add(value);
      if (value > Integer.MAX_VALUE - step) {
        break;
      }
    }
    if (values.get(values.size() - 1) != max && max > values.get(values.size() - 1)) {
      values.add(max);
    }
    return values;
  }

  private static List<Double> doubleRange(double min, double max, double step) {
    if (step <= 0.0 || min > max) {
      throw new IllegalArgumentException("Invalid double range");
    }
    List<Double> values = new ArrayList<>();
    for (double value = min; value <= max + step * 1e-9; value += step) {
      values.add(Math.min(value, max));
      if (values.size() > 10000) {
        throw new IllegalArgumentException("Double range contains too many values");
      }
    }
    if (values.isEmpty() || Math.abs(values.get(values.size() - 1) - max) > step * 1e-9) {
      values.add(max);
    }
    return values;
  }

  private static String formatNumber(double value) {
    if (value == Math.rint(value)) {
      return String.valueOf((long) value);
    }

    return String.format(Locale.US, "%.2f", value).replace('.', 'p');
  }

  private static String formatHours(int[] hours) {
    StringBuilder builder = new StringBuilder();

    for (int i = 0; i < hours.length; i++) {
      if (i > 0) {
        builder.append("+");
      }
      builder.append(String.format(Locale.US, "%02d", hours[i]));
    }

    return builder.toString();
  }

  private record DailyData(
      List<LocalDate> dates,
      Map<LocalDate, Double> dailyPips,
      List<SMATrade> trades) {}

  private record TradeCashFlow(SMATrade trade, double pnl) {}

  private record RiskData(
      Map<LocalDate, Double> dailyReturns,
      Map<LocalDate, Double> dailyEquity,
      double finalEquity,
      double maxDrawdownPercent) {}
}
