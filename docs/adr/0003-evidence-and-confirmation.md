# ADR-0003: Every inference carries evidence and a confirmation status

- Status: Accepted
- Date: 2026-12-14

## Context
Users stop trusting tools that state guesses as facts. Owner inference, dependency detection and
impact analysis are all guesses with varying confidence.

## Decision
Inferred records store `source`, `confirmation_status` (INFERRED / CONFIRMED / REJECTED), timestamps,
an optimistic-lock `version`, and a structured `evidence` JSON document. Re-running inference never
overwrites CONFIRMED or REJECTED records. Notifications (phase 3) may only be sent when structured
evidence exists; LLM output alone is never sufficient.

## Consequences
- Slightly more storage and code per relation.
- UI can always answer "why do you think so?".
