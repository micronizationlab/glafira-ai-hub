# GLAFIRA AI HUB — Engineering Roadmap

This roadmap records the owner's priority order. Features remain on the roadmap even when they are not in the current sprint. A specification is not considered implemented until code, tests and an end-to-end acceptance check exist.

## Owner's active execution order — authoritative

The owner reconfirmed the following complete order on 2026-11-26. It supersedes the older 2026-11-20 P0/P1/P2 grouping and any stale dispatcher or collaborator ranking.

1. **P1 — GLAFIRA Core:** durable ownership/state, SQLite concurrency, bounded workers, dependency scheduling, cancellation, crash recovery, provider/tool boundaries, idempotency, result delivery, Trace/Audit and policy.
2. **P2 — Backup & Recovery:** encrypted/versioned backup, integrity verification, safe restore, recovery staging, rollback safety and clean-device acceptance.
3. **P3 — Bridge / Windows Desktop-Hub / Android client integration:** authenticated Task/Result/Lease protocol, pairing, revocation, durable delivery, ACK, heartbeat, reconnect, authoritative Desktop Hub host and dependent Android pairing/client work. Bridge/Hub prerequisites precede dependent Android pairing work.
4. **P4 — iOS and specialist-agent feature work:** iOS protocol alignment, agents, connectors and training after Core, Backup and Bridge/Desktop foundations.
5. **P5 — Token/GCU:** non-issuing calculator/specification only; no issuance, wallet, payments or production economics without separate owner approval.
6. **Cross-cutting Workstream 11 integration:** reconcile helper intake, review, CI, merge and post-merge actions for eligible higher-priority work. This is not a separate product priority and does not create a second runtime queue.

Android and Windows Desktop remain the primary runtime surfaces, but client feature work does not displace Core or Backup. The feature sections below are a capability catalogue, not an alternative active dispatch order.
A higher-priority item waiting on CI, hardware, review or a conflicting file is not a reason to idle. Start the highest-priority independent action below it, then rescan from P1 Core whenever a slot opens. Every GitHub visit requires status refresh, exact-head run/log inspection, test-count verification and immediate dispatch of the next safe action. Never treat a skipped test as a pass.

## Priority 1 — GLAFIRA Core (the brain and system authority)

Goal: make Glafira a reliable coordinator for the entire AI office. Core is the highest engineering priority and the single authority for task execution, permissions and agent coordination.

1. Define and enforce the authority model: owner is final decision-maker; Glafira coordinates; specialist agents advise and execute only within granted permissions; model providers are replaceable engines.
2. Stabilize provider registry, primary-model selection, fallback, timeout, retry, cancellation and error reporting.
3. Improve consultation policy: call peers only when useful; never forward project-restricted data; primary Glafira model owns final synthesis.
4. Implement context assembly with project isolation, role instructions, skill references and source citations.
5. Add tool permission scopes, approval gates, audit trail and safe handoff for unsupported actions.
6. Add coordinator tests: routing, provider failures, secret redaction, peer selection, context boundaries, approval behavior and final synthesis.
7. Add health/diagnostics so the owner can see why a model or tool was selected and whether an operation actually completed.
8. Make unified operational memory part of Core: owner, project, agent, conversation and working scopes; provenance, confidence, classification, expiry, owner correction/export/deletion and policy-filtered retrieval.
9. Define provider-independent agent contracts and one shared executor; roles never grant permissions by themselves.
10. Add an independent Reviewer with ACCEPT/REVISE/REJECT/ESCALATE outcomes, deterministic checks, bounded revision cycles and fail-closed behavior.
11. Add a structured, redacted, project-scoped Trace/Audit event stream for tasks, memory, reviews, policy, approvals, providers and tools.
12. Add Core acceptance tests for scope isolation, memory lifecycle, reviewer boundaries, secret redaction, trace continuity and backup/restore consistency.

Foundation contracts are specified in [GLAFIRA CORE — Foundation Technical Specification](GLAFIRA_CORE_FOUNDATION_SPEC.md). A specification is not implementation evidence.

No external irreversible action (send, publish, purchase, delete, alter business records) without explicit approval or a narrowly scoped owner policy.

## Priority 2 — Backup & Recovery

Goal: protect user data before expanding the product.

