# ADR-0002: PostgreSQL (not a graph database) for the dependency graph

- Status: Accepted
- Date: 2026-12-14

## Context
Feature/module/rule dependencies form a graph. Graph databases (Neo4j) fit the shape, but add a
second stateful component to every private deployment.

## Decision
Store graph edges as adjacency tables in PostgreSQL and traverse with recursive CTEs. Add pgvector
for semantic retrieval in phase 3.

## Consequences
- Single database to back up and secure.
- Graph sizes in scope (tens of thousands of edges) are well within recursive CTE performance.
- Revisit if traversal latency or query complexity becomes a problem; the `impact` module owns
  graph access so a swap stays local.
