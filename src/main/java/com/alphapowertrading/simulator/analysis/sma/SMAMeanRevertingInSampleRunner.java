package com.alphapowertrading.simulator.analysis.sma;

import com.alphapowertrading.simulator.core.loader.MarketDataCsvLoader;
import com.alphapowertrading.simulator.core.market.MarketData;
import java.io.BufferedReader;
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
import java.util.Locale;
import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.ApplicationContext;

/**
 * In-sample discovery runner for the SMA mean-reversion strategy.
 *
 * <p>The complete available dataset is treated as training data. The runner:
 *
 * <ol>
 *   <li>Runs the configured parameter sweep.</li>
 *   <li>Filters individual strategies by minimum profit factor.</li>
 *   <li>Sorts candidates by CAGR.</li>
 *   <li>Builds synchronized daily returns and a correlation matrix.</li>
 *   <li>Searches equal-weight strategy combinations from the best CAGR candidates.</li>
 *   <li>Prints the main results to the console and writes CSV files.</li>
 * </ol>
 *
 * <p>This is intentionally separate from the walk-forward runner. Candidates
 * discovered here must be frozen before being validated out-of-sample.
 */
@SpringBootApplication(scanBasePackages = "com.alphapowertrading.simulator")
public class SMAMeanRevertingInSampleRunner {

  private static final String DEFAULT_FILE = "data/local/EURUSD_5m.csv";

  private static final int[] HOURS = {
      0,1,2,3,4,5,6,7,8,9
  };

  // Parameter ranges. Upper bounds are inclusive.
  private static final int SMA_MIN = 12;
  private static final int SMA_MAX = 120;
  private static final int SMA_STEP = 12;

  private static final double DISTANCE_MIN_PIPS = 10.0;
  private static final double DISTANCE_MAX_PIPS = 30.0;
  private static final double DISTANCE_STEP_PIPS = 5.0;

  private static final double SL_MIN_PIPS = 10.0;
  private static final double SL_MAX_PIPS = 30.0;
  private static final double SL_STEP_PIPS = 5.0;

  private static final int EXIT_MIN_CANDLES = 12;
  private static final int EXIT_MAX_CANDLES = 24;
  private static final int EXIT_STEP_CANDLES = 12;

  private static final double TP_PIPS = 999999.0;
  private static final double TRANSACTION_COST_PIPS = 0.75;

  private static final double INITIAL_EQUITY = 10000.0;
  private static final double RISK_PER_TRADE_PERCENT = 2.0;
  private static final double MAX_PORTFOLIO_RISK_PERCENT = 10.0;

  private static final double MIN_PROFIT_FACTOR = 1.20;
  private static final int MAX_CANDIDATES_FOR_PORTFOLIOS = 24;
  private static final double MIN_OPERATIONS_PER_YEAR = 20.0;
  private static final double MIN_DAILY_SHARPE = 0.30;
  private static final double MAX_INDIVIDUAL_DRAWDOWN_PERCENT = 25.0;
  private static final double MAX_PAIR_CORRELATION = 0.80;
  private static final int MAX_STRATEGIES_PER_PORTFOLIO = 5;
  private static final int TRADING_DAYS_PER_YEAR = 252;

  private static final ZoneId MADRID_ZONE = ZoneId.of("Europe/Madrid");

  private static final SMAMeanRevertingAnalyzer ANALYZER =
      new SMAMeanRevertingAnalyzer();

