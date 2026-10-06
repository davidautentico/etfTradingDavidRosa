# any configured symbol Mean Reversion Strategy

Component name: `zscoremr`

Default parameters:

- `lookback = 5`
- `entryZScore = -1.0`
- `maxEntries = 4`

Rules:

1. Calculate SMA(5) and sample standard deviation over the same 5 closes.
2. Open 1/4 of the target position when `zScore < -1.0`.
3. Add another 1/4 when the close is below the previous tranche entry price.
4. Repeat until four tranches have been opened.
5. Close the complete position when `close > SMA(5)`.

The strategy is long-only.

The broker now supports adding to an existing long position through
`Broker.addToLongPosition(...)`. The method keeps a quantity-weighted average
entry price and respects the configured leverage ceiling.
