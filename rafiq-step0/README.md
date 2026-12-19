# rafiq-step0 — ACP spike (S1) and Telegram bridge (S2)

Throwaway code. Installed ACP Python SDK: `agent-client-protocol` **1.1.0** (import `acp`).
Claude adapter: `@agentclientprotocol/claude-agent-acp` **0.118.1** (local `node_modules`).

```powershell
uv run python acp_spike.py --agent dsh --cwd "E:\path with spaces\repo" "list the files and create hello.txt"
uv run python acp_spike.py --agent claude --cwd "E:\path with spaces\repo" "list the files and create hello.txt"
```

At a permission request: `a` = approve once (allow_once), `d` = deny (reject_once). No answer in 120 s denies.
`--auto approve|deny` answers automatically for scripted checks. Never chooses allow_always/reject_always.
Secrets: optional `.env` here (gitignored) with `DEEPSEEK_API_KEY` / `ANTHROPIC_API_KEY`; fill it in yourself.
See NOTES.md for what was observed.
