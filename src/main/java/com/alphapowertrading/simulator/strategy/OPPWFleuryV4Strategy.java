package com.alphapowertrading.simulator.strategy;

import com.alphapowertrading.simulator.config.SimulatorProperties;
import com.alphapowertrading.simulator.core.broker.Broker;
import com.alphapowertrading.simulator.core.broker.BuyType;
import com.alphapowertrading.simulator.core.market.Candle;
import com.alphapowertrading.simulator.core.market.MarketContext;
import com.alphapowertrading.simulator.core.market.MarketData;
import com.alphapowertrading.simulator.core.strategy.Strategy;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.List;
import java.util.Random;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component("fleuryv4")
public class OPPWFleuryV4Strategy implements Strategy {

  private static final double ENTRY_SLIPPAGE = 0.000;
  private static final double ENTRY_BIAS = 0.000;
  private static final double CURRENT_LOSS = 0.00;
  private static final double WEEKLY_CLOSE_PROBABILITY = 1.0;
  private static final int TRADING_DAYS_PER_YEAR = 252;
  private static final int TRADING_DAYS_PER_MONTH = 21;
  private static final double OPENTPOFFSET = 0.01;

  private final double tp;
  private final double tph;
  private final double sl;
  private final double openGap;
  private final boolean sharpeFilterEnabled;
  private final List<Integer> sharpeFilterMonths;
  private final double sharpeFilterThreshold;
  private final boolean smaFilterEnabled;
  private final int smaFilterPeriod;
  private final Random random = new Random(12345L);

  private Broker unfilteredBroker;

  @Autowired
  public OPPWFleuryV4Strategy(SimulatorProperties properties) {
    this(0.00, 0.99, 0.02, 0.99, properties);
  }

  public OPPWFleuryV4Strategy() {
    this(0.00, 0.99, 0.02, 0.99, false, List.of(6, 12), 0.0);
  }

  public OPPWFleuryV4Strategy(
      double tp,
      double tph,
      double sl,
      double openGap) {
    this(tp, tph, sl, openGap, false, List.of(6, 12), 0.0);
  }

  public OPPWFleuryV4Strategy(
      double tp,
      double tph,
      double sl,
      double openGap,
      SimulatorProperties properties) {
    this(
        tp,
        tph,
        sl,
        openGap,
        properties.sharpeFilterEnabled(),
        properties.sharpeFilterMonths(),
        properties.sharpeFilterThreshold(),
        properties.smaFilterEnabled(),
        properties.smaFilterPeriod());
  }

  public OPPWFleuryV4Strategy(
      double tp,
      double tph,
      double sl,
      double openGap,
      boolean sharpeFilterEnabled,
      List<Integer> sharpeFilterMonths,
      double sharpeFilterThreshold) {
    this(
        tp,
        tph,
        sl,
        openGap,
        sharpeFilterEnabled,
        sharpeFilterMonths,
        sharpeFilterThreshold,
        false,
        280);
  }

  public OPPWFleuryV4Strategy(
      double tp,
      double tph,
      double sl,
      double openGap,
      boolean sharpeFilterEnabled,
      List<Integer> sharpeFilterMonths,
      double sharpeFilterThreshold,
      boolean smaFilterEnabled,
      int smaFilterPeriod) {
    this.tp = tp;
    this.tph = tph;
    this.sl = sl;
    this.openGap = openGap;
    this.sharpeFilterEnabled = sharpeFilterEnabled;
    this.sharpeFilterMonths = validateSharpeMonths(sharpeFilterMonths);
    this.sharpeFilterThreshold = sharpeFilterThreshold;
    this.smaFilterEnabled = smaFilterEnabled;
    this.smaFilterPeriod = validateSmaPeriod(smaFilterPeriod);
  }

  @Override
  public void initialize(Broker broker, MarketData marketData) {
    random.setSeed(12345L);
    unfilteredBroker =
        new Broker(broker.initialCapital(), false, broker.commissionRate(), broker.spread());
  }

  @Override
  public void onCandle(MarketContext context, Broker broker) {
    boolean sharpeFilterAllowed = isSharpeFilterAllowed();

    // The shadow broker always runs the original, unfiltered strategy.
    // Its equity curve is therefore independent of the filter being tested.
    processCandle(context, unfilteredBroker, true);

    // The real broker applies the Sharpe filter only to new entries.
    processCandle(context, broker, sharpeFilterAllowed);

    unfilteredBroker.recordEquity(context.candle().close());
  }

  private void managePosition(MarketContext context, Broker broker) {
    Candle candle = context.candle();
    Candle ycandle = context.marketData().get(context.index() - 1);
    long todayOpen = candle.open();
    long todayLow = candle.low();
    long todayHigh = candle.high();
    long todayClose = candle.close();
    long entry = broker.position().entryPrice();
    DayOfWeek dayOfWeek = candle.date().getDayOfWeek();
    long targetTp = (long) (entry * (1 + tp));
    long targetSl = (long) (entry * (1 - sl));

    if (broker.hasOpenPosition() && todayOpen >= targetTp) {
      targetTp = (long) (todayOpen * (1+OPENTPOFFSET));
      if (todayHigh >= targetTp) {
        broker.sell(candle.date(), targetTp, "OPEN TP " + dayOfWeek);
      }
    }

    if (broker.hasOpenPosition()
            && todayOpen < entry
            && dayOfWeek.ordinal() >= DayOfWeek.THURSDAY.ordinal()) {
      targetTp = (long) (todayOpen * (1+OPENTPOFFSET));
      if (todayHigh >= targetTp) {
        broker.sell(candle.date(), targetTp, "OPEN<ENTRY TP " + dayOfWeek);
      }
    }

    if (broker.hasOpenPosition() && todayClose < targetSl) {
      broker.sell(candle.date(), todayClose, "SL CLOSE " + dayOfWeek);
    }

    double profitFromMonday = (double) (todayClose - entry) / entry;
    if (!broker.hasOpenPosition()
            && profitFromMonday < -0.00
            && candle.date().getDayOfWeek() == DayOfWeek.TUESDAY
            && isSmaFilterAllowed(context)
    ) {
      buy(context, context.index(), candle.close(), 1.0, broker, BuyType.NO_LUNES);
    }

    if (broker.hasOpenPosition() && candle.date().getDayOfWeek() == DayOfWeek.FRIDAY) {
      broker.sell(candle.date(), candle.close(), "WEEKLY_CLOSE");
    }
  }

