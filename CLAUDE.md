# CLAUDE.md

@AGENTS.md

## Notes for Claude Code

- AGENTS.md is the source of truth (shared with Codex). Update it when architecture, commands or layout change.
- Codex (`codex exec -s workspace-write`) is available; give it self-contained tasks that own specific files.
- Test on the headless emulator only (`-no-window`). Never type into the user's own windows or phone.
- Commit after every change. Publish a release (scripts/release.sh) only when the user asks for the phone to get it,
  or when a fix needs to reach the phone.
