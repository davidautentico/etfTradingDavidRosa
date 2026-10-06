package com.alphapowertrading.simulator.strategy;

import com.alphapowertrading.simulator.core.broker.Broker;
import com.alphapowertrading.simulator.core.broker.BuyType;
import com.alphapowertrading.simulator.core.market.Candle;
import com.alphapowertrading.simulator.core.market.MarketContext;
import com.alphapowertrading.simulator.core.market.MarketData;
import com.alphapowertrading.simulator.core.strategy.Strategy;
import org.springframework.stereotype.Component;

/**
 * Long-only daily mean-reversion strategy applicable to any configured market symbol.
 *
 * <p>Rules:
 *
 * <ul>
 *   <li>Calculate SMA and sample standard deviation using the current close and the previous
 *       {@code lookback - 1} closes.
 *   <li>Open the first tranche when the z-score is below {@code entryZScore}.
 *   <li>Add one equal tranche whenever the close falls below the previous entry price.
 *   <li>Close the complete position when the close is above the same SMA.
 * </ul>
 *
 * <p>The default configuration is SMA(5), entry z-score -1.0 and four equal tranches.
 */
@Component("zscoremr")
public class ZScoreMRStrategy implements Strategy {

  private static final int DEFAULT_LOOKBACK = 4;
  private static final double DEFAULT_ENTRY_Z_SCORE = -1.0;
  private static final int DEFAULT_MAX_ENTRIES = 3;

  private final int lookback;
  private final double entryZScore;
  private final int maxEntries;

  private int entries;
  private long lastEntryPrice;

  public ZScoreMRStrategy() {
    this(DEFAULT_LOOKBACK, DEFAULT_ENTRY_Z_SCORE, DEFAULT_MAX_ENTRIES);
  }

  public ZScoreMRStrategy(
      int lookback, double entryZScore, int maxEntries) {

    if (lookback < 2) {
      throw new IllegalArgumentException("Lookback must be at least 2");
    }

    if (maxEntries < 1) {
      throw new IllegalArgumentException("Max entries must be at least 1");
    }

    if (!Double.isFinite(entryZScore)) {
      throw new IllegalArgumentException("Entry z-score must be finite");
    }

    this.lookback = lookback;
    this.entryZScore = entryZScore;
    this.maxEntries = maxEntries;
  }

  @Override
  public void initialize(Broker broker, MarketData marketData) {
    entries = 0;
    lastEntryPrice = 0;
  }

  @Override
  public void onCandle(MarketContext context, Broker broker) {
    if (!hasEnoughHistory(context)) {
      return;
    }

    Candle candle = context.candle();
    Statistics statistics = calculateStatistics(context);

    if (broker.hasOpenPosition()) {
      /*
       * Exit is evaluated before a new tranche. This prevents adding to a position
       * on the same candle on which the mean-reversion exit is triggered.
       */
      if (candle.close() > statistics.sma()) {
        broker.sell(candle.date(), candle.close(), "SMA_EXIT");
        entries = 0;
        lastEntryPrice = 0;
        return;
      }

      if (entries < maxEntries && candle.close() < lastEntryPrice) {
        addTranche(context, broker);
      }

      return;
    }

    if (statistics.zScore() < entryZScore) {
      openFirstTranche(context, broker);
    }
  }

  private void openFirstTranche(MarketContext context, Broker broker) {
    Candle candle = context.candle();

    int shares = calculateTrancheShares(broker, candle.close());

    if (shares <= 0) {
      return;
    }

    broker.buy(
        candle.date(),
        context.index(),
        candle.close(),
        shares,
        BuyType.NO_LUNES);

    if (broker.hasOpenPosition()) {
      entries = 1;
      lastEntryPrice = candle.close();
    }
  }

  private void addTranche(MarketContext context, Broker broker) {
    Candle candle = context.candle();

    int shares = calculateTrancheShares(broker, candle.close());

    if (shares <= 0) {
      return;
    }

    broker.addToLongPosition(
        candle.date(),
        context.index(),
        candle.close(),
        shares,
        BuyType.NO_LUNES);

    if (broker.position() != null
        && broker.position().quantity() > 0
        && broker.position().side()
            == com.alphapowertrading.simulator.core.broker.PositionSide.LONG) {
      entries++;
      lastEntryPrice = candle.close();
    }
  }

  /**
   * Calculates the number of unleveraged shares corresponding to one equal tranche.
   *
   * <p>The broker applies the configured leverage to this quantity.
   */
  private int calculateTrancheShares(Broker broker, long price) {
    double adjustedPrice = price * 0.01;

    if (adjustedPrice <= 0.0) {
      return 0;
    }

    return (int) Math.floor(
        (broker.initialCapital() / maxEntries) / adjustedPrice);
  }

  private Statistics calculateStatistics(MarketContext context) {
    MarketData marketData = context.marketData();
    int index = context.index();

    double sum = 0.0;

    for (int i = index - lookback + 1; i <= index; i++) {
      sum += marketData.get(i).close();
    }

    double mean = sum / lookback;

    double squaredDeviationSum = 0.0;

    for (int i = index - lookback + 1; i <= index; i++) {
      double deviation = marketData.get(i).close() - mean;
      squaredDeviationSum += deviation * deviation;
    }

    double standardDeviation =
        Math.sqrt(squaredDeviationSum / (lookback - 1));

    double zScore =
        standardDeviation == 0.0
            ? 0.0
            : (context.candle().close() - mean) / standardDeviation;

    return new Statistics(mean, zScore);
  }

  private boolean hasEnoughHistory(MarketContext context) {
    return context.index() >= lookback - 1;
  }

  private record Statistics(double sma, double zScore) {}
}
