# ADR-0005: Independent owners and account isolation

- **Status:** Accepted by the project owner on 2026-12-04
- **Decision owner:** Project owner
- **Scope:** GLAFIRA AI HUB Open Source
- **Related decisions:** [ADR-0004](ADR-0004-glafira-product-and-runtime-boundaries.md), [Account Auth and Identity](../ACCOUNT_AUTH_AND_IDENTITY.md), [Product Architecture](../PRODUCT_ARCHITECTURE.md).

## Context

The account specification describes GLAFIRA as a multi-user product with isolated accounts, while the product vision describes a personal AI office for one owner/operator. The owner was asked to choose whether accounts may collaborate through shared organizations/teams or remain independent.

## Decision

GLAFIRA is a multi-user product composed of **independent owner accounts**. Each account is one personal AI office with exactly one owner authority and its own isolated:
- identity and account profile;
- Android Core and Windows Desktop Core installations and their local data;
- memory, projects, task ownership and execution policies;
- provider credentials, vault and scoped external integrations;
- backup destinations, encryption/recovery material and recovery procedures;
- roles, agents, permissions, approvals, audit and trace records.

The product may serve many independent owners, but each owner's GLAFIRA environment is private and independent. There are no shared organizations, team workspaces, shared projects, cross-owner task delegation or cross-owner data access in the base architecture. A user's role or agent permission inside their own account does not confer authority over another owner's account.

The account identity is distinct from a device installation: one owner account may have paired local Core installations on that owner's devices, under the dual-Core rules in ADR-0004 and ADR-0001. Pairing devices does not merge separate owner accounts.

Any future cross-owner collaboration feature requires a new owner-approved ADR and explicit design of consent, membership, least-privilege authorization, data isolation, revocation, audit, backup and recovery boundaries. It must not be introduced implicitly through a shared Bridge, Community Exchange, provider integration or GitHub project.

## Consequences

- The multi-user account model and personal-office product definition are consistent: many independent owners, one owner per personal office.
- Account onboarding and authorization must establish an immutable account/owner identifier and enforce tenant isolation at every storage and service boundary.
- No organization/team entities or shared-project permission model are required for the base product.
- Existing per-user isolation, RLS and account-specific credential/backup requirements remain mandatory.
- This is an architecture decision, not evidence that authentication, account isolation or cloud services are already implemented.
