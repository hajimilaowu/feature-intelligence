# ADR-0001: Modular monolith on Spring Boot + Spring Modulith

- Status: Accepted
- Date: 2026-12-14

## Context
The product must be easy to deploy privately (finance teams), cheap to maintain, and fast to iterate.
The domain has ~10 logical capabilities (git, feature, ownership, harness, impact, notification ...),
but a single team builds it and load is modest (one company, ~100 developers).

## Decision
Build one Spring Boot application with one PostgreSQL database. Each capability is a top-level
Java package treated as a Spring Modulith application module. Modules talk through public services
and application events; `ApplicationModules.verify()` runs in CI to enforce boundaries.

## Consequences
- One artifact to deploy and operate; transactions are simple.
- Boundaries are explicit, so a module (e.g. impact analysis) can be extracted later, and its
  event outbox can be swapped for a message broker.
- We must keep discipline: no cross-module access to internal packages or repositories.
