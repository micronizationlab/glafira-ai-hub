# ADR-0004: GLAFIRA product and runtime architecture boundaries

- **Status:** Accepted by the project owner on 2026-12-04
- **Decision owner:** Project owner
- **Scope:** GLAFIRA AI HUB Open Source
- **Related specifications:** [GLAFIRA Desktop](../GLAFIRA_DESKTOP.md), [GLAFIRA Bridge](../GLAFIRA_BRIDGE.md), [Core Foundation](../GLAFIRA_CORE_FOUNDATION_SPEC.md), [Backup & Recovery](../GLAFIRA_BACKUP_AND_RECOVERY.md), [Intelligence Center](../GLAFIRA_INTELLIGENCE_CENTER.md), [Autonomous Runtime](../GLAFIRA_AUTONOMOUS_RUNTIME_24X7.md), [Architecture and Execution Model](../ARCHITECTURE_AND_EXECUTION_MODEL.md), [Account Auth and Identity](../ACCOUNT_AUTH_AND_IDENTITY.md), [Product Architecture](../PRODUCT_ARCHITECTURE.md).

## Context

The repository contains specifications written at different stages. Some older product documents describe a shared Core and Windows-authoritative Bridge host, while later ADR/contracts define independent local Core installations and authenticated task transfer. The owner reviewed the architecture boundaries and explicitly confirmed the decisions below. This ADR records those decisions; it does not claim that the described capabilities are already implemented.

## Accepted decisions

### 1. Core Foundation

Core Foundation is an internal submodule/specification of GLAFIRA Core. It is not a separate product or a separate top-level runtime authority.

### 2. Bridge

Bridge is a separate logical transport layer with its own versioned contracts. It is not part of Core and is not a separate user-facing product. Initially, the Bridge Server runs inside Windows Desktop Hub. It may later move into a separate process without changing its public contracts or requiring client applications to be redesigned.

### 3. Applications and Windows Agent

- GLAFIRA Desktop is a standalone Windows application.
- GLAFIRA Android is a standalone Android client application, independent of Desktop.
- Windows Agent is a separate background Windows worker/service. It performs local tasks through Bridge contracts and is managed by Windows Desktop Hub; it does not become an independent Core or owner authority.
- iOS is a native peer client and does not host a third Core.

### 4. Dual local Core installations

There is one Core architectural component/specification with two independent local installations:
- Android Core, with its own durable data and task queue.
- Windows Desktop Core, with its own durable data and task queue.

Neither installation is globally authoritative over the other. Each Core executes tasks within its local ownership domain. Protected task handoff and explicit ownership transfer between installations occur through Bridge. A peer outage does not stop safe local work; work requiring the unavailable peer remains pending until authenticated communication resumes. No third global task authority or competing global queue is introduced.

### 5. Backup & Recovery

Backup & Recovery is one architectural mechanism with separate archives and recovery procedures for Android Core and Windows Desktop Core. Each archive identifies its Core installation, schema and version. A restore targets only its corresponding installation; it must not merge the two local databases or silently transfer task ownership. Existing integrity, encryption, staging, validation and rollback requirements remain in force.

### 6. Intelligence Center

Intelligence Center is a functional subsystem inside each local GLAFIRA Core installation, not a separate application and not a third Core. It governs model/provider routing, role and skill catalogs, knowledge, evaluation and competency development. Core retains operational memory authority, policy and permissions. Intelligence Center state is local to each Core installation. Shared skill/knowledge packages may be distributed as controlled, signed and versioned packages; installation does not grant additional permissions.

### 7. Voice Assistant

Voice Assistant is an optional, pluggable Core extension and is disabled by default. It does not create a separate memory, authority layer or coordinator.

### 8. Professional roles

Professional roles are catalog entries managed by Intelligence Center, not separate applications or top-level architecture blocks. SMM is a specialization of the Press Secretary role. Analytical reasoning is a general capability of every role; there is no separate “Analyst” role.

### 9. Community Exchange

Community Exchange is an external ecosystem catalog/distribution channel, not a GLAFIRA application or authority. Intelligence Center validates, imports, installs, updates and rolls back packages locally. Core policy determines what an installed package may access or execute. Package installation never grants implicit tool, network, filesystem, account or project permissions. Publication of user data, conversations, secrets or private materials requires explicit owner authorization and valid publication rights. Initial exchange may start with free packages; paid distribution is a later optional capability subject to legal and security review.

### 10. Autonomous operation

Android Core and Windows Desktop Core operate independently whenever their respective devices and operating systems permit. Neither device is the mandatory global master. If a peer is unavailable, the local Core continues safe local work; tasks requiring the peer wait for authenticated reconnection and controlled handoff. No duplicate authority or second canonical queue is created.

Platform constraints must be represented truthfully:
- Android uses a foreground service for user-visible ongoing work and WorkManager for durable deferred/recovery work; neither guarantees uninterrupted execution. Power-off, force-stop, Doze, vendor battery management and OS restrictions can pause work.
- Windows Desktop may remain active in the system tray when its window is closed; explicit Exit stops the process. Windows Agent remains a subordinate worker managed by Desktop Hub.
- Continuous operation while a device is unavailable requires a separately approved always-on host; no paid or rented server is silently introduced.

### 11. Updates and safe self-improvement

The update and self-improvement pipeline is governed by owner policy:
1. GLAFIRA may discover and download updates, validate publisher/signature, provenance, integrity and compatibility, and stage them for isolated checks.
2. Application, Core, contracts and policy packages are versioned and validated as distinct update classes.
3. Automatic installation is limited to update classes explicitly pre-authorized by the owner. Critical updates and changes affecting Core authority, security policy, permissions or data ownership require explicit owner approval.
4. Self-Improvement may diagnose failures, research alternatives, prepare a patch in an isolated branch, run bounded tests and present evidence. It cannot silently approve, publish or deploy its own changes.
5. Updates require regression evidence, staged rollout and a tested rollback path. A failed update must not corrupt user data or silently change authority.
6. Model adaptation/fine-tuning is not automatically trained on raw chat history or memory; it follows the separately specified curated-data and owner-approval process.

## Account and collaboration model — resolved by ADR-0005

The owner selected **independent owners/accounts**. GLAFIRA is a multi-user product in which each account is a separate personal AI office with its own owner, Core installations, memory, projects, provider credentials, vault, backup destinations and authority policy.

There is no shared organization, team workspace, shared project or cross-owner data access in the base architecture. One owner's agents, permissions and Core authority cannot be delegated to another owner by default. Any future cross-owner collaboration would require a separate owner-approved ADR and explicit consent, identity, authorization, isolation and audit contracts. See [ADR-0005](ADR-0005-independent-owners-and-account-isolation.md).

## Consequences and follow-up

- Older documents that describe one shared Core, Android as a passive client for a Windows-authoritative Core, or Windows Hub as the global Bridge/pairing authority must be reconciled with this ADR and the later dual-Core contracts.
- This ADR records target architecture and owner decisions only. It is not implementation evidence and does not mark any feature complete.
- Before implementation or documentation migration, retain the existing authenticated pairing, durable Outbox/Inbox, fencing, exact ACK, backup isolation, approval, trace/audit and rollback acceptance gates.
- The account model is resolved by ADR-0005. Organization/team sharing remains outside the base architecture and requires a separate owner-approved ADR.
