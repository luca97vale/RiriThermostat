# ADR-0002: GraphQL API (Strawberry + FastAPI)
Status: accepted (2026-12-11)

## Decision
Expose a single GraphQL endpoint; the contract lives in `docs/specs/api.graphql` and is shared by server and Android (Apollo Kotlin codegen).

## Consequences
- One contract file drives both sides; the server exports its SDL to `server/schema.graphql` and a test asserts it matches the contract.
- Slightly heavier than REST on a Pi Zero, acceptable for one client.