  public static void main(String[] args) throws Exception {
    String file = args.length == 0 ? DEFAULT_FILE : args[0];

    printHeader(file);

    ApplicationContext context =
        SpringApplication.run(SMAMeanRevertingInSampleRunner.class, args);

    try {
      List<MarketDataCsvLoader> loaders =
          new ArrayList<>(context.getBeansOfType(MarketDataCsvLoader.class).values());

      MarketData marketData = loadMarketData(Path.of(file), loaders);
      System.out.println("Candles loaded: " + marketData.size());

      if (marketData.size() == 0) {
        throw new IllegalArgumentException("Market data is empty: " + file);
      }

      Path outputDirectory = Path.of("output/sma/insample");
      Files.createDirectories(outputDirectory);

      int[] localHours = calculateLocalHours(marketData);
      List<LocalDate> dates = buildDates(marketData);
      List<Integer> smaLengths = intRange(SMA_MIN, SMA_MAX, SMA_STEP);
      List<Double> distances =
          doubleRange(DISTANCE_MIN_PIPS, DISTANCE_MAX_PIPS, DISTANCE_STEP_PIPS);
      List<Double> stopLosses =
          doubleRange(SL_MIN_PIPS, SL_MAX_PIPS, SL_STEP_PIPS);
      List<Integer> exits =
          intRange(EXIT_MIN_CANDLES, EXIT_MAX_CANDLES, EXIT_STEP_CANDLES);

      int totalCombinations =
          HOURS.length
              * smaLengths.size()
              * distances.size()
              * stopLosses.size()
              * exits.size();

      System.out.println("Period: complete dataset");
      System.out.println("Parameter combinations: " + totalCombinations);
      System.out.println();

      Path sweepFile = outputDirectory.resolve("insample_candidates.csv");
      writeSweepHeader(sweepFile);

      List<Candidate> candidates = new ArrayList<>();

      int completed = 0;
      long sweepStart = System.currentTimeMillis();

      for (int smaLength : smaLengths) {
        double[] sma = calculateSma(marketData, smaLength);

        for (double distance : distances) {
          for (double sl : stopLosses) {
            for (int exitAfterCandles : exits) {
              for (int hour : HOURS) {
                completed++;

                Candidate candidate =
                    evaluateConfiguration(
                        marketData,
                        localHours,
                        dates,
                        sma,
                        hour,
                        smaLength,
                        distance,
                        TP_PIPS,
                        sl,
                        exitAfterCandles);

                appendCandidate(sweepFile, candidate);

                if (passesCandidateFilters(candidate)) {
                  candidates.add(candidate);
                }

                if (completed % 50 == 0 || completed == totalCombinations) {
                  System.out.printf(
                      Locale.US,
                      "Sweep: %d/%d (%.1f%%)%n",
                      completed,
                      totalCombinations,
                      completed * 100.0 / totalCombinations);
                }
              }
            }
          }
        }
      }

      long sweepElapsed = System.currentTimeMillis() - sweepStart;

      candidates.sort(
          Comparator.comparingDouble((Candidate c) -> c.cagrPercent)
          .reversed()
          .thenComparing(
              Comparator.comparingDouble((Candidate c) -> c.dailySharpe)
                  .reversed()));

      System.out.println();
      System.out.printf(
          Locale.US,
          "Sweep finished in %.1f minutes.%n",
          sweepElapsed / 60000.0);

      printCandidates(candidates);

      List<Candidate> nonRedundantCandidates = selectNonRedundantCandidates(candidates);
      nonRedundantCandidates.sort(
          Comparator.comparingDouble((Candidate c) -> c.cagrPercent)
              .reversed()
              .thenComparing(
                  Comparator.comparingDouble((Candidate c) -> c.dailySharpe)
                      .reversed()));

      System.out.println();
      System.out.println("NON-REDUNDANT CANDIDATES");
      System.out.println("------------------------");
      System.out.println("Candidates after filters: " + candidates.size());
      System.out.println("Candidates after one-SL-per-family filter: "
          + nonRedundantCandidates.size());
      printCandidates(nonRedundantCandidates);

      List<Candidate> portfolioCandidates =
          new ArrayList<>(
              nonRedundantCandidates.subList(
                  0,
                  Math.min(MAX_CANDIDATES_FOR_PORTFOLIOS, nonRedundantCandidates.size())));

      if (portfolioCandidates.isEmpty()) {
        System.out.println("No candidates passed the configured filters.");
        return;
      }

      System.out.println();
      System.out.println("Calculating synchronized daily returns for candidates...");
      writeCandidateDailyReturns(
          nonRedundantCandidates,
          dates,
          outputDirectory.resolve("candidate_daily_returns.csv"));
      writeCandidatesCsv(
          nonRedundantCandidates,
          outputDirectory.resolve("nonredundant_candidates.csv"));

      System.out.println("Calculating correlation matrix for non-redundant candidates...");
      CorrelationMatrix allCorrelationMatrix =
          calculateCorrelationMatrix(nonRedundantCandidates, dates);
      writeCorrelationMatrix(
          nonRedundantCandidates,
          allCorrelationMatrix,
          outputDirectory.resolve("correlation_matrix.csv"));

      /*
       * Portfolio enumeration is deliberately limited to the best CAGR
       * candidates. The full correlation matrix is still retained for every
       * candidate passing the PF filter.
       */
      CorrelationMatrix portfolioCorrelationMatrix =
          calculateCorrelationMatrix(portfolioCandidates, dates);
      printCorrelationMatrix(portfolioCandidates, portfolioCorrelationMatrix);

      System.out.println();
      System.out.println("Calculating portfolio combinations...");
      List<Portfolio> portfolios =
          searchEqualWeightPortfolios(
              portfolioCandidates, portfolioCorrelationMatrix, dates);
      writePortfolios(
          portfolios,
          outputDirectory.resolve("portfolio_combinations.csv"));
      writeTopPortfolios(
          portfolios,
          outputDirectory.resolve("top20_portfolios_by_cagr.csv"),
          Comparator.comparingDouble((Portfolio p) -> p.cagrPercent).reversed());
      writeTopPortfolios(
          portfolios,
          outputDirectory.resolve("top20_portfolios_by_sharpe.csv"),
          Comparator.comparingDouble((Portfolio p) -> p.dailySharpe).reversed());
      printPortfolios(portfolios);

      System.out.println();
      printBestPortfolio(portfolios);

      System.out.println();
      System.out.println("========================================");
      System.out.println("In-sample discovery completed");
      System.out.println("========================================");
      System.out.println("Output directory: " + outputDirectory.toAbsolutePath());
      System.out.println("Generated:");
      System.out.println("  insample_candidates.csv");
      System.out.println("  nonredundant_candidates.csv");
      System.out.println("  candidate_daily_returns.csv");
      System.out.println("  correlation_matrix.csv");
      System.out.println("  portfolio_combinations.csv");
      System.out.println("  top20_portfolios_by_cagr.csv");
      System.out.println("  top20_portfolios_by_sharpe.csv");
      System.out.println();
      System.out.println(
          "IMPORTANT: these are in-sample discovery results. "
              + "Do not use them as OOS performance.");
    } finally {
      SpringApplication.exit(context);
    }
  }

