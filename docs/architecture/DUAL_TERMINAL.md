# IQ Trading AI — Dual Terminal

## Interfaces

1. **Android Integrated Terminal** — Compose command console inside the existing Terminal screen.
2. **External ADB Terminal** — the `tools/iqta` client sends one command to the installed app through Android Debug Bridge. Enable USB debugging or pair Wireless debugging first.

Both interfaces use the same allow-listed `TerminalCommandDispatcher`. The app does not expose a TCP listener, remote shell, arbitrary Kotlin execution, or arbitrary OS command execution.

## Command examples

```text
help
system status
market list
market select EUR/USD
timeframe M1
trade buy EUR/USD
trade sell EUR/USD
auto on
auto off
risk status
risk stop
orders list
orders reconcile
```

## External terminal

On a computer with Android Platform Tools installed:

```bash
chmod +x tools/iqta
./tools/iqta "system status"
./tools/iqta "market list"
```

The connected Android device must be authorized for ADB. The app must be installed. The package name is read from the current Android application configuration.

## Execution boundaries

- Only commands explicitly implemented in `TerminalCommandDispatcher` are accepted.
- No `exec`, `eval`, shell expansion, file-system access, or arbitrary scripts.
- Trade requests are routed through the existing ViewModel / Order Coordinator path and Risk Engine.
- REAL account execution remains locked.
- The current native IQ Option PRACTICE connector is READ ONLY: it can verify the account profile and balance, but it does not submit or track orders. PRACTICE order and auto-trading requests are therefore blocked; they are not simulated or silently redirected.
- SIMULATION remains local-only. REAL execution remains locked.
- External ADB command injection is accepted only by debug builds; release builds ignore the command extra.
- Broker acceptance/settlement must be confirmed from Order Lifecycle once a future execution-capable connector is validated.
- ADB access is a developer/operator interface. Keep USB/Wireless debugging disabled when not in use.
