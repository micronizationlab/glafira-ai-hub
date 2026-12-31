# GLAFIRA Glossary

Short, newcomer-friendly definitions for common GLAFIRA terms. This glossary is based on the current README and architecture documents; when a document marks something as planned or proposed, that status is noted here too. If a term is unclear or documents disagree, ask in the relevant GitHub issue before guessing.

## Terms

### GLAFIRA Core
The central authority of the GLAFIRA system. Core is responsible for context assembly, memory access, agent delegation, review policy, tool authorization, and task outcome reporting. The [Core foundation specification](GLAFIRA_CORE_FOUNDATION_SPEC.md) describes this as the target baseline, and the [Core security and tools model](GLAFIRA_CORE_SECURITY_AND_TOOLS.md) defines how Core coordinates providers and external actions.

### Android Gateway / Bridge
This term refers to the Bridge connectivity layer used by GLAFIRA clients, not a second Core. The [Glafira Bridge spec](GLAFIRA_BRIDGE.md) describes Bridge as the authenticated exchange layer between Android/Desktop clients, Glafira Core, model providers, and approved tool connectors. Android is an independent client in that model; the Bridge architecture is documented but not deployed as a live connection yet.

### Windows Desktop
The Windows-first desktop companion application for GLAFIRA. The [Windows Desktop spec](GLAFIRA_DESKTOP.md) defines it as an independent, first-class client that shares Core authority and synchronized project memory, with opt-in tray/background behavior. Its status is specification/project-started until implementation and acceptance tests pass.

### Windows Agent
A Windows-side agent component referenced in the current delivery plan alongside Windows Desktop. The [collaborator handoff](GLAFIRA_COLLABORATOR_HANDOFF.md) describes Windows Desktop as the owner-operated control/compute host for Windows Agents, and current CI snapshots show Windows Agent checks as skipped rather than passed. Treat Windows Agent as planned/in-progress platform work, not a completed capability.

### Hub
GLAFIRA AI HUB is the name of this project/repository and the product surface that brings Core, projects, and clients together. In architecture planning, "Windows Desktop Hub" also refers to the Windows-side authoritative Bridge host/pairing authority for P3 integration (see [Product Architecture](PRODUCT_ARCHITECTURE.md)). The meaning depends on context, but it does not replace GLAFIRA Core as the source of truth.

### Owner generation
A Core safety concept used to prevent stale owner context from acting on current work. The [Product Architecture](PRODUCT_ARCHITECTURE.md) calls this "owner identity/generation fencing" and requires it across task claim, handler completion, result persistence, and recovery. It is part of P1 Core integration work and should be read as an engineering control, not a user-facing feature claim.

### Durable task queue
The persistent task-management mechanism Core uses to track work safely across restarts and failures. Roadmap and architecture documents describe it as a P1 Core responsibility, including dependencies, recovery, bounded concurrency, and safe execution state (see [Implementation Roadmap](IMPLEMENTATION_ROADMAP.md) and [Product Architecture](PRODUCT_ARCHITECTURE.md)). It is a foundational Core contract; do not treat documentation or partial PR work as proof of full completion.

### ACK (acknowledgement)
An explicit confirmation that a task/result handoff was received. The [collaborator handoff](GLAFIRA_COLLABORATOR_HANDOFF.md) and [Product Architecture](PRODUCT_ARCHITECTURE.md) require exact result delivery with explicit ACK/replay behavior for Bridge and Core flows. ACKs matter for reconnect and offline recovery because uncertain external actions must not be blindly replayed.

### Backup & Recovery
The planned system for encrypted backup, restore, and recovery of GLAFIRA data across devices. The [Backup & Recovery spec](GLAFIRA_BACKUP_AND_RECOVERY.md) defines constraints such as crash-safe backup/restore, integrity checks, and recovery behavior; roadmap documents place it as P2 after Core hardening. It is specified work, not an already-verified finished feature.

### AI provider adapter
A provider-specific integration that lets Core call an external AI model backend through a common contract. The [Core security and tools model](GLAFIRA_CORE_SECURITY_AND_TOOLS.md) and [Bridge spec](GLAFIRA_BRIDGE.md) describe providers (for example OpenAI or GigaChat) as replaceable peer engines, while Glafira Core keeps routing and final synthesis authority. Existing provider registry/coordinator work is referenced by the Core foundation spec, but adapters do not grant permissions or become the system authority.