  private static Candidate evaluateConfiguration(
      MarketData marketData,
      int[] localHours,
      List<LocalDate> dates,
      double[] sma,
      int hour,
      int smaLength,
      double distancePips,
      double tpPips,
      double slPips,
      int exitAfterCandles) {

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

    List<SMATrade> trades =
        ANALYZER.analyzeTrades(
            marketData,
            parameters,
            0,
            marketData.size() - 1,
            localHours,
            sma);

    trades.sort(Comparator.comparing(SMATrade::entryDate));

    double pf = profitFactor(trades);
    double netPips = totalNetPips(trades);
    double[] dailyReturns =
        buildDailyReturns(trades, dates, slPips);

    double finalEquity =
        compoundDailyReturns(dailyReturns, INITIAL_EQUITY);
    double cagr =
        calculateCagr(finalEquity, dates.get(0), dates.get(dates.size() - 1));
    double sharpe = dailySharpe(dailyReturns);
    double maxDd = maxDrawdownPercent(dailyReturns);
    double years = elapsedYears(dates.get(0), dates.get(dates.size() - 1));
    double operationsPerYear = years > 0.0 ? trades.size() / years : 0.0;

    return new Candidate(
        hour,
        smaLength,
        distancePips,
        slPips,
        exitAfterCandles,
        trades.size(),
        operationsPerYear,
        netPips,
        pf,
        sharpe,
        cagr,
        maxDd,
        finalEquity,
        trades,
        dailyReturns);
  }

  private static boolean passesCandidateFilters(Candidate candidate) {
    return candidate.operations > 0
        && candidate.profitFactor >= MIN_PROFIT_FACTOR
        && candidate.operationsPerYear >= MIN_OPERATIONS_PER_YEAR
        && candidate.dailySharpe >= MIN_DAILY_SHARPE
        && candidate.maxDrawdownPercent <= MAX_INDIVIDUAL_DRAWDOWN_PERCENT;
  }

  /**
   * Keeps at most one stop-loss variant for each signal family.
   * The selected SL maximizes daily Sharpe, then CAGR, then PF.
   */
  private static List<Candidate> selectNonRedundantCandidates(
      List<Candidate> candidates) {
    Map<String, Candidate> bestByFamily = new LinkedHashMap<>();

    for (Candidate candidate : candidates) {
      String key = String.format(
          Locale.US,
          "%d|%d|%.4f|%d",
          candidate.hour,
          candidate.smaLength,
          candidate.distancePips,
          candidate.exitAfterCandles);

      Candidate current = bestByFamily.get(key);
      if (current == null || isBetterFamilyCandidate(candidate, current)) {
        bestByFamily.put(key, candidate);
      }
    }

    return new ArrayList<>(bestByFamily.values());
  }

  private static boolean isBetterFamilyCandidate(
      Candidate candidate,
      Candidate current) {
    int sharpeComparison = Double.compare(candidate.dailySharpe, current.dailySharpe);
    if (sharpeComparison != 0) {
      return sharpeComparison > 0;
    }

    int cagrComparison = Double.compare(candidate.cagrPercent, current.cagrPercent);
    if (cagrComparison != 0) {
      return cagrComparison > 0;
    }

    return Double.compare(candidate.profitFactor, current.profitFactor) > 0;
  }

  private static void printCandidates(List<Candidate> candidates) {
    System.out.println();
    System.out.println(
        "==============================================================================================================");
    System.out.println(
        "              CANDIDATOS IN-SAMPLE - FILTROS DE ROBUSTEZ - ORDENADOS POR CAGR");
    System.out.println(
        "Filters: PF >= " + String.format(Locale.US, "%.2f", MIN_PROFIT_FACTOR)
            + ", Ops/Year >= " + String.format(Locale.US, "%.1f", MIN_OPERATIONS_PER_YEAR)
            + ", Daily Sharpe >= " + String.format(Locale.US, "%.2f", MIN_DAILY_SHARPE)
            + ", MaxDD <= " + String.format(Locale.US, "%.1f", MAX_INDIVIDUAL_DRAWDOWN_PERCENT) + "%");
    System.out.println(
        "==============================================================================================================");
    System.out.printf(
        Locale.US,
        "%-4s %-5s %-5s %-7s %-6s %-6s %-8s %-10s %-8s %-11s %-9s %-10s %-11s%n",
        "#",
        "Hour",
        "SMA",
        "Dist",
        "SL",
        "Exit",
        "Ops",
        "Ops/Year",
        "PF",
        "DailySharpe",
        "CAGR",
        "MaxDD",
        "FinalEq");
    System.out.println(
        "--------------------------------------------------------------------------------------------------------------");

    int rank = 1;
    for (Candidate c : candidates) {
      System.out.printf(
          Locale.US,
          "%-4d %-5d %-5d %-7.1f %-6.1f %-6d %-8d %-10.1f %-8s %-11.3f %-9.2f%% %-10.2f%% %-11.2f%n",
          rank++,
          c.hour,
          c.smaLength,
          c.distancePips,
          c.slPips,
          c.exitAfterCandles,
          c.operations,
          c.operationsPerYear,
          formatPf(c.profitFactor),
          c.dailySharpe,
          c.cagrPercent,
          c.maxDrawdownPercent,
          c.finalEquity);
    }

    if (candidates.isEmpty()) {
      System.out.println("No candidates passed the PF filter.");
    }

    System.out.println(
        "==============================================================================================================");
  }

