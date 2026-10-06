# Trading Simulator

Java 21 + Spring Boot 3.5 + Maven.

## Estructura

- `core/market`: OHLC y datos históricos
- `core/loader`: carga y parsing de CSV
- `core/engine`: motor de backtesting
- `core/broker`: ejecución simulada y operaciones
- `core/strategy`: contrato que debe implementar cada estrategia
- `strategy/ExampleStrategy.java`: único fichero que necesitas modificar para empezar a programar la estrategia

## CSV

El proyecto ya incluye `data/3QQQ.csv`, con el fichero histórico proporcionado.

El parser soporta:

- fechas `dd.MM.yyyy`
- números con formato europeo (`381,70`)
- miles con punto
- volumen con `K`, `M` y `B`
- CSV con campos entre comillas
- datos descargados en orden descendente: el parser los ordena cronológicamente

## Configuración

En `src/main/resources/application.yml`:

```yaml
simulator:
  symbol: 3QQQ
  data-directory: data
  initial-capital: 100000
```

## Build

```bash
mvn clean package
```

## Ejecución

```bash
mvn spring-boot:run
```

o:

```bash
java -jar target/trading-simulator-0.0.1-SNAPSHOT.jar
```

## Crear una estrategia

Modifica `ExampleStrategy.java`:

```java
@Override
public void onCandle(
        Candle candle,
        MarketData marketData,
        int index,
        Broker broker) {

    // reglas de la estrategia
}
```

En cada llamada:

- `candle` = vela actual
- `marketData` = histórico completo
- `index` = posición de la vela actual
- `broker` = cuenta simulada

La estrategia no necesita conocer nada de Spring ni del parser.


## Formato interno de precios

Los precios se almacenan como `long`, eliminando la coma decimal:

- `381,70` -> `38170`
- `379,34` -> `37934`
- `366,60` -> `36660`

La columna `Vol.` del CSV se ignora completamente.

# Simulator: leverage, Fed financing and BYH drawdown cash

## Global leverage

```yaml
simulator:
  leverage: 2.0
```

`1.0` means no leverage. `2.0` means that a strategy requesting 100% of
available cash can hold approximately 2x notional exposure.

The leverage is implemented in `Broker`, so existing strategies do not need
to be rewritten.

## Financing

```yaml
simulator:
  financing-enabled: true
  financing-spread: 0.0
```

The simulator uses the Federal Funds Effective Rate as a financing proxy.
The embedded historical schedule is an annual-average approximation from
1985 onward. A broker-specific spread can be added with `financing-spread`.

Financing accrues on the borrowed cash of leveraged long positions using
actual calendar days between market observations. A newly opened position
does not pay financing before its entry date.

This is a modelling proxy, not an exact broker margin schedule.

## Buy & Hold drawdown -> cash

```yaml
simulator:
  byh-drawdown-cash-threshold: -0.40
  byh-reenter-on-recovery: true
```

With `-0.40`:

1. If the symbol close has a drawdown <= -40%, BYH closes at that close.
2. It remains in cash while drawdown <= -40%.
3. When a later close has drawdown > -40%, BYH re-enters at that close.
4. The re-entry therefore affects exposure from the following candle onward.
5. No future candle is used to make the decision.

Set the threshold to `0.0` to disable the drawdown cash mechanism.

## Tax treatment

Financing costs are included as annual expenses in the existing annual tax
calculation, reducing taxable trading profit for the corresponding year.