1. Encrypted, versioned backup archive created on-device.
2. Integrity verification and safe restore workflow.
3. Daily Android WorkManager schedule with retry and owner-visible status.
4. Free off-device destinations: Google Drive and Yandex Disk using owner-authorized OAuth.
5. Email fallback only for small archives; OAuth only, never mailbox passwords.
6. Replace the current cloud backup only after a new upload has completed and been verified; keep one current copy in steady state.
7. New-device restore test. API keys, OAuth tokens and device-bound Keystore secrets remain excluded by default and must be reauthorized after restore.

No rented server or paid backend is required for the initial implementation. Android background execution is best-effort, not an exact-time guarantee. Cloud free-tier quotas can change.

## Priority 3 — Autonomous Runtime, Bridge, Roles and Voice

The owner-controlled 24/7 runtime model, Android foreground-service/WorkManager split, recovery behavior and honest uptime limitations are specified in [GLAFIRA Autonomous Runtime — 24/7 operating model](GLAFIRA_AUTONOMOUS_RUNTIME_24X7.md).

1. Make role definitions executable and provider-independent.
2. Add role registry and project-level assignment.
3. Implement the optional Voice Assistant plugin with a simple enable/disable, plugin selection and availability status.
4. Preserve automatic voice delivery profiles: personal chats use the selected informal profile; work chats use the formal profile; uncertain chat type defaults to formal.
5. Apply consent and licensing safeguards for recognizable real-person voices.
6. Add Press Secretary / Communications & Media, Banker / Finance, Accounting & Tax, Врач / Medical Intelligence, Юрист / Legal Intelligence and Commercial Director roles. Analytical reasoning is a mandatory shared capability of every agent; do not create a standalone Analyst role.
7. Voice and role behavior must not change facts, permissions, privacy or authority.

## Priority 4 — Knowledge Ingestion and Retrieval Extensions

Unified operational memory is a Priority 1 GLAFIRA Core responsibility and is specified in [GLAFIRA CORE — Foundation Technical Specification](GLAFIRA_CORE_FOUNDATION_SPEC.md). This later priority covers source-document knowledge, not a second memory system.

1. Add document, file, website and connector ingestion with hybrid retrieval, citations and scheduled re-indexing.
2. Support shared project knowledge without leaking restricted data across projects or agents.
3. Add context compaction and long-running task summaries while preserving durable facts and decisions.
4. Preserve source metadata, jurisdiction/date, access policy and citations for retrieved knowledge.

## Priority 5 — Multi-Agent Workforce

1. Add a coordinator-led team of narrowly scoped specialist agents with explicit role contracts.
2. Support sequential, conditional, parallel and delegated handoffs with structured inputs and outputs.
3. Allow independent review/verification agents and require evidence for completion claims.
4. Show task ownership, dependencies, handoffs, status and shared project context.
5. Enforce project boundaries, least privilege and per-agent tool scopes.

## Windows Desktop Bridge implementation baseline

A first JVM 17 Desktop Bridge module is being integrated as a command-line validation client, not as the final Windows Desktop GUI. It includes owner-approved pairing, an encrypted local credential vault, bounded HTTPS transport, a durable task queue, interrupted-task recovery, bounded worker execution, a local Ollama handler and DRY_RUN previews. Its remaining limitations and build commands are documented in [desktop-bridge/README.md](../desktop-bridge/README.md).

The module is not yet the authoritative Core queue and must not be treated as the completed Windows Desktop host. The next stages are shared Core queue integration, Desktop UI/host, enrollment/heartbeats/result acknowledgements, Windows packaging and fleet management. LIVE external actions remain disabled.

## Priority 6 — Secure Device and Computer Bridge

1. Add an authenticated, paired Bridge for desktop and Android device actions.
2. Provide browser automation and controlled UI automation in isolated environments with minimal privileges.
3. Use domain/app allowlists, credential isolation, prompt-injection defenses and action logs.
4. Require owner approval for public, financial, destructive, privacy-sensitive or irreversible actions.
5. Add dry-run/preview mode and recovery checkpoints before consequential actions.

## Priority 7 — Skill Engine and Governed Plugin Marketplace

