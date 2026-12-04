from __future__ import annotations

import shlex
from dataclasses import dataclass, field
from typing import Dict, List, Optional, Tuple


@dataclass(frozen=True)
class TerminalCommandSpec:
    command: str
    aliases: List[str]
    syntax: str
    description: str
    category: str


@dataclass(frozen=True)
class ParsedCommand:
    name: str
    args: List[str] = field(default_factory=list)
    valid: bool = True
    error: Optional[str] = None


SUPPORTED_ASSETS: Tuple[str, ...] = (
    "EUR/USD",
    "EUR/USD-OTC",
    "GBP/USD",
    "GBP/USD-OTC",
    "USD/JPY",
    "USD/JPY-OTC",
    "BTC/USD",
    "XAU/USD",
    "XAU/USD-OTC",
)

COMMAND_CATALOG: List[TerminalCommandSpec] = [
    TerminalCommandSpec("help", ["?", "cmds", "commands"], "help [cmd]", "List all supported terminal commands or inspect command syntax.", "System"),
    TerminalCommandSpec("status", ["sys", "info"], "status", "Show backend connector, execution mode, balance, and risk status.", "System"),
    TerminalCommandSpec("diag", ["diagnostics"], "diag", "Run full system diagnostics.", "System"),
    TerminalCommandSpec("dryrun", ["probe"], "dryrun", "Run non-executing broker dry-run probe.", "System"),
    TerminalCommandSpec("asset", ["pair", "symbol", "use"], "asset <symbol>", "Select target instrument (e.g., EUR/USD, EUR/USD-OTC, BTC/USD).", "Market & AI"),
    TerminalCommandSpec("assets", ["pairs", "markets"], "assets", "List all supported instruments and payout specs.", "Market & AI"),
    TerminalCommandSpec("tf", ["timeframe"], "tf <1m|5m|15m>", "Set analysis timeframe.", "Market & AI"),
    TerminalCommandSpec("mode", ["invest", "type"], "mode <blitz|binary|digital|future>", "Set investment mode.", "Market & AI"),
    TerminalCommandSpec("analyze", ["ta", "scan", "indicators"], "analyze", "Run technical analysis and market regime detection.", "Market & AI"),
    TerminalCommandSpec("signal", ["ai", "predict"], "signal", "Evaluate AI signal with calibrated probability and evidence.", "Market & AI"),
    TerminalCommandSpec("call", ["buy", "up", "long"], "call [amount]", "Submit a CALL order through the Risk Gate.", "Trading"),
    TerminalCommandSpec("put", ["sell", "down", "short"], "put [amount]", "Submit a PUT order through the Risk Gate.", "Trading"),
    TerminalCommandSpec("trade", ["ai-trade", "exec"], "trade [amount]", "Run AI signal and submit order if not NO_TRADE.", "Trading"),
    TerminalCommandSpec("stake", ["amount", "size"], "stake <amount>", "Set default stake amount.", "Trading"),
    TerminalCommandSpec("auto", ["autotrade"], "auto <on|off|status>", "Toggle or inspect auto-trading state.", "Trading"),
    TerminalCommandSpec("reconcile", ["sync-orders"], "reconcile [orderId]", "Reconcile pending/unknown orders.", "Trading"),
    TerminalCommandSpec("strategy", ["strat"], "strategy [list|auto|<id>]", "Inspect or select 8-module strategies.", "Strategy & ML"),
    TerminalCommandSpec("ml", ["model"], "ml [list|use <id>|train <algo>|drift <id>]", "Manage ML models and drift monitoring.", "Strategy & ML"),
    TerminalCommandSpec("backtest", ["bt"], "backtest [strategyId] [tf] [stake]", "Run zero-look-ahead walk-forward backtest.", "Strategy & ML"),
    TerminalCommandSpec("risk", [], "risk [status|set <key> <val>]", "Inspect or configure independent Risk Guardrails.", "Risk Guard"),
    TerminalCommandSpec("stop", ["kill", "halt", "panic", "emergency-stop"], "stop", "Activate emergency stop immediately.", "Risk Guard"),
    TerminalCommandSpec("resume", ["unlock", "reset-stop"], "resume", "Clear emergency stop flag safely.", "Risk Guard"),
    TerminalCommandSpec("balance", ["bal", "wallet"], "balance", "Check Practice/Simulation account balance.", "Account & Journal"),
    TerminalCommandSpec("sync", ["ping", "reconnect"], "sync", "Sync broker balance and backend health.", "Account & Journal"),
    TerminalCommandSpec("journal", ["trades", "pnl"], "journal [limit]", "Inspect recent settled/open trade records.", "Account & Journal"),
    TerminalCommandSpec("replay", [], "replay <start|step [n]|reset|exit>", "Control zero-look-ahead simulator replay.", "Account & Journal"),
    TerminalCommandSpec("execmode", [], "execmode <status|simulation|demo|live>", "Inspect or switch execution mode (LIVE remains gated).", "Account & Journal"),
]

_ALIAS_MAP: Dict[str, str] = {}
for _spec in COMMAND_CATALOG:
    _ALIAS_MAP[_spec.command] = _spec.command
    for _alias in _spec.aliases:
        _ALIAS_MAP[_alias] = _spec.command


def resolve_asset_symbol(raw: Optional[str]) -> Optional[str]:
    if not raw:
        return None
    cleaned = raw.strip().upper().replace("_", "/").replace(" ", "")
    for sym in SUPPORTED_ASSETS:
        if sym.upper() == cleaned:
            return sym
    compact = cleaned.replace("/", "")
    for sym in SUPPORTED_ASSETS:
        if sym.replace("/", "").upper() == compact:
            return sym
    return None


def parse_terminal_command(raw_input: str) -> ParsedCommand:
    clean = (raw_input or "").strip().lstrip("/>").strip()
    if not clean:
        return ParsedCommand(name="", args=[], valid=False, error="Empty command. Type 'help' to list all commands.")
    try:
        tokens = shlex.split(clean)
    except ValueError:
        tokens = clean.split()
    if not tokens:
        return ParsedCommand(name="", args=[], valid=False, error="Empty command. Type 'help' to list all commands.")

    raw_cmd = tokens[0].lower()
    canonical = _ALIAS_MAP.get(raw_cmd)
    if canonical is None:
        return ParsedCommand(
            name=raw_cmd,
            args=tokens[1:],
            valid=False,
            error=f"Unknown command '{raw_cmd}'. Type 'help' to view all {len(COMMAND_CATALOG)} commands.",
        )
    return ParsedCommand(name=canonical, args=tokens[1:], valid=True)