  private void processCandle(
      MarketContext context,
      Broker broker,
      boolean allowNewEntries) {
    Candle candle = context.candle();
    Candle ycandle = null;

    if (context.isFirstCandle()) {
      return;
    }

    if (broker.hasOpenPosition()) {
      managePosition(context, broker);
      return;
    }

    if (context.index() >= 1) {
      ycandle = context.marketData().get(context.index() - 1);
      double openDiffPer = (double) (candle.open() - ycandle.close()) / ycandle.close();

      boolean smaFilterAllowed = isSmaFilterAllowed(context);

      if (allowNewEntries
          && smaFilterAllowed
          && isMonday(candle)
          && !candle.date().equals(LocalDate.of(2020, 11, 9))) {

        double shareFactor = 1.0;
        long entry = (long) (candle.open() * (1 + 0.00));

        if (openDiffPer >= 0.00) {
          shareFactor = 0.6;
        }
        if (candle.high()>=entry && candle.low()<=entry) {
          buy(context, context.index(), entry, shareFactor, broker, BuyType.LUNES);
        }
      }
    }
  }

  private boolean isSharpeFilterAllowed() {
    if (!sharpeFilterEnabled) {
      return true;
    }

    if (unfilteredBroker == null) {
      return false;
    }

    for (int months : sharpeFilterMonths) {
      double sharpe = calculateRollingSharpe(unfilteredBroker.equityCurve(), months);
      if (!Double.isFinite(sharpe) || sharpe < sharpeFilterThreshold) {
        return false;
      }
    }

    return true;
  }

  private double calculateRollingSharpe(List<Double> equityCurve, int months) {
    int requiredReturns = months * TRADING_DAYS_PER_MONTH;

    if (equityCurve.size() < requiredReturns + 1) {
      return Double.NaN;
    }

    int start = equityCurve.size() - requiredReturns - 1;
    double sum = 0.0;
    double sumSquares = 0.0;
    int observations = 0;

    for (int i = start + 1; i < equityCurve.size(); i++) {
      double previousEquity = equityCurve.get(i - 1);
      double currentEquity = equityCurve.get(i);

      if (previousEquity <= 0.0 || currentEquity <= 0.0) {
        return Double.NaN;
      }

      double dailyReturn = currentEquity / previousEquity - 1.0;
      sum += dailyReturn;
      sumSquares += dailyReturn * dailyReturn;
      observations++;
    }

    if (observations < 2) {
      return Double.NaN;
    }

    double mean = sum / observations;
    double variance =
        (sumSquares - observations * mean * mean) / (observations - 1);

    if (variance <= 0.0) {
      return 0.0;
    }

    return mean / Math.sqrt(variance) * Math.sqrt(TRADING_DAYS_PER_YEAR);
  }

  /**
   * Allows new entries only when the previous completed candle closed above the configured SMA.
   *
   * <p>The SMA is calculated using data up to the previous candle, so the current candle's close
   * is never used to decide an entry on the current candle.
   */
  private boolean isSmaFilterAllowed(MarketContext context) {
    if (!smaFilterEnabled) {
      return true;
    }

    int previousIndex = context.index() - 1;
    if (previousIndex < smaFilterPeriod - 1) {
      return false;
    }

    double sum = 0.0;
    for (int i = previousIndex - smaFilterPeriod + 1; i <= previousIndex; i++) {
      sum += context.marketData().get(i).close();
    }

    double sma = sum / smaFilterPeriod;
    double previousClose = context.marketData().get(previousIndex).close();

    return previousClose > sma;
  }

  private int validateSmaPeriod(int period) {
    if (period < 1) {
      throw new IllegalArgumentException("SMA filter period must be greater than 0");
    }

    return period;
  }

  private List<Integer> validateSharpeMonths(List<Integer> months) {
    if (months == null || months.isEmpty()) {
      return List.of(6, 12);
    }

    if (months.stream().anyMatch(month -> month < 1 || month > 24)) {
      throw new IllegalArgumentException("Sharpe filter months must be between 1 and 24");
    }

    return List.copyOf(months);
  }



  private void buy(
      MarketContext context,
      int index,
      long reentry,
      double shareFactor,
      Broker broker,
      BuyType buyType) {
    Candle candle = context.candle();
    double price = reentry * 0.01;
    int shares = (int) (broker.cash() * shareFactor / price);

    if (shares > 0) {
      broker.buy(candle.date(), index, reentry, shares, buyType);
    }
  }

  private boolean isMonday(Candle candle) {
    return candle.date().getDayOfWeek() == DayOfWeek.MONDAY;
  }
}