Owner-approved scope is tracked in [Plugin Ecosystem Issue #101](https://github.com/micronizationlab/glafira-ai-hub/issues/101). P4 specialist discovery/recommendations may proceed only when it does not displace P1 Core, P2 Backup or P3 Bridge/Desktop work, but no emulator-heavy jobs or production activation may interfere with release-critical validation.

1. Versioned skill manifest and package validation.
2. Local skill library with import/export, install/update/uninstall and rollback.
3. Project-scoped skill assignment.
4. No implicit tool/network/filesystem permissions from installing a skill.
5. Add role-specific test cases and acceptance checks.

## Priority 8 — Evaluation, Observability and Self-Monitoring

1. Project-scoped document ingestion and RAG.
2. Source metadata, dates, jurisdiction, citations and access filtering.
3. Owner feedback and improvement proposals.
4. Fixed role benchmarks, regression tests, prompt-injection and privacy tests.
5. Staging, owner approval and rollback for production skill changes.

## Priority 9 — Community Exchange

1. Free sharing and paid package listings.
2. Publisher identity, rights, license, provenance, privacy/security declaration and version history.
3. Moderation, malware/archive validation, revocation notices and quality benchmarks.
4. Start with free package exchange; add payment processing only after legal and security review.
5. Never publish private conversations, customer data, secrets or materials without rights.

## Priority 10 — Model Routing and Adaptation

1. Compare candidate foundation models against role-specific benchmarks.
2. Evaluate provider fine-tuning and local LoRA only for tasks with demonstrated need.
3. Use only authorized, curated datasets with source, consent, license and privacy review.
4. Hold out test data and compare against a fixed baseline.
5. Require owner approval before deployment. No automatic training on raw chat history.

## Priority 11 — GLAFIRA Self-Monitor and Safe Self-Improvement

1. Add GLAFIRA SELF-MONITOR: health checks for Core, queue, runtime, backups, Bridge, providers, agents and integrations.
2. Detect stalled tasks, repeated failures, expired credentials, backup drift, CI regressions and resource-limit breaches.
3. Provide an owner-visible event timeline, diagnostics, alerts and incident summaries.
4. Add GLAFIRA SELF-IMPROVEMENT as a proposal-and-validation pipeline: analyze failures, research options, propose a patch, create an isolated branch, run tests and report evidence.
5. Never let self-improvement silently change its own safety policy, authority model, approval requirements or production state.
6. Require signed/reviewable changes, regression tests, staged rollout and tested rollback for runtime or policy changes.

## Priority 12 — Voice, Model Adaptation and Personal Interaction

1. Preserve the optional voice plugin and support multiple selectable voice engines.
2. Add voice input/output profiles, interruption handling, transcription correction and spoken task confirmations.
3. Keep identity/voice imitation subject to consent, licensing and applicable safeguards.
4. Route tasks across cloud and local models based on quality, latency, privacy, availability and cost.
5. Maintain model-specific evaluations and fallback behavior; never switch providers in a way that silently changes privacy boundaries.

## Cross-cutting roadmap additions from competitive research

- Visual workflow designer: a readable graph of agents, tools, conditions, approvals and outputs; include run inspection, replay where safe, and version history.
- Dry-run and simulation: preview tool actions and expected changes against test or mocked data before live execution.
- Teach-by-demonstration skills: let the owner record or describe a repeatable procedure, then turn it into a reviewed, versioned skill.
- Event-driven automation: triggers from schedules, webhooks, messages, files and connected-app events, with deduplication and rate controls.
- Approval center: per-action policies, batch review, pause/resume, escalation reasons, expiration and revocation of grants.
- Credential broker: secrets stay outside model context; scoped tokens, OAuth refresh, per-project connections and revocation.
- Agent observability: end-to-end traces, tool inputs/outputs with secret redaction, latency, retries, cost, token usage and failure reason.
- Evaluation gates: role-specific test suites, quality thresholds, adversarial tests and regression checks before promotion.
- Resource governance: per-task step/time limits, concurrency caps, daily budgets, cost-based pauses and fallback model selection.
- Versioned rollback: immutable skill/workflow versions, staged activation, canary tests and one-click rollback.
- Owner-controlled memory: visible source/provenance, correction, export and deletion; separate personal and shared project memory.
- Multi-channel interface: consistent task status and approvals across Android, desktop, browser and messaging channels.

These are roadmap capabilities, not a claim that they are already implemented. Each requires an implementation plan, tests and end-to-end acceptance evidence before being marked complete.

## Owner-requested specialist agent — Кадровик (GLAFIRA HR Intelligence)

**Queue assignment: Queue 4 — deferred specialist project.** This is a separate owner-prioritized execution queue, not a change to the global P0–P5 dependency order. Documentation and specification refinement are allowed now; implementation, real HR data ingestion, connector activation and OSINT tool installation remain blocked until the owner explicitly starts Queue 4 after the higher-priority Core, Backup & Recovery, and Bridge/Windows Desktop work.

Add a dedicated `hr-intelligence` role to the in-app agent catalog. Its purpose is to maintain source-grounded personal and business contact cards, relationship context, interaction timelines, commitments and owner-only summaries.

The versioned role and training contract is [HR Intelligence Agent — Role, Training and Acceptance Contract](HR_INTELLIGENCE_AGENT_TRAINING.md). It defines:
- Broad read visibility over owner-connected and owner-authorized sources, with auditable/revocable source permissions; role membership never bypasses access controls or grants access to secrets.
- Evidence/provenance, confidence, identity disambiguation, contradiction handling and privacy minimization for every dossier fact.
- Nightly incremental refresh and owner-facing morning reports, with honest connector coverage and no automatic outbound contact.
- The owner's requested all-agent memory review gate: every eligible enabled agent is consulted; unavailable or unauthorized agents are marked NOT_REVIEWED; policy checks and owner approval apply before promotion.
- A staged training curriculum, synthetic/approved examples, role-specific evaluation suite and versioned promotion/rollback.
- In-app catalog status for enablement, source permissions, schedule, last refresh, pending reviews and training version.
- The additional sensitive HR/recruitment requirements: fact/inference separation, field-level PolicyEngine authorization, project/vacancy isolation, evidence-cited RAG, controlled resume import, interaction timeline, commitment proposals, encrypted artifact storage, audited access, deletion/retention lifecycle and explicit human approval for consequential actions.
- Advanced candidate-to-vacancy comparison is restricted to explainable job-related criteria and human review; automated hiring decisions, opaque suitability scores and worker mood/burnout profiling are excluded or disabled.
- PostgreSQL/pgvector are optional evaluation choices, not new mandatory infrastructure; graph storage is deferred until justified. Token-based licensing and marketplace ideas are future-only and require separate approval.
- Jurisdiction-specific legal review (including 152-FZ and GDPR where applicable) is a precondition to real-data processing; this specification is not legal advice or a substitute for a lawful basis.

Implementation is not complete merely because this roadmap and training contract exist. Follow the contract's implementation sequence and acceptance checklist; do not enable the agent or claim successful contact ingestion until source connectors, catalog UI, review coordinator, scheduled processing and tests are implemented. Queue 4 must not pre-empt active Core/Bridge/Desktop/Backup work.

## Continuous requirements across all priorities

- Project isolation and least privilege.
- Secrets never enter model prompts, logs, public skill packages or community datasets.
- External actions require owner approval unless narrowly pre-authorized.
- Clear distinction between proposal, successful execution and failure.
- Backups before risky migrations and a tested rollback path.
- Free-first infrastructure; no rented server without a separate owner decision.
- Update this roadmap when the owner adds requirements; do not silently drop prior commitments.

## Current implementation status

- Architecture documents exist for GLAFIRA Core, Voice Assistant, SMM, specialist roles, Intelligence Center and Backup & Recovery.
- Backup code now includes a versioned local archive, PBKDF2-derived AES-GCM encryption, manifest and SHA-256 checks, archive verification, manual export/restore, restore safety snapshot with rollback, Android WorkManager daily scheduling, and a user-selected Storage Access Framework cloud folder.
- The cloud worker uploads a new timestamped archive, reads it back and verifies it before deleting older current copies; steady state is one current archive. If the provider refuses deletion, it keeps the verified new copy and records a cleanup warning. The selected folder can be a Google Drive or Yandex Disk document provider when exposed by an installed app. This is not a direct Drive/Yandex REST OAuth adapter.
- Still required for Backup & Recovery: real-device/provider acceptance testing, permission-expiry and quota failure tests, clean-device restore test, status notifications, and optional email fallback. WorkManager timing is best-effort.
- GLAFIRA Core hardening has started: cross-provider consultation is owner opt-in and disabled by default; common tokens/passwords/contact details are pattern-redacted; the primary model can return a direct answer from the planning call to avoid duplicate requests; Council synthesis now follows the configured primary model.
- Still required for GLAFIRA Core: field-level data-sharing classifications, broader coordinator tests, timeout/cancellation/fallback policy, context-boundary tests, typed tool registry, approval engine, unified operational memory, independent Reviewer and structured Trace/Audit. Their contracts are specified but not yet implemented by the new specification PR.
- Voice runtime and Press Secretary/social connectors remain specifications until implemented and tested.

- Restore semantics hardened: selected backup now replaces the app-private file snapshot, including removing files created after that backup; safety snapshot rollback remains in place. Requires device acceptance tests.
- Latest observed PR #35 validation: Android Unit Tests passed, but Android Emulator Integration Tests failed because the emulator did not finish booting before timeout. This is an infrastructure/test-run failure, not a passing restore acceptance; rerun and investigate before merge.
- PR #37 WorkManager integration remains draft and unmerged; its latest observed CI runs were still in progress at the time of this roadmap update.


## Commercial GLAFIRA Network — business and token-economy track

This is a deferred commercial/network concept, not an active implementation track. Only non-issuing research, calculator and specification work may proceed without a separate written owner approval. No wallet, ledger, token issuance, transfer/settlement, compute rewards, token-based VPN tariff, paid provisioning or external marketplace work is dispatchable under the current P5 gate. Mother/account identity work may be considered only where it is independently required by P1 Core and has its own accepted WBS scope.

The detailed design, unresolved owner decisions, threat model, API candidates and acceptance gates are in [GLAFIRA Network — commercial product, registration, token economy and VPN](GLAFIRA_NETWORK_BUSINESS_AND_TOKEN_ECONOMY.md).

Only bounded non-issuing specification/research may proceed, and only when it does not displace ready P1–P4 work. Implementation remains deferred until separate written owner approval; this section is not an alternate dispatch queue.

### Tracked work
- **#114 — Mother registration, account registry and device enrollment (P1 Core):** authoritative account ID, unique username, passkey/password and recovery, device enrollment/revocation, user isolation.
- **#115 — Wallet and token ledger (DEFERRED; P5 owner-approval gate):** central double-entry journal, issuance, transfers and recipient synchronization are not authorized for implementation. Keep this item deferred until separate written owner approval explicitly authorizes the wallet/ledger/issuance scope; calculator/specification work only.
- **#116 — Distributed compute contribution (DEFERRED; P5 owner-approval gate):** opt-in resource budgets, signed sandboxed tasks, verification, reputation and rewards remain specification-only until separate written owner approval.
- **#117 — VPN control plane and tariffs (DEFERRED; P5 owner-approval gate):** token billing, production provisioning and per-device paid entitlements remain deferred until separate written owner approval, capacity/security benchmarks and legal review.
- **#109 — VPN app and self-hosted infrastructure (DEFERRED, P5):** no implementation, deployment, provisioning or billing until separate written owner approval and capacity/security/legal review.
- **#112 — Account-owned replication and encrypted recovery:** required for trustworthy multi-device onboarding.
- **#113 — Independent GLAFIRA peer network (DEFERRED, P5):** non-issuing concept/specification only; no peer settlement, wallet, issuance or transfer implementation until separate written owner approval.

### Delivery order
1. Continue P1 Core and its acceptance gates, then P2 Backup & Recovery; only after those prerequisites may P3 Bridge/Hub stabilization proceed. Preserve predecessor-first PR dependencies.
2. Define and validate shared identity/device/task contracts only in the current priority order and without creating a second task queue; wallet/issuer contracts remain deferred until separate written owner approval.
3. **P1 Core only:** implement Mother registration and account/device registry only if an independently approved Core WBS item requires it; do not couple it to wallet/issuer implementation.
4. DEFERRED: implement an authoritative wallet ledger and offline username-based transfers only after separate written owner approval.
5. **DEFERRED, P5:** voluntary compute contribution, rewards and marketplace implementation require separate written owner approval; specification only until then.
6. DEFERRED: implement VPN token tariffs and provisioning only after separate written owner approval plus server cost, capacity, security and jurisdiction reviews.
7. **DEFERRED, P5:** external project marketplace and inter-owner settlement require separate written owner approval; no dispatch or implementation under the current authorization.

Token issuance rates, VPN prices, supply policy and any cash/blockchain redemption remain undecided. Wallet, ledger, issuance, transfers and payment implementation remain DEFERRED until separate written owner approval, device/server benchmarks and legal/accounting review. Do not promise guaranteed earnings, cash value, unlimited VPN or zero-cost service.
