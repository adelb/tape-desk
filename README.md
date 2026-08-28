# Tape — intraday desk

A standalone Android terminal for day trading US equities: it reads the tape
live, arms the classic intraday setups with a stop and a target computed
before entry, sizes every trade from a risk budget, trails the exit, and
replays the same rules over the last sixty sessions so every hit rate shown
is the hit rate of *these* rules on *this* name.

Long only. Research and decision support — the app signals, you execute at
your broker and log the fill.

## What it measures

**Per name, every poll (default 30 s):**

| Level | Source |
|---|---|
| Yesterday's close / high / low | daily bars (official close) |
| Pre-market high / low / volume | today's 1-minute prints before 9:30 |
| Open, gap % | first regular 1-minute bar vs yesterday's close |
| Opening range (5 / 15 / 30 min) | first regular bars |
| Session high / low | running |
| VWAP ±1σ, ±2σ | cumulative from 9:30, volume-weighted |
| 9 / 20 EMA, ATR(14), RSI(14) | 5-minute bars, warmed up on the prior three sessions |
| Relative volume | cumulative volume vs the same minute of the last 20 sessions |
| Daily ATR(14), 20-day average volume | daily bars |

**Setups (all long):** opening-range breakout, gap and go, VWAP reclaim,
VWAP pullback, high-of-day break, red to green, 9 EMA pullback. Each has an
arming condition, a trigger, a natural stop, a stop-width limit, a volume
gate and a window; `engine/Setups.kt` is the whole playbook.

**Management:** stop set before entry · size = risk budget ÷ stop distance ·
breakeven at +1R · ATR or 9 EMA trail · optional half off at +1R · exit on a
5-minute close under VWAP · no entries after 15:30 · flat by 15:55 ·
N trades a day · done at −2R.

**Market context:** SPY and QQQ vs their VWAP, VIX vs yesterday — a
three-vote regime read shown on the desk.

## Live analysis

Every poll, after the market context is known, `engine/Analysis.kt` reads each
name the way a desk analyst would say it out loud — from the same frame the
setups read, so the analysis and the signals can never disagree:

| Lens | What is measured | Votes |
|---|---|---|
| Day | print vs yesterday's close; how the gap is holding | green / red |
| Trend | 9 EMA vs 20 EMA (5-minute), print vs the 9 | 9 over / under 20 |
| Location | print vs VWAP, in % and σ | above / under |
| Range | position in the day's range, forming bar included | ≥ 70% / ≤ 30% |
| Volume | RVOL vs the same minute of prior sessions; share of a normal day | ≥ / < the RVOL gate |
| Momentum | RSI(14); minutes since the last new high | fresh high / RSI > 75 or < 45 |
| Room | range used vs daily ATR; distance from VWAP in ATRs | > 1× or > 3 ATR against |
| Market | the SPY / QQQ / VIX regime | risk on / off |
| Clock | entry window, lunch pause, session closed | after cut-off against |
| Desk | open trade, stand-aside rails, entries used | rails against |

Facts vote for or against a long; a missing series is a note, never a vote.
The tally is shown next to the bias (**constructive** at +3, **defensive** at
−3, neutral between) so the arithmetic is never hidden. The read also lists
the three measured levels overhead and underfoot (yesterday's, pre-market,
opening range, session, VWAP bands, EMAs, plan and trade levels), the setup
whose level sits nearest the print with the engine's own status text — and
the replay's hit rate for it when a replay has run — what would flip the
read (the stop, the plan's stop, or a 5-minute close across VWAP), and the
headline picture for the last 24 hours.

Before the open the read is built from pre-market prints alone: the
indicated gap, position in the pre-market range, yesterday's levels, and
pre-market volume as a share of a normal day. After the close the finished
session is read as such. Every read is stamped with the print and the bar it
came from; the Desk groups every name by bias, strongest tally first.

## How decisions are made (integrity)

- Plans arm on **completed 5-minute bars**; fills are evaluated **inside
  every bar** against its high and low, the way resting buy-stop and
  stop-loss orders fill. A bar that touches both the stop and the target is
  taken as stopped.
- `TradeMachine.run()` is the only decision path. The live desk and the
  replay (`Backtester`) call the same function with the same `DeskConfig`.
- Every series is causal: value at bar *i* uses bars ≤ *i*. Undefined values
  are NaN, never zero.
- Every figure is stamped with the time of the print it came from. Missing
  data reads as "—", "no read" or an explicit notice — never a default.
- Signals are keyed by type, setup, bar time and price, so a re-run never
  posts a duplicate notification.

## Data

Yahoo Finance public endpoints, no key: v8 chart (1-minute today with
pre/post, 5-minute × 60 days, daily × 3 months), predefined screeners for
the gapper scan, the search endpoint for headlines and symbol lookup. US
listings are real-time on Yahoo; the poll interval is the only lag. Yahoo
throttles bursts (HTTP 429): the client backs off twice, the desk is capped
at 15 names, and the service doubles its interval while throttled.

Not modeled: holidays, early closes, halts, slippage, commissions, borrow.

## Design

IBM Carbon, Gray 100 theme, committed dark. IBM Plex Sans for text, IBM Plex
Mono for every number. Square corners everywhere except tags; flat layers,
1 px rules, no shadows, no gradients. Tokens in `ui/theme/Color.kt` carry
Carbon's names so they can be checked against the spec.

## Build

```
./gradlew :app:assembleDebug        # APK at app/build/outputs/apk/debug/
./gradlew :app:testDebugUnitTest    # engine + parser tests
```

AGP 8.5, Kotlin 2.0, Compose BOM 2024.06, Room 2.6, OkHttp 4.12, minSdk 26,
targetSdk 34 (35 caps dataSync foreground services at six hours a day).

## Layout

```
engine/    pure Kotlin: Bar, Sessions, Indicators, Frame, Setups, TradeMachine, Risk, Backtester, Context, Analysis
data/      YahooClient, Room (watch, cache, signals, journal), repositories, DeskRepository (the live runner)
service/   DeskService (foreground poller), Notifier
ui/        Carbon theme, components (SessionChart), Desk / Symbol / Scan / Journal / Setup screens
```