  private static List<Portfolio> searchEqualWeightPortfolios(
      List<Candidate> candidates,
      CorrelationMatrix correlationMatrix,
      List<LocalDate> dates) {

    List<Portfolio> portfolios = new ArrayList<>();

    int maxSize =
        Math.min(MAX_STRATEGIES_PER_PORTFOLIO, candidates.size());

    for (int size = 1; size <= maxSize; size++) {
      int[] selected = new int[size];
      generateCombinations(
          candidates,
          correlationMatrix,
          dates,
          0,
          selected,
          0,
          portfolios);
    }

    portfolios.sort(
        Comparator.comparingDouble((Portfolio p) -> p.cagrPercent)
            .reversed()
            .thenComparing(Comparator.comparingDouble((Portfolio p) -> p.dailySharpe).reversed()));

    return portfolios;
  }

  private static void generateCombinations(
      List<Candidate> candidates,
      CorrelationMatrix correlationMatrix,
      List<LocalDate> dates,
      int start,
      int[] selected,
      int depth,
      List<Portfolio> portfolios) {

    if (depth == selected.length) {
      int strategyCount = selected.length;
      double weight = 1.0 / strategyCount;

      // Each strategy receives its portfolio weight. Therefore the maximum
      // aggregate risk is the configured risk per trade multiplied by the
      // sum of portfolio weights, not by the number of strategies.
      double aggregateRisk = RISK_PER_TRADE_PERCENT;
      if (aggregateRisk > MAX_PORTFOLIO_RISK_PERCENT + 1e-9) {
        return;
      }

      double[] dailyReturns = new double[dates.size()];
      double averageCorrelation = 0.0;
      int correlationPairs = 0;

      for (int i = 0; i < selected.length; i++) {
        Candidate candidate = candidates.get(selected[i]);

        for (int j = i + 1; j < selected.length; j++) {
          double pairCorrelation =
              correlationMatrix.values[selected[i]][selected[j]];
          if (pairCorrelation > MAX_PAIR_CORRELATION) {
            return;
          }
          averageCorrelation += pairCorrelation;
          correlationPairs++;
        }

        for (int d = 0; d < dailyReturns.length; d++) {
          dailyReturns[d] += candidate.dailyReturns[d] * weight;
        }
      }

      if (correlationPairs > 0) {
        averageCorrelation /= correlationPairs;
      }

      double finalEquity =
          compoundDailyReturns(dailyReturns, INITIAL_EQUITY);
      double cagr =
          calculateCagr(
              finalEquity,
              dates.get(0),
              dates.get(dates.size() - 1));
      double sharpe = dailySharpe(dailyReturns);
      double maxDd = maxDrawdownPercent(dailyReturns);

      portfolios.add(
          new Portfolio(
              Arrays.copyOf(selected, selected.length),
              weight,
              aggregateRisk,
              averageCorrelation,
              finalEquity,
              cagr,
              sharpe,
              maxDd));

      return;
    }

    for (int i = start;
        i <= candidates.size() - (selected.length - depth);
        i++) {
      selected[depth] = i;
      generateCombinations(
          candidates,
          correlationMatrix,
          dates,
          i + 1,
          selected,
          depth + 1,
          portfolios);
    }
  }

  private static void printPortfolios(List<Portfolio> portfolios) {
    System.out.println();
    System.out.println(
        "================================================================================================================");
    System.out.println(
        "              CARTERAS IN-SAMPLE - RIESGO AGREGADO MAXIMO "
            + String.format(Locale.US, "%.2f", MAX_PORTFOLIO_RISK_PERCENT)
            + "% - PESOS IGUALES");
    System.out.println(
        "================================================================================================================");
    System.out.printf(
        Locale.US,
        "%-4s %-28s %-8s %-9s %-10s %-11s %-10s %-10s %-11s%n",
        "#",
        "Strategies",
        "Weight",
        "Risk",
        "AvgCorr",
        "CAGR",
        "Sharpe",
        "MaxDD",
        "FinalEq");
    System.out.println(
        "----------------------------------------------------------------------------------------------------------------");

    System.out.println("Total valid portfolios: " + portfolios.size());
    int rank = 1;
    int rows = Math.min(100, portfolios.size());
    for (int i = 0; i < rows; i++) {
      Portfolio p = portfolios.get(i);
      System.out.printf(
          Locale.US,
          "%-4d %-28s %-8.2f %-9.2f %-10.3f %-11.2f%% %-10.3f %-10.2f%% %-11.2f%n",
          rank++,
          portfolioDescription(p),
          p.weight * 100.0,
          p.aggregateRiskPercent,
          p.averageCorrelation,
          p.cagrPercent,
          p.dailySharpe,
          p.maxDrawdownPercent,
          p.finalEquity);
    }

    if (portfolios.size() > 100) {
      System.out.println("... console output limited to top 100 portfolios by CAGR");
    }
    System.out.println(
        "================================================================================================================");
    if (portfolios.isEmpty()) {
      System.out.println("No portfolios passed the aggregate-risk constraint.");
    }
  }

