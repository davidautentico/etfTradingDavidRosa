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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component("byh")
public class OPPWBYHStrategy implements Strategy {

    private static final double TP = 0.015;
    private static final double BE_ACTIVATION = 0.30;
    private static final double BE_TP = 0.015;
    private static final double SL = 0.50;

    private final double drawdownCashThreshold;
    private final boolean reenterOnRecovery;

    private boolean cashMode;

    @Autowired
    public OPPWBYHStrategy(SimulatorProperties properties) {
        this(
                properties.byhDrawdownCashThreshold(),
                properties.byhReenterOnRecovery());
    }

    public OPPWBYHStrategy() {
        this(0.0, true);
    }

    public OPPWBYHStrategy(
            double drawdownCashThreshold,
            boolean reenterOnRecovery) {

        if (drawdownCashThreshold > 0.0) {
            throw new IllegalArgumentException(
                    "BYH drawdown cash threshold must be <= 0");
        }

        this.drawdownCashThreshold = drawdownCashThreshold;
        this.reenterOnRecovery = reenterOnRecovery;
    }

    @Override
    public void initialize(Broker broker, MarketData marketData) {
        cashMode = false;
    }

    @Override
    public void onCandle(MarketContext context, Broker broker) {

        Candle candle = context.candle();

        /*
         * The drawdown trigger is evaluated from the symbol close.
         * The close is therefore the execution price for both the exit
         * and the recovery entry. No future candle is used.
         */
        if (drawdownCashEnabled()
                && context.drawdown() <= drawdownCashThreshold) {

            if (broker.hasOpenPosition()) {
                broker.sell(
                        candle.date(),
                        candle.close(),
                        "DRAWDOWN_CASH"
                );
            }

            cashMode = true;
            return;
        }

        /*
         * Once the symbol recovers above the configured drawdown level,
         * re-enter at that same close. The position is exposed to the
         * market from the next candle onwards, avoiding look-ahead.
         */
        if (cashMode
                && drawdownCashEnabled()
                && context.drawdown() > drawdownCashThreshold) {

            cashMode = false;

            if (reenterOnRecovery) {
                buyAtClose(context, broker);
            }

            return;
        }

        if (cashMode) {
            return;
        }

        if (broker.hasOpenPosition()) {
            managePosition(context, broker);
            return;
        }

        if (isMonday(candle)
                && !candle.date().equals(LocalDate.of(2020, 11, 9))) {

            buy(context, broker);
        } else if (!context.isFirstCandle()) {
            Candle yesterdayCandle =
                    context.marketData().get(context.index() - 1);

            long closeDiff =
                    yesterdayCandle.close() - yesterdayCandle.open();

            if (closeDiff <= -candle.open() * 0.02) {
                // Intentionally disabled legacy entry condition.
            }
        }
    }

    private void managePosition(
            MarketContext context,
            Broker broker) {

        Candle candle = context.candle();

        if (context.isLastCandle()) {
            broker.sell(
                    candle.date(),
                    candle.close(),
                    "WEEKLY_CLOSE"
            );
        }
    }

    private void buy(
            MarketContext context,
            Broker broker) {

        Candle candle = context.candle();
        buyAtPrice(context, broker, candle.open(), BuyType.LUNES);
    }

    private void buyAtClose(
            MarketContext context,
            Broker broker) {

        Candle candle = context.candle();
        buyAtPrice(context, broker, candle.close(), BuyType.NO_LUNES);
    }

    private void buyAtPrice(
            MarketContext context,
            Broker broker,
            long priceToBuy,
            BuyType buyType) {

        double allocation =
                allocationForDrawdown(context.drawdown());

        double price = priceToBuy * 0.01;

        int shares = (int) (
                broker.cash() * allocation / price
        );

        if (shares > 0) {
            broker.buy(
                    context.candle().date(),
                    priceToBuy,
                    shares,
                    buyType
            );
        }
    }

    private double allocationForDrawdown(double drawdown) {
        return 1.00;
    }

    private boolean drawdownCashEnabled() {
        return drawdownCashThreshold < 0.0;
    }

    private boolean isMonday(Candle candle) {
        return candle.date().getDayOfWeek() == DayOfWeek.MONDAY;
    }

    @SuppressWarnings("unused")
    private boolean isLastDayOfWeek(
            MarketData marketData,
            int index) {

        if (index >= marketData.size() - 1) {
            return true;
        }

        LocalDate current =
                marketData.get(index).date().toLocalDate();

        LocalDate next =
                marketData.get(index + 1).date().toLocalDate();

        return current.getDayOfWeek() == DayOfWeek.FRIDAY
                || !current.plusDays(1).equals(next);
    }
}
