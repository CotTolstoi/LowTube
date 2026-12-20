# Contributing to LowTube

Thank you for contributing to LowTube (`v1.0.0+`).

- **Build, test, localization, and release packaging:** [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md)
- **Rules, invariants, and Git workflow:** [AGENTS.md](AGENTS.md) and [docs/GIT_WORKFLOW_UK.md](docs/GIT_WORKFLOW_UK.md)
- **Architecture & decisions:** [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) and [docs/DECISIONS.md](docs/DECISIONS.md)
- **Troubleshooting:** [docs/TROUBLESHOOTING.md](docs/TROUBLESHOOTING.md)

## Quick Ground Rules

- Open focused pull requests targeting `lowtube-main` (Windows) — keep Android work on `android-main`.
- Discuss substantial functional or architectural changes in an issue before implementing.
- Keep `src/` C# 5 / .NET Framework 4.8 compatible, preserve EN/UK/RU localization parity, and never weaken `Run-Checks.ps1` or `ThemeTests`.
- Never attach or commit cookies, saved browser sessions, OAuth tokens, or unredacted logs. See [SECURITY.md](SECURITY.md).
