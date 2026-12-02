# Architecture Decision Records

Architecture Decision Records (ADRs) preserve meaningful design choices, their reasoning, and tradeoffs
alongside the code. Use them for consequential decisions, not every code change.

## Index

- [ADR 0001: Record architecture decisions in Markdown](0001-record-architecture-decisions.md) — Accepted
- [ADR 0002: Organize IntelliJ runtimes by build, checkout, and purpose](0002-organize-intellij-runtime-directories.md) — Accepted; implemented
- [ADR 0003: Automatically expire unused managed runtimes](0003-expire-unused-managed-runtimes.md) — Accepted; implemented
- [ADR 0004: Derive custom properties defaults from the selected runtime config](0004-isolate-runtime-custom-properties.md) — Accepted; implemented
- [ADR 0005: Scope IDEA welcome projects to the selected runtime config](0005-scope-idea-welcome-projects-to-runtime-config.md) — Accepted; implemented
- [ADR 0006: Serialize literal JVM arguments at launch boundaries](0006-serialize-literal-jvm-arguments-at-launch-boundaries.md) — Accepted; implemented
- [ADR 0007: Generate compound split-mode launches](0007-generate-compound-split-mode-launches.md) — Accepted; implemented

## Conventions

- Number records sequentially using `NNNN-short-title.md`.
- Keep records concise: include status, context, decision, alternatives, and consequences.
- Use **Proposed** while a decision is under discussion and **Accepted** once adopted.
- Record substantive additions in new ADRs. Related records may cross-link in both directions
  without changing the earlier record's status or original reasoning.
- When a decision is replaced, add a new record, mark the original **Superseded**, and link the two
  records in both directions. Preserve the original reasoning; clarifications and corrections can be
  edited in place.
