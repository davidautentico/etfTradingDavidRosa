SMA Mean Reverting - In-Sample Discovery

The In-Sample runner treats the complete available dataset as training data.

Discovery filters:
- Profit Factor >= 1.20
- Operations/year >= 20
- Daily Sharpe >= 0.30
- Individual MaxDD <= 25%

Redundancy control:
- Only one stop-loss variant is kept for each signal family:
  hour + SMA length + distance + exit candles.
- The SL variant is selected by Daily Sharpe, then CAGR, then PF.

Portfolio discovery:
- Up to 24 non-redundant candidates are considered for portfolio enumeration.
- Portfolio sizes: 1 to 5 strategies.
- Equal capital weights.
- Maximum pairwise correlation: 0.80.
- Risk per trade is applied to the capital allocated to each strategy.
  Therefore, for equal-weight portfolios, aggregate portfolio risk remains
  the configured RISK_PER_TRADE_PERCENT rather than multiplying by the number
  of strategies.
- MAX_PORTFOLIO_RISK_PERCENT remains a hard cap.

Outputs:
- insample_candidates.csv: all strategies passing the discovery filters.
- nonredundant_candidates.csv: one SL per signal family.
- candidate_daily_returns.csv: synchronized daily returns for non-redundant candidates.
- correlation_matrix.csv: correlation matrix for non-redundant candidates.
- portfolio_combinations.csv: all valid portfolio combinations.
- top20_portfolios_by_cagr.csv: top 20 portfolios by CAGR.
- top20_portfolios_by_sharpe.csv: top 20 portfolios by Daily Sharpe.

The console output is limited to the top 100 portfolios by CAGR, while CSV files
contain the complete portfolio enumeration.

These are In-Sample discovery results and must be frozen before Walk-Forward OOS
validation.