  private static void printBestPortfolio(List<Portfolio> portfolios) {
    if (portfolios.isEmpty()) {
      return;
    }

    Portfolio best = portfolios.get(0);

    System.out.println("BEST PORTFOLIO BY IN-SAMPLE CAGR");
    System.out.println("--------------------------------");
    System.out.println("Strategies: " + portfolioDescription(best));
    System.out.printf(Locale.US, "Weight per strategy: %.2f%%%n", best.weight * 100.0);
    System.out.printf(Locale.US, "Aggregate risk: %.2f%%%n", best.aggregateRiskPercent);
    System.out.printf(Locale.US, "Average correlation: %.3f%n", best.averageCorrelation);
    System.out.printf(Locale.US, "CAGR: %.2f%%%n", best.cagrPercent);
    System.out.printf(Locale.US, "Daily Sharpe: %.3f%n", best.dailySharpe);
    System.out.printf(Locale.US, "MaxDD: %.2f%%%n", best.maxDrawdownPercent);
    System.out.printf(Locale.US, "Final equity: %.2f EUR%n", best.finalEquity);
  }

  private static String portfolioDescription(Portfolio p) {
    StringBuilder builder = new StringBuilder();

    for (int i = 0; i < p.selected.length; i++) {
      if (i > 0) {
        builder.append(" + ");
      }

      Candidate c = CANDIDATE_CONTEXT.get(p.selected[i]);
      builder
          .append(String.format(
              Locale.US,
              "h%02d/SMA%d/D%.0f/SL%.0f/E%d",
              c.hour,
              c.smaLength,
              c.distancePips,
              c.slPips,
              c.exitAfterCandles));
    }

    return builder.toString();
  }

  private static final List<Candidate> CANDIDATE_CONTEXT =
      new ArrayList<>();

  private static CorrelationMatrix calculateCorrelationMatrix(
      List<Candidate> candidates,
      List<LocalDate> dates) {

    CANDIDATE_CONTEXT.clear();
    CANDIDATE_CONTEXT.addAll(candidates);

    int n = candidates.size();
    double[][] values = new double[n][n];

    for (int i = 0; i < n; i++) {
      values[i][i] = 1.0;
      for (int j = i + 1; j < n; j++) {
        double correlation =
            correlation(candidates.get(i).dailyReturns, candidates.get(j).dailyReturns);
        values[i][j] = correlation;
        values[j][i] = correlation;
      }
    }

    return new CorrelationMatrix(values);
  }

  private static void printCorrelationMatrix(
      List<Candidate> candidates,
      CorrelationMatrix matrix) {

    System.out.println();
    System.out.println("CORRELATION MATRIX - TOP CANDIDATES BY CAGR");
    System.out.println("--------------------------------------------");

    System.out.printf("%-28s", "Strategy");
    for (int i = 0; i < candidates.size(); i++) {
      System.out.printf(Locale.US, " %8s", "S" + (i + 1));
    }
    System.out.println();

    for (int i = 0; i < candidates.size(); i++) {
      Candidate c = candidates.get(i);
      System.out.printf(
          Locale.US,
          "S%-27d",
          i + 1);

      for (int j = 0; j < candidates.size(); j++) {
        System.out.printf(Locale.US, " %8.3f", matrix.values[i][j]);
      }
      System.out.println(
          String.format(
              Locale.US,
              "   h%02d SMA%d D%.0f SL%.0f",
              c.hour,
              c.smaLength,
              c.distancePips,
              c.slPips));
    }
  }

