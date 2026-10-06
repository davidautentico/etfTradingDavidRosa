package com.alphapowertrading.simulator.core.broker;

import com.alphapowertrading.simulator.core.report.BacktestReport;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class Broker {

    private final List<Trade> trades = new ArrayList<>();
    private final List<Double> equityCurve = new ArrayList<>();

    private final double initialCapital;
    private final boolean showTrades;
    private final double commissionRate;
    private final double spread;
    private final double leverage;
    private final FinancingRateProvider financingRateProvider;
    private final double financingSpread;

    private double cash;
    private Position position;

    private double peakEquity;
    private double maxDrawdown;
    private double drawdownSum;
    private long drawdownObservations;

    private LocalDateTime startDate;
    private LocalDate lastFinancingDate;
    private double totalFinancingCost;
    private final Map<Integer, Double> annualFinancingCosts = new HashMap<>();

    public Broker(double initialCapital, boolean showTrades) {
        this(initialCapital, showTrades, 0.0, 0.0, 1.0,
                FinancingRateProvider.zero(), 0.0);
    }

    public Broker(
            double initialCapital,
            boolean showTrades,
            double commissionRate,
            double spread
    ) {
        this(initialCapital, showTrades, commissionRate, spread, 1.0,
                FinancingRateProvider.zero(), 0.0);
    }

    public Broker(
            double initialCapital,
            boolean showTrades,
            double commissionRate,
            double spread,
            double leverage,
            FinancingRateProvider financingRateProvider,
            double financingSpread
    ) {
        if (initialCapital <= 0) {
            throw new IllegalArgumentException(
                    "Initial capital must be greater than zero"
            );
        }

        if (commissionRate < 0) {
            throw new IllegalArgumentException(
                    "Commission rate cannot be negative"
            );
        }

        if (leverage < 1.0) {
            throw new IllegalArgumentException(
                    "Leverage must be greater than or equal to 1.0"
            );
        }

        if (financingSpread < 0) {
            throw new IllegalArgumentException(
                    "Financing spread cannot be negative"
            );
        }

        if (financingRateProvider == null) {
            throw new IllegalArgumentException(
                    "Financing rate provider cannot be null"
            );
        }

        this.initialCapital = initialCapital;
        this.cash = initialCapital;
        this.peakEquity = initialCapital;
        this.showTrades = showTrades;
        this.commissionRate = commissionRate;
        this.spread = spread;
        this.leverage = leverage;
        this.financingRateProvider = financingRateProvider;
        this.financingSpread = financingSpread;
    }

    public void buy(
            LocalDateTime date,
            long price,
            int quantity,
            BuyType buyType
    ) {
        ensureNoOpenPosition();
        validateOrder(price, quantity, buyType);
        registerStartDate(date);

        double adjustedPrice = price * 0.01;
        double costPerShare = adjustedPrice * (1 + commissionRate);

        int leveragedQuantity = (int) Math.floor(quantity * leverage);
        int maxQuantity = (int) Math.floor(
                Math.max(0.0, cash * leverage) / costPerShare
        );
        int actualQuantity = Math.min(leveragedQuantity, maxQuantity);

        if (actualQuantity <= 0) {
            return;
        }

        double cost = adjustedPrice * actualQuantity;
        double commission = cost * commissionRate;

        cash -= cost + commission;

       /* System.out.println("new position (shares,price,cost,commision) "
                +actualQuantity+" , "+price+" , "+cost+ ", "+commission
        );*/

        position = new Position(
                date,
                price,
                actualQuantity,
                0,
                buyType,
                PositionSide.LONG
        );
        lastFinancingDate = date.toLocalDate();
    }

    public void buy(
            LocalDateTime date,
            int index,
            long price,
            int quantity,
            BuyType buyType
    ) {
        ensureNoOpenPosition();
        validateOrder(price, quantity, buyType);
        registerStartDate(date);

        double adjustedPrice = price * 0.01;
        double costPerShare = adjustedPrice * (1 + commissionRate);

        int leveragedQuantity = (int) Math.floor(quantity * leverage);
        int maxQuantity = (int) Math.floor(
                Math.max(0.0, cash * leverage) / costPerShare
        );
        int actualQuantity = Math.min(leveragedQuantity, maxQuantity);

        if (actualQuantity <= 0) {
            return;
        }

        double cost = adjustedPrice * actualQuantity;
        double commission = cost * commissionRate;

        cash -= cost + commission;

        position = new Position(
                date,
                price,
                actualQuantity,
                index,
                buyType,
                PositionSide.LONG
        );
        lastFinancingDate = date.toLocalDate();
    }

    public void buy(LocalDateTime date, long price, int quantity) {
        buy(date, price, quantity, BuyType.NO_LUNES);
    }

    /**
     * Adds shares to an existing LONG position.
     *
     * <p>The additional order uses the configured leverage and commission rate. The position entry
     * price is replaced by the quantity-weighted average price so the existing position model can
     * continue to represent the complete scaled position.
     */
    public void addToLongPosition(
            LocalDateTime date,
            int index,
            long price,
            int quantity,
            BuyType buyType
    ) {
        if (position == null) {
            throw new IllegalStateException(
                    "No LONG position is open"
            );
        }

        if (position.side() != PositionSide.LONG) {
            throw new IllegalStateException(
                    "Current position is SHORT. Cannot add to LONG position."
            );
        }

        validateOrder(price, quantity, buyType);
        registerStartDate(date);

        double adjustedPrice = price * 0.01;
        double costPerShare = adjustedPrice * (1 + commissionRate);

        /*
         * Limit total gross exposure to initial capital multiplied by leverage.
         * This allows staggered entries to use the configured leverage without
         * depending on the current cash balance.
         */
        double currentGrossValue =
                position.quantity() * adjustedPrice;

        double maxGrossValue = initialCapital * leverage;

        double availableGrossValue =
                Math.max(0.0, maxGrossValue - currentGrossValue);

        int leveragedQuantity = (int) Math.floor(quantity * leverage);
        int maxQuantity =
                (int) Math.floor(availableGrossValue / costPerShare);
        int actualQuantity = Math.min(leveragedQuantity, maxQuantity);

        if (actualQuantity <= 0) {
            return;
        }

        double cost = adjustedPrice * actualQuantity;
        double commission = cost * commissionRate;

        cash -= cost + commission;

        int oldQuantity = position.quantity();
        int newQuantity = oldQuantity + actualQuantity;

        long weightedAveragePrice =
                Math.round(
                        ((double) position.entryPrice() * oldQuantity
                                + (double) price * actualQuantity)
                                / newQuantity);

        position = new Position(
                position.entryDate(),
                weightedAveragePrice,
                newQuantity,
                position.index(),
                position.buyType(),
                PositionSide.LONG
        );

        lastFinancingDate = date.toLocalDate();
    }

    public void shortSell(
            LocalDateTime date,
            long price,
            int quantity,
            int index,
            BuyType buyType
    ) {
        ensureNoOpenPosition();
        validateOrder(price, quantity, buyType);
        registerStartDate(date);

        double adjustedPrice = price * 0.01;
        double proceeds = adjustedPrice * quantity;
        double commission = proceeds * commissionRate;

        cash += proceeds - commission;

        position = new Position(
                date,
                price,
                quantity,
                index,
                buyType,
                PositionSide.SHORT
        );
    }

    public void shortSell(LocalDateTime date, long price, int quantity) {
        shortSell(date, price, quantity, 0, BuyType.NO_LUNES);
    }

    public void sell(
            LocalDateTime date,
            long price,
            String closeReason
    ) {
        if (position == null) {
            return;
        }

        if (position.side() != PositionSide.LONG) {
            throw new IllegalStateException(
                    "Current position is SHORT. Use buyToCover() to close it."
            );
        }

        validatePrice(price);

        double adjustedPrice = price * 0.01;
        double entryPrice = position.entryPrice() * 0.01;
        double entryValue = entryPrice * position.quantity();
        double proceeds = adjustedPrice * position.quantity();

        double buyCommission = entryValue * commissionRate;
        double sellCommission = proceeds * commissionRate;
        double spreadTotalCost = entryValue * spread;

        double profit = proceeds
                - entryValue
                - buyCommission
                - sellCommission
                - spreadTotalCost;

        double pnlPercentage =
                ((double) price / position.entryPrice() - 1) * 100;

        cash += proceeds - sellCommission - spreadTotalCost;

        Trade trade = new Trade(
                position.entryDate(),
                date,
                position.entryPrice(),
                price,
                position.quantity(),
                profit,
                closeReason,
                position.buyType(),
                PositionSide.LONG
        );

        trades.add(trade);
        position = null;
        lastFinancingDate = null;

        printClosedTrade(
                trade,
                pnlPercentage,
                buyCommission + sellCommission,
                spreadTotalCost
        );
    }

    public void sell(LocalDateTime date, long price) {
        sell(date, price, "MANUAL");
    }

    public void buyToCover(
            LocalDateTime date,
            long price,
            String closeReason
    ) {
        if (position == null) {
            return;
        }

        if (position.side() != PositionSide.SHORT) {
            throw new IllegalStateException(
                    "Current position is LONG. Use sell() to close it."
            );
        }

        validatePrice(price);

        double adjustedEntryPrice = position.entryPrice() * 0.01;
        double adjustedExitPrice = price * 0.01;

        double entryValue =
                adjustedEntryPrice * position.quantity();
        double exitValue =
                adjustedExitPrice * position.quantity();

        double sellCommission = entryValue * commissionRate;
        double buyCommission = exitValue * commissionRate;
        double spreadCost = exitValue * spread;

        double profit = entryValue
                - exitValue
                - sellCommission
                - buyCommission
                - spreadCost
                ;

        double pnlPercentage =
                ((double) position.entryPrice() / price - 1) * 100;

        cash -= exitValue + buyCommission + spreadCost;

        Trade trade = new Trade(
                position.entryDate(),
                date,
                position.entryPrice(),
                price,
                position.quantity(),
                profit,
                closeReason,
                position.buyType(),
                PositionSide.SHORT
        );

        trades.add(trade);
        position = null;
        lastFinancingDate = null;

        printClosedTrade(
                trade,
                pnlPercentage,
                sellCommission + buyCommission,
                spreadCost
        );
    }

    public void buyToCover(LocalDateTime date, long price) {
        buyToCover(date, price, "MANUAL");
    }

    private void printClosedTrade(
            Trade trade,
            double pnlPercentage,
            double commission,
            double spread
    ) {
        if (!showTrades) {
            return;
        }

        System.out.printf(
                "Closed %s | %s | %s | %d | %d | %d | %s -> %s | "
                        + "PnL: %.2f (%.2f%%) | Comm: %.2f | Spread: %.2f | "
                        + "Cash: %.2f%n",
                trade.side(),
                trade.buyType(),
                trade.closeReason(),
                trade.entryPrice(),
                trade.exitPrice(),
                trade.entryPrice()-trade.exitPrice(),
                trade.entryDate(),
                trade.exitDate(),
                trade.profit(),
                pnlPercentage,
                commission,
                spread,
                cash
        );
    }

    private void ensureNoOpenPosition() {
        if (position != null) {
            throw new IllegalStateException("A position is already open");
        }
    }

    private void validateOrder(
            long price,
            int quantity,
            BuyType buyType
    ) {
        if (price <= 0 || quantity <= 0) {
            throw new IllegalArgumentException(
                    "Price and quantity must be greater than zero"
            );
        }

        if (buyType == null) {
            throw new IllegalArgumentException("Buy type cannot be null");
        }
    }

    private void validatePrice(long price) {
        if (price <= 0) {
            throw new IllegalArgumentException(
                    "Price must be greater than zero"
            );
        }
    }

    /**
     * Accrues financing on the borrowed cash required by leveraged long positions.
     *
     * <p>The Fed funds rate is used as a proxy for the financing base rate.
     * The configured spread represents the broker-specific markup.
     */
    public double accrueFinancing(LocalDate date) {
        if (date == null || position == null || position.side() != PositionSide.LONG) {
            return 0.0;
        }

        LocalDate start = lastFinancingDate;
        if (start == null) {
            start = position.entryDate().toLocalDate();
        }

        LocalDate effectiveStart =
                start.isBefore(position.entryDate().toLocalDate())
                        ? position.entryDate().toLocalDate()
                        : start;

        long days = ChronoUnit.DAYS.between(effectiveStart, date);
        if (days <= 0) {
            lastFinancingDate = date;
            return 0.0;
        }

        double borrowedAmount = Math.max(0.0, -cash);
        if (borrowedAmount <= 0.0) {
            lastFinancingDate = date;
            return 0.0;
        }

        double annualRate =
                financingRateProvider.annualRate(effectiveStart) + financingSpread;
        double cost =
                borrowedAmount * annualRate * days / 365.25;

        if (cost > 0.0) {
            cash -= cost;
            totalFinancingCost += cost;
            annualFinancingCosts.merge(date.getYear(), cost, Double::sum);
        }

        lastFinancingDate = date;
        return cost;
    }

    public double totalFinancingCost() {
        return totalFinancingCost;
    }

    public Map<Integer, Double> annualFinancingCosts() {
        return Map.copyOf(annualFinancingCosts);
    }

    public double leverage() {
        return leverage;
    }

    public double financingSpread() {
        return financingSpread;
    }

    public void recordEquity(long closePrice) {
        equityCurve.add(equity(closePrice));
    }

    public List<Double> equityCurve() {
        return List.copyOf(equityCurve);
    }

    public boolean updateDrawdown(
            LocalDateTime date,
            long lowPrice
    ) {
        registerStartDate(date);

        double currentEquity = equity(lowPrice);

        if (currentEquity > peakEquity) {
            peakEquity = currentEquity;
        }

        double drawdown = (currentEquity - peakEquity) / peakEquity;

        if (drawdown >= 0) {
            return false;
        }

        drawdownSum += drawdown;
        drawdownObservations++;

        if (drawdown < maxDrawdown) {
            maxDrawdown = drawdown;
            return true;
        }

        return false;
    }

    private void registerStartDate(LocalDateTime date) {
        if (startDate == null) {
            startDate = date;
        }
    }

    public boolean hasOpenPosition() {
        return position != null;
    }

    public Position position() {
        return position;
    }

    public double cash() {
        return cash;
    }

    public double initialCapital() {
        return initialCapital;
    }

    public double commissionRate() {
        return commissionRate;
    }

    public double spread() {
        return spread;
    }

    public double peakEquity() {
        return peakEquity;
    }

    public double maxDrawdown() {
        return maxDrawdown;
    }

    public List<Trade> trades() {
        return List.copyOf(trades);
    }

    public double equity(long currentPrice) {
        if (position == null) {
            return cash;
        }

        double currentValue = currentPrice * 0.01;
        double entryValue = position.entryPrice() * 0.01;
        double quantity = position.quantity();

        if (position.side() == PositionSide.LONG) {
            return cash + quantity * currentValue;
        }

        double unrealizedProfit =
                quantity * (entryValue - currentValue);

        return cash + unrealizedProfit;
    }

    public double averageDrawdown() {
        if (drawdownObservations == 0) {
            return 0;
        }

        return drawdownSum / drawdownObservations;
    }

    public double cagr(
            double finalEquity,
            LocalDateTime finalDate
    ) {
        if (startDate == null) {
            return 0;
        }

        long seconds = ChronoUnit.SECONDS.between(
                startDate,
                finalDate
        );

        if (seconds <= 0) {
            return 0;
        }

        double years =
                seconds / (365.25 * 24 * 60 * 60);

        return Math.pow(
                finalEquity / initialCapital,
                1 / years
        ) - 1;
    }

    public BacktestReport buildReport(
            long finalPrice,
            LocalDateTime finalDate
    ) {
        double finalEquity = equity(finalPrice);

        return new BacktestReport(
                cash,
                finalEquity,
                trades,
                equityCurve,
                averageDrawdown(),
                maxDrawdown,
                cagr(finalEquity, finalDate),
                totalFinancingCost,
                annualFinancingCosts
        );
    }
}
