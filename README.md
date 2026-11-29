# Trading Simulator & Quantitative Analysis Suite

Plataforma cuantitativa modular de backtesting, simulación, optimización y gestión de carteras para **ETFs (incluyendo ETFs apalancados como 3QQQ / TQQQ / QQQ3, SXRV, 8PSG, XAAG)** y otros activos financieros.

Construido con **Java 21 + Spring Boot 3.5 + Maven**, inspirado e implementando la metodología y principios cuantitativos de **Alpha Power Trading** (estrategias OPPW - *One Percent Per Week*, Fleury, modelado de apalancamiento, gestión de liquidez y análisis Walk-Forward).

---

## 📑 Tabla de Contenidos

1. [Visión General y Arquitectura](#-visión-general-y-arquitectura)
2. [Módulos del Sistema](#-módulos-del-sistema)
3. [Estrategias Disponibles](#-estrategias-disponibles)
4. [Mecánicas del Simulador](#-mecánicas-del-simulador)
5. [Datos y Formato CSV](#-datos-y-formato-csv)
6. [Configuración](#-configuración)
7. [Cómo Crear una Nueva Estrategia](#-cómo-crear-una-nueva-estrategia)
8. [Compilación y Ejecución](#-compilación-y-ejecución)

---

## 🏛️ Visión General y Arquitectura

El proyecto está diseñado de forma modular bajo el paquete base `com.alphapowertrading`, separando la simulación del broker, los algoritmos de trading, las pruebas de robustez estadística y la gestión de carteras:

```
src/main/java/com/alphapowertrading/
├── simulator/          # Motor de simulación, broker, loader de datos, charting y reportes
│   ├── core/           # Engine, Broker, MarketData, Candles, Posiciones, Financiación
│   ├── strategy/       # Implementaciones de estrategias (Fleury, BYH, SMA, Z-Score)
│   ├── analytics/      # Análisis estacionales (patrones semanales, Tuesday re-entry, etc.)
│   └── analysis/sma/   # Análisis especializado de reversión a la media
├── optimizer/          # Grid search para optimización de parámetros de estrategias
├── walkforward/        # Validación Walk-Forward fuera de muestra (out-of-sample)
├── portfolio/          # Simulación y rebalanceo de carteras multiactivo por ratio de Sharpe
├── correlation/        # Matriz y análisis de correlación entre activos y estrategias
├── statistical/        # Análisis estadístico por horas, velas y medias móviles
├── synthetic/          # Generación y modelado de series temporales sintéticas apalancadas
├── tickconverter/      # Agregación de datos tick-by-tick a velas (1m, 15m) y cálculo de spread
├── tickchecker/        # Validación y comprobación de integridad de datos de ticks vs velas
└── tickdownloader/     # Descarga de datos de mercado por ISIN
```

---

## 🧩 Módulos del Sistema

### 1. `simulator` (Motor de Backtesting)
* **`core/engine`**: Motor determinista barra a barra (velas OHLC). Ejecuta las decisiones de las estrategias sin sesgo de anticipación (*look-ahead bias*).
* **`core/broker`**:
  * Gestión de posiciones (`PositionSide.LONG` / `SHORT`), balance de efectivo y equity total.
  * Modelado de apalancamiento global.
  * Cálculo de comisiones y horquilla (*bid-ask spread* / deslizamiento).
  * Devengo de intereses por financiación en posiciones apalancadas basado en el tipo efectivo de los Fondos Federales de EE.UU. ([`FedFundsRateProvider`](src/main/java/com/alphapowertrading/simulator/core/broker/FedFundsRateProvider.java)).
* **`core/chart` y `core/report`**: Generación de gráficos visuales con **JFreeChart** (velas alcistas/bajistas y evolución de equity) y cálculo de métricas financieras (CAGR, Drawdown máximo, Sharpe Ratio, Profit Factor, tasa de acierto).

### 2. `optimizer` (Optimizador de Parámetros)
* Búsqueda en rejilla (*grid search*) multidimensional sobre parámetros de entrada (Take Profit `tp`, Take Profit High `tph`, Stop Loss `sl`, `open-gap`).
* Ordenación de combinaciones por ratio de Sharpe, factor de beneficio o beneficio neto.
* Exportación de los resultados de optimización en formato CSV.

### 3. `walkforward` (Análisis Walk-Forward)
* Validación cruzada y evaluación fuera de muestra (*out-of-sample*) para mitigar el sobreajuste (*overfitting*).
* Entrena y optimiza parámetros en ventanas rodantes (ej. 12 meses de entrenamiento) y prueba la estrategia en los periodos siguientes.
* Genera curvas de equity combinadas fuera de muestra y reportes mensuales.

### 4. `portfolio` (Gestor de Carteras Multiactivo)
* Simula carteras combinando retornos diarios de múltiples activos y estrategias (ej. SXRV, 8PSG, XAAG, QQQ3).
* Optimiza los pesos de los activos basándose en la maximización del ratio de Sharpe.
* Gestiona umbrales mínimos de peso, rebalanceos periódicos y costes de transacción por rebalanceo.

### 5. `correlation` (Análisis de Correlación)
* Calcula matrices de correlación a nivel de operaciones cerradas y de retornos diarios entre diferentes estrategias y ETFs.
* Permite identificar pares no correlacionados para diversificar el riesgo en la cartera global.

### 6. `statistical` y `analytics/weekly` (Estudios Estadísticos y Estacionales)
* **Patrones semanales**:
  * `MondayNegativeWeek`: Comportamiento de activos cuando la semana arranca con un lunes a la baja.
  * `TuesdayReentry`: Estudio de la pauta de entrada en martes.
  * `MondayWeeklyRolling4`: Rendimiento con ventanas rodantes de 4 semanas.
* **Análisis Estadístico Intradía**: Estudio del sesgo alcista/bajista según horas del día, periodos de media móvil (SMA) y horizonte de velas (ej. en EUR/USD).

### 7. Datos de Ticks y Series Sintéticas
* **`synthetic`**: Genera series sintéticas apalancadas a partir de un subyacente (ej. derivar un ETF apalancado 2x o 3x sobre NASDAQTR modelando el coste de apalancamiento y volatilidad).
* **`tickconverter`**: Convierte ticks brutos en velas de 1m, 15m, calculando la evolución horaria del spread bid-ask.
* **`tickchecker`**: Comprueba la consistencia entre los datos de ticks y las velas generadas.
* **`tickdownloader`**: Descarga de ticks de mercado mediante identificadores ISIN.

---

## 📈 Estrategias Disponibles

Las estrategias implementan la interfaz común `Strategy`:

1. **`OPPWFleuryV4Strategy` (y variantes V1, V2, V3, V4.1, Daily, Gap)**:
   * Basadas en la metodología Fleury / OPPW (*One Percent Per Week*).
   * Operan con objetivos de Take Profit, Stop Loss, filtro de gaps de apertura y filtros opcionales de Sharpe y media móvil simple (SMA).
2. **`OPPWBYHStrategy` (Buy & Hold con Drawdown-to-Cash)**:
   * Compra y mantenimiento pasivo con un interruptor de seguridad: si el drawdown del activo alcanza un umbral crítico (ej. -40%), liquida la posición y permanece en efectivo (*cash*) hasta que el activo recupera dicho nivel.
3. **`SMAMeanReverting` y `OPPWSmaStrategy`**:
   * Estrategias de reversión a la media respecto a desviaciones de medias móviles simples.
4. **`ZScoreMRStrategy`**:
   * Estrategia estadística basada en la desviación estándar normalizada (*Z-Score*) del precio frente a su media.

---

## ⚙️ Mecánicas del Simulador

### 1. Apalancamiento Global (`leverage`)
```yaml
simulator:
  leverage: 2.0
```
* `1.0` representa sin apalancamiento.
* `2.0` permite a una estrategia que solicite el 100% de la liquidez disponible mantener aproximadamente 2x de exposición nocional. El apalancamiento se gestiona directamente en el `Broker`.

### 2. Coste de Financiación (*Financing*)
```yaml
simulator:
  financing-enabled: true
  financing-spread: 0.01  # 1% adicional sobre la tasa base
```
* Utiliza una aproximación histórica anual de la **tasa efectiva de los Fondos Federales (Fed Funds)** desde 1985.
* La financiación se acumula diariamente sobre el capital prestado (exposición apalancada) utilizando los días naturales transcurridos entre observaciones.
* Los costes de financiación se integran como gastos deducibles en el cálculo del beneficio anual imponible.

### 3. Protección Drawdown a Liquidez (*BYH Drawdown -> Cash*)
```yaml
simulator:
  byh-drawdown-cash-threshold: -0.40
  byh-reenter-on-recovery: true
```
* Si el cierre del activo cae un 40% o más desde máximos: la posición se cierra en ese precio y se mantiene en liquidez.
* Cuando un cierre posterior recupera un drawdown superior a -40%, se vuelve a comprar en ese cierre (la exposición se reanuda a partir de la siguiente vela).
* Establecer el umbral en `0.0` desactiva este mecanismo.

---

## 📂 Datos y Formato CSV

El cargador de datos soporta:
* Fechas en formato `dd.MM.yyyy` y formato ISO.
* Números con formato europeo (`381,70`) y miles con punto.
* Unidades de volumen con sufijos `K`, `M` y `B`.
* Campos delimitados por comillas.
* Orden cronológico automático (reordena ficheros que vengan en orden descendente).
* Los precios se procesan internamente como `long` escalados sin coma flotante para máxima precisión y velocidad:
  * `381,70` $\rightarrow$ `38170`
  * `379,34` $\rightarrow$ `37934`

---

## 🔧 Configuración

La configuración se centraliza en [`src/main/resources/application.yml`](src/main/resources/application.yml) y perfiles auxiliares:

```yaml
simulator:
  symbols: QQQ3,8PSG,XAAG,SXRV
  strategies: fleuryv4,byh
  start-date: 2016-01-01
  end-date: 2026-12-31
  decimals: 4
  data-directory: data/local
  initial-capital: 50000
  leverage: 1.0
  financing-enabled: false
  financing-spread: 0.1
  commission-rate: 0.0005 # ej. 0.05% Interactive Brokers
  spread: 0.001          # bid-ask spread
  byh-drawdown-cash-threshold: -0.40
  byh-reenter-on-recovery: true

optimizer:
  symbol: QQQ3
  data-directory: data/local
  initial-capital: 10000
  tp:
    min: 0.00
    max: 0.06
    step: 0.001
  sl:
    min: 0.02
    max: 0.02
    step: 0.001
  output-file: data/optimization/fleury_optimization.csv
  sort-by: sharpe
```

---

## 💻 Cómo Crear una Nueva Estrategia

Para implementar una nueva estrategia basta con crear una clase que implemente [`Strategy`](src/main/java/com/alphapowertrading/simulator/core/strategy/Strategy.java):

```java
package com.alphapowertrading.simulator.strategy;

import com.alphapowertrading.simulator.core.broker.Broker;
import com.alphapowertrading.simulator.core.market.Candle;
import com.alphapowertrading.simulator.core.market.MarketData;
import com.alphapowertrading.simulator.core.strategy.Strategy;
import org.springframework.stereotype.Component;

@Component("miEstrategia")
public class MiEstrategia implements Strategy {

    @Override
    public void onCandle(Candle candle, MarketData marketData, int index, Broker broker) {
        // 1. Acceso a la vela actual: candle.getClose(), candle.getHigh(), candle.getDate()
        // 2. Acceso al histórico: marketData.getCandle(index - 1)
        // 3. Estado de la cuenta: broker.getCash(), broker.hasOpenPosition()

        // Reglas de trading
        if (!broker.hasOpenPosition()) {
            broker.buy(candle.getClose());
        }
    }
}
```

La estrategia no requiere acoplarse con Spring ni con los parsers de ficheros; el motor se encarga de inyectar los datos barra a barra.

---

## 🚀 Compilación y Ejecución

### Requisitos
* **Java 21**
* **Maven 3.8+**

### 1. Compilar el proyecto
```bash
mvn clean package
```

### 2. Ejecutar el Simulador Principal
```bash
mvn spring-boot:run
```
O directamente con el JAR compilado:
```bash
java -jar target/trading-simulator-0.0.1-SNAPSHOT.jar
```

### 3. Ejecutar Otros Módulos
Cada módulo cuenta con su aplicación o runner Spring Boot ejecutable:
* **Optimizador**: `com.alphapowertrading.optimizer.OptimizationApplication`
* **Walk-Forward**: `com.alphapowertrading.walkforward.WalkForwardApplication`
* **Simulador de Cartera**: `com.alphapowertrading.portfolio.PortfolioApplication`
* **Análisis de Correlación**: `com.alphapowertrading.correlation.CorrelationApplication`
* **Análisis Estadístico**: `com.alphapowertrading.statistical.StatisticalAnalysisApplication`
* **Conversor de Ticks**: `com.alphapowertrading.tickconverter.TickConverterApplication`