  private static void writeCorrelationMatrix(
      List<Candidate> candidates,
      CorrelationMatrix matrix,
      Path file)
      throws IOException {

    System.out.println("Writing " + file.getFileName() + " ...");

    try (BufferedWriter writer =
        Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {

      writer.write("strategy");
      for (int i = 0; i < candidates.size(); i++) {
        writer.write(",S" + (i + 1));
      }
      writer.newLine();

      for (int i = 0; i < candidates.size(); i++) {
        writer.write("S" + (i + 1));
        for (int j = 0; j < candidates.size(); j++) {
          writer.write(String.format(Locale.US, ",%.8f", matrix.values[i][j]));
        }
        writer.newLine();
      }
    }

    System.out.println("Finished " + file.getFileName());
  }

  private static void writeCandidatesCsv(
      List<Candidate> candidates,
      Path file) throws IOException {

    System.out.println("Writing " + file.getFileName() + " ...");
    try (BufferedWriter writer =
        Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
      writer.write(
          "strategy,hour,smaLength,distancePips,slPips,exitAfterCandles,operations,operationsPerYear,netPips,profitFactor,dailySharpe,maxDrawdownPercent,cagrPercent,finalEquity");
      writer.newLine();
      for (int i = 0; i < candidates.size(); i++) {
        Candidate c = candidates.get(i);
        writer.write(String.format(
            Locale.US,
            "S%d,%d,%d,%.4f,%.4f,%d,%d,%.6f,%.6f,%.6f,%.6f,%.6f,%.6f,%.6f",
            i + 1, c.hour, c.smaLength, c.distancePips, c.slPips,
            c.exitAfterCandles, c.operations, c.operationsPerYear, c.netPips,
            c.profitFactor, c.dailySharpe, c.maxDrawdownPercent,
            c.cagrPercent, c.finalEquity));
        writer.newLine();
      }
    }
    System.out.println("Finished " + file.getFileName());
  }

  private static void writeCandidateDailyReturns(
      List<Candidate> candidates,
      List<LocalDate> dates,
      Path file)
      throws IOException {

    System.out.println("Writing " + file.getFileName() + " ...");

    try (BufferedWriter writer =
        Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {

      writer.write("date");
      for (int i = 0; i < candidates.size(); i++) {
        writer.write(",S" + (i + 1));
      }
      writer.newLine();

      for (int d = 0; d < dates.size(); d++) {
        writer.write(dates.get(d).toString());
        for (Candidate candidate : candidates) {
          writer.write(String.format(Locale.US, ",%.10f", candidate.dailyReturns[d]));
        }
        writer.newLine();
      }
    }

    System.out.println("Finished " + file.getFileName());
  }

  private static void writeTopPortfolios(
      List<Portfolio> portfolios,
      Path file,
      Comparator<Portfolio> comparator) throws IOException {

    List<Portfolio> top = new ArrayList<>(portfolios);
    top.sort(comparator);
    if (top.size() > 20) {
      top = new ArrayList<>(top.subList(0, 20));
    }

    System.out.println("Writing " + file.getFileName() + " ...");
    try (BufferedWriter writer =
        Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
      writer.write(
          "rank,strategies,weightPercent,aggregateRiskPercent,averageCorrelation,cagrPercent,dailySharpe,maxDrawdownPercent,finalEquity");
      writer.newLine();
      for (int i = 0; i < top.size(); i++) {
        Portfolio p = top.get(i);
        writer.write(String.format(
            Locale.US,
            "%d,%s,%.4f,%.4f,%.8f,%.8f,%.8f,%.8f,%.6f",
            i + 1, portfolioDescription(p).replace(',', ';'), p.weight * 100.0,
            p.aggregateRiskPercent, p.averageCorrelation, p.cagrPercent,
            p.dailySharpe, p.maxDrawdownPercent, p.finalEquity));
        writer.newLine();
      }
    }
    System.out.println("Finished " + file.getFileName());
  }

  private static void writePortfolios(
      List<Portfolio> portfolios,
      Path file)
      throws IOException {

    System.out.println("Writing " + file.getFileName() + " ...");

    try (BufferedWriter writer =
        Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {

      writer.write(
          "rank,strategies,weightPercent,aggregateRiskPercent,averageCorrelation,"
              + "cagrPercent,dailySharpe,maxDrawdownPercent,finalEquity");
      writer.newLine();

      int rank = 1;
      for (Portfolio p : portfolios) {
        writer.write(
            String.format(
                Locale.US,
                "%d,%s,%.4f,%.4f,%.8f,%.8f,%.8f,%.8f,%.6f",
                rank++,
                portfolioDescription(p).replace(',', ';'),
                p.weight * 100.0,
                p.aggregateRiskPercent,
                p.averageCorrelation,
                p.cagrPercent,
                p.dailySharpe,
                p.maxDrawdownPercent,
                p.finalEquity));
        writer.newLine();
      }
    }

    System.out.println("Finished " + file.getFileName());
  }

  private static void appendCandidate(
      Path file,
      Candidate candidate)
      throws IOException {

    try (BufferedWriter writer =
        Files.newBufferedWriter(
            file,
            StandardCharsets.UTF_8,
            java.nio.file.StandardOpenOption.APPEND)) {

      writer.write(
          String.format(
              Locale.US,
              "%d,%d,%.4f,%.4f,%.4f,%d,%d,%.6f,%.6f,%.6f,%.6f,%.6f,%.6f,%.6f",
              candidate.hour,
              candidate.smaLength,
              candidate.distancePips,
              TP_PIPS,
              candidate.slPips,
              candidate.exitAfterCandles,
              candidate.operations,
              candidate.operationsPerYear,
              candidate.netPips,
              candidate.profitFactor,
              candidate.dailySharpe,
              candidate.maxDrawdownPercent,
              candidate.cagrPercent,
              candidate.finalEquity));
      writer.newLine();
    }
  }

  private static void writeSweepHeader(Path file) throws IOException {
    try (BufferedWriter writer =
        Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
      writer.write(
          "hour,smaLength,distancePips,tpPips,slPips,exitAfterCandles,operations,"
              + "operationsPerYear,netPips,profitFactor,dailySharpe,maxDrawdownPercent,"
              + "cagrPercent,finalEquity");
      writer.newLine();
    }
  }

  private static double[] buildDailyReturns(
      List<SMATrade> trades,
      List<LocalDate> dates,
      double slPips) {

    if (slPips <= 0.0) {
      throw new IllegalArgumentException("SL must be > 0");
    }

    List<SMATrade> byEntry = new ArrayList<>(trades);
    byEntry.sort(Comparator.comparing(SMATrade::entryDate));

    /*
     * Size every position at entry from the realized equity available at that
     * moment. This is the same risk model used by the existing simple runner.
     */
    List<SizedTrade> sizedTrades = new ArrayList<>();
    List<SizedTrade> pending = new ArrayList<>();
    double balance = INITIAL_EQUITY;

    for (SMATrade trade : byEntry) {
      for (int i = pending.size() - 1; i >= 0; i--) {
        SizedTrade pendingTrade = pending.get(i);

        if (!pendingTrade.trade.exitDate().isAfter(trade.entryDate())) {
          balance += pendingTrade.pnl;
          pending.remove(i);
        }
      }

      double riskAmount =
          balance * RISK_PER_TRADE_PERCENT / 100.0;
      double pnl =
          riskAmount * trade.netPips() / slPips;

      SizedTrade sizedTrade = new SizedTrade(trade, pnl);
      sizedTrades.add(sizedTrade);
      pending.add(sizedTrade);
    }

    Map<LocalDate, Double> dailyPnl = new HashMap<>();

    for (SizedTrade sizedTrade : sizedTrades) {
      LocalDate date =
          toMadrid(sizedTrade.trade.exitDate()).toLocalDate();
      dailyPnl.merge(date, sizedTrade.pnl, Double::sum);
    }

    double[] returns = new double[dates.size()];
    double equity = INITIAL_EQUITY;

    for (int i = 0; i < dates.size(); i++) {
      double pnl = dailyPnl.getOrDefault(dates.get(i), 0.0);
      returns[i] = equity == 0.0 ? 0.0 : pnl / equity;
      equity += pnl;
    }

    return returns;
  }

  private static double compoundDailyReturns(
      double[] dailyReturns,
      double initialEquity) {

    double equity = initialEquity;

    for (double dailyReturn : dailyReturns) {
      equity *= 1.0 + dailyReturn;
      if (equity <= 0.0) {
        return 0.0;
      }
    }

    return equity;
  }

  private static double dailySharpe(double[] returns) {
    if (returns.length < 2) {
      return 0.0;
    }

    double mean = 0.0;
    for (double value : returns) {
      mean += value;
    }
    mean /= returns.length;

    double variance = 0.0;
    for (double value : returns) {
      double difference = value - mean;
      variance += difference * difference;
    }

    variance /= returns.length - 1;
    double std = Math.sqrt(variance);

    return std == 0.0 ? 0.0 : mean / std * Math.sqrt(TRADING_DAYS_PER_YEAR);
  }

  private static double maxDrawdownPercent(double[] returns) {
    double equity = INITIAL_EQUITY;
    double peak = equity;
    double maxDrawdown = 0.0;

    for (double dailyReturn : returns) {
      equity *= 1.0 + dailyReturn;
      peak = Math.max(peak, equity);

      if (peak > 0.0) {
        maxDrawdown =
            Math.max(maxDrawdown, (peak - equity) / peak * 100.0);
      }
    }

    return maxDrawdown;
  }

  private static double correlation(double[] a, double[] b) {
    if (a.length != b.length || a.length < 2) {
      return 0.0;
    }

    double meanA = mean(a);
    double meanB = mean(b);

    double covariance = 0.0;
    double varianceA = 0.0;
    double varianceB = 0.0;

    for (int i = 0; i < a.length; i++) {
      double da = a[i] - meanA;
      double db = b[i] - meanB;
      covariance += da * db;
      varianceA += da * da;
      varianceB += db * db;
    }

    if (varianceA == 0.0 || varianceB == 0.0) {
      return 0.0;
    }

    return covariance / Math.sqrt(varianceA * varianceB);
  }

  private static double mean(double[] values) {
    double sum = 0.0;
    for (double value : values) {
      sum += value;
    }
    return sum / values.length;
  }

  private static double calculateCagr(
      double finalEquity,
      LocalDate start,
      LocalDate end) {

    double years = elapsedYears(start, end);

    if (years <= 0.0 || finalEquity <= 0.0) {
      return -100.0;
    }

    return (Math.pow(finalEquity / INITIAL_EQUITY, 1.0 / years) - 1.0) * 100.0;
  }

  private static double elapsedYears(LocalDate start, LocalDate end) {
    return Math.max(
        1.0 / TRADING_DAYS_PER_YEAR,
        java.time.temporal.ChronoUnit.DAYS.between(start, end) / 365.25);
  }

  private static LocalDate firstDate(MarketData marketData) {
    return toMadrid(marketData.get(0).date()).toLocalDate();
  }

  private static LocalDate lastDate(MarketData marketData) {
    return toMadrid(marketData.get(marketData.size() - 1).date()).toLocalDate();
  }

  private static List<LocalDate> buildDates(MarketData marketData) {
    LocalDate start = firstDate(marketData);
    LocalDate end = lastDate(marketData);

    List<LocalDate> dates = new ArrayList<>();

    for (LocalDate date = start;
        !date.isAfter(end);
        date = date.plusDays(1)) {
      dates.add(date);
    }

    return dates;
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

  private static String formatPf(double pf) {
    return Double.isInfinite(pf)
        ? "INF"
        : String.format(Locale.US, "%.2f", pf);
  }

  private static void printHeader(String file) {
    System.out.println("============================================================");
    System.out.println("SMA Mean Reverting - IN-SAMPLE DISCOVERY");
    System.out.println("============================================================");
    System.out.println("File: " + file);
    System.out.println("Dataset: COMPLETE DATASET AS TRAINING");
    System.out.println("PF filter: >= " + MIN_PROFIT_FACTOR);
    System.out.println("Risk per trade: " + RISK_PER_TRADE_PERCENT + "%");
    System.out.println("Max portfolio aggregate risk: "
        + MAX_PORTFOLIO_RISK_PERCENT + "%");
    System.out.println("Portfolio weights: equal");
    System.out.println("============================================================");
    System.out.println();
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
        System.out.println(
            "CSV loader: " + loader.getClass().getSimpleName());
        return loader.load(file);
      }
    }

    throw new IllegalArgumentException(
        "No CSV loader supports header: " + header);
  }

  private static LocalDateTime toMadrid(LocalDateTime utcDateTime) {
    return utcDateTime
        .atZone(ZoneOffset.UTC)
        .withZoneSameInstant(MADRID_ZONE)
        .toLocalDateTime();
  }

  private static List<Integer> intRange(
      int min,
      int max,
      int step) {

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

    if (values.get(values.size() - 1) != max) {
      values.add(max);
    }

    return values;
  }

  private static List<Double> doubleRange(
      double min,
      double max,
      double step) {

    if (step <= 0.0 || min > max) {
      throw new IllegalArgumentException("Invalid double range");
    }

    List<Double> values = new ArrayList<>();

    for (double value = min;
        value <= max + step * 1e-9;
        value += step) {
      values.add(Math.min(value, max));
    }

    if (values.isEmpty()
        || Math.abs(values.get(values.size() - 1) - max) > step * 1e-9) {
      values.add(max);
    }

    return values;
  }

  private record SizedTrade(
      SMATrade trade,
      double pnl) {}

  private static final class Candidate {
    private final int hour;
    private final int smaLength;
    private final double distancePips;
    private final double slPips;
    private final int exitAfterCandles;
    private final int operations;
    private final double operationsPerYear;
    private final double netPips;
    private final double profitFactor;
    private final double dailySharpe;
    private final double cagrPercent;
    private final double maxDrawdownPercent;
    private final double finalEquity;
    private final List<SMATrade> trades;
    private double[] dailyReturns;

    private Candidate(
        int hour,
        int smaLength,
        double distancePips,
        double slPips,
        int exitAfterCandles,
        int operations,
        double operationsPerYear,
        double netPips,
        double profitFactor,
        double dailySharpe,
        double cagrPercent,
        double maxDrawdownPercent,
        double finalEquity,
        List<SMATrade> trades,
        double[] dailyReturns) {
      this.hour = hour;
      this.smaLength = smaLength;
      this.distancePips = distancePips;
      this.slPips = slPips;
      this.exitAfterCandles = exitAfterCandles;
      this.operations = operations;
      this.operationsPerYear = operationsPerYear;
      this.netPips = netPips;
      this.profitFactor = profitFactor;
      this.dailySharpe = dailySharpe;
      this.cagrPercent = cagrPercent;
      this.maxDrawdownPercent = maxDrawdownPercent;
      this.finalEquity = finalEquity;
      this.trades = trades;
      this.dailyReturns = dailyReturns;
    }
  }

  private record CorrelationMatrix(double[][] values) {}

  private static final class Portfolio {
    private final int[] selected;
    private final double weight;
    private final double aggregateRiskPercent;
    private final double averageCorrelation;
    private final double finalEquity;
    private final double cagrPercent;
    private final double dailySharpe;
    private final double maxDrawdownPercent;

    private Portfolio(
        int[] selected,
        double weight,
        double aggregateRiskPercent,
        double averageCorrelation,
        double finalEquity,
        double cagrPercent,
        double dailySharpe,
        double maxDrawdownPercent) {
      this.selected = selected;
      this.weight = weight;
      this.aggregateRiskPercent = aggregateRiskPercent;
      this.averageCorrelation = averageCorrelation;
      this.finalEquity = finalEquity;
      this.cagrPercent = cagrPercent;
      this.dailySharpe = dailySharpe;
      this.maxDrawdownPercent = maxDrawdownPercent;
    }
  }
}
