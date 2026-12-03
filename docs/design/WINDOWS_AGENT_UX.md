# Windows Agent UX — subordinate worker in GLAFIRA Hub

**Work Item:** GLAFIRA-S000-W09  
**WBS:** 1.8.1.1.1.1.1  
**Tracker:** #676  
**Exact protected Main/path pin:** `6e0ff8a1648cd762bdc71d66f6c68cffdb7b0361`  
**Path-pin commit:** `f5fd951818d17843fcc0425dcb6093cf13e70392`  
**WBS activation:** `RESERVED → IN_PROGRESS`, event 0003, 2026-12-02  
**Owner authorization:** W09-only priority exception in PR #837 comment #7280136957; design authoring after exact path pin; final owner acceptance pending  
**Status:** draft UX specification; independent review and owner acceptance pending

## 1. Product boundary

Windows Agent is a lightweight subordinate worker enrolled by the Windows Desktop Hub. It is not a Core, coordinator, policy authority or independent user-facing application.

- The Agent runs as a background worker with a compact tray status surface inside the existing Windows Hub UX.
- The Desktop Hub is the intended enrollment/transport host, but its complete enrollment, lease, heartbeat and task-transport contract is not yet implemented: #123 is open. Treat these interactions as `FUTURE` proposals until the corresponding contract and acceptance tests are merged; this UX document does not claim they exist.
- The authenticated owning Core remains authoritative for projects, conversations, provider grants, owner approvals and canonical task/result state.
- The Agent executes only typed, allowlisted, scoped task handlers. The UI must not imply generic shell access or unrestricted filesystem access.
- No hidden compute or silent data access is permitted.

Read-only contract inventory boundary: #123 (Windows Hub enrollment/transport) and #76 (Agent service/heartbeat/task runtime) remain open. No accepted, merged contract is relied on here for the current service lifecycle, tray-state source, heartbeat freshness, durable result ACK, pause/reconnect or owner-approved Hub profile. Until each owning contract and its acceptance tests are merged, every dependent control/state below is a `FUTURE` proposal, not an existing capability.

This document specifies UX only. It does not change Agent runtime, protocol, database, permissions, cryptography, scheduler or service behavior.

## 2. Visual direction

Use the accepted GLAFIRA direction: ICQ 2003 identity with restrained Apple/macOS polish and the mandatory ICQ flower. Shared visual-token values remain provisional pending #679. The Agent remains represented inside the existing Hub UI; do not create a separate Agent window or standalone product shell.

## 3. Tray status semantics

| State | Tray color | Exact meaning |
|---|---|---|
| Connected / healthy | Green | Authenticated Hub connection is current and worker health evidence is fresh |
| Idle | Green with idle label | Authenticated and healthy, no active task |
| Running | Green with activity indicator | Authenticated bounded task is running; task identity/progress available |
| Paused by owner | Gray | Owner explicitly paused the worker |
| Stopped / service not running | Gray | A separate, authoritative service-lifecycle signal confirms that the worker service is stopped; missing or stale heartbeat alone is insufficient |
| Disconnected / not checked | Gray | No current authenticated health evidence; a missing or stale heartbeat means disconnected/unknown, not stopped |
| Explicit error | Red | A concrete service/task error was observed |
| Revoked / authentication failure | Red | Hub/Core authority confirmed revocation or credential authentication failure |
| Unknown outcome | Amber/warning in detail | Operation may have been applied but acknowledgement is missing; do not imply success |

A process being present is not sufficient evidence for green. Stale or missing heartbeat is not “connected” and does not prove that the remote service is stopped; without separate service-lifecycle evidence, show Disconnected / Unknown. Offline is not revoked. If throttled, retain the authenticated health color and add a distinct accessible **Ограничена нагрузка** label; do not represent throttling as stopped or failed.

## 4. Screen and interaction inventory

### 4.1 Hub device inventory

Each Agent row displays:
- Friendly device name (informational only).
- Stable authenticated Agent identity.
- Coordinator/Hub identity and authenticated connection state.
- Last successful heartbeat timestamp.
- Granted capabilities/scopes.
- CPU/memory/concurrency ceilings where configured.
- Current task count and bounded progress summary.
- State and last explicit error.

Actions (all `FUTURE` until their owning Hub/Agent contracts are implemented): **Открыть**, **Приостановить / Возобновить** where supported, **Отозвать доступ**, **Диагностика**.

All owner-visible labels and explanatory messages use Russian as the source locale. English identifiers in this specification (for example, `INVITATION_EXPIRED`) are protocol/state names, not literal UI copy; implementations localize them to Russian.

Do not expose secrets, private keys, bearer credentials, raw task payloads or sensitive file paths.

### 4.2 Enrollment and owner consent

Enrollment is intended to be initiated from the Hub, not autonomously by the Agent (`FUTURE` pending #123/#76).

The owner reviews:
- Agent identity and device fingerprint.
- Authenticated coordinator identity.
- Requested typed capabilities/scopes.
- Resource ceilings and concurrency.
- Whether the worker can access local files, and the exact allowlisted locations/types where applicable.
- Data categories that may leave the device.

Default is deny. The Agent must not self-enroll, self-approve or widen scopes after update/reboot. The proposed proof flow verifies a short-lived signed enrollment descriptor, pins the coordinator logical ID and verified TLS/public-key identity, compares the Agent fingerprint, and displays the contract's short authentication string for explicit owner comparison/confirmation before approval. The owner must confirm that the value shown by the Agent matches the value shown by the trusted Hub channel. A device name or LAN address is not identity proof. These verification mechanics are `FUTURE` until #123/#76 implement and test them. If the descriptor or trust source is unavailable, enrollment is blocked rather than downgraded to an arbitrary LAN endpoint.

### 4.3 Agent detail

Sections:
1. **Overview** — authenticated status, service lifecycle, coordinator identity and last heartbeat.
2. **Capabilities** — requested vs granted typed handlers; unsupported capabilities are not selectable.
3. **Current task** — task ID, type, bounded progress, start time, lease state, cancellation/pause availability.
4. **Resources** — configured and observed CPU, memory, concurrency, network and storage limits only where measured.
5. **History** — redacted task outcomes, owner actions and reconnect events.
6. **Diagnostics** — safe metadata export with credential and payload redaction.

### 4.4 Task progress

For each running task show task identity, approved task type, issuing Hub and owning Core reference where available, start time, last progress update, bounded progress, lease/heartbeat state, pause/cancel availability, result submission and acknowledgement state.

Distinguish these states:
- RUNNING
- PAUSE_REQUESTED
- PAUSED
- RESULT_READY_LOCAL
- RESULT_SENT
- ACKNOWLEDGED_BY_HUB (only after a durable ACK matching the exact task identity is received; a transport response alone is not an ACK)
- CORE_RESULT_COMMITTED (only when the owning Core confirms)
- FAILED
- OUTCOME_UNKNOWN
- CANCEL_REQUESTED (owner cancellation requested; awaiting handler/Hub acknowledgement)
- CANCELLED_CONFIRMED (authoritative cancellation acknowledgement received)
- CANCEL_OUTCOME_UNKNOWN (request may have reached the Agent/Hub but acknowledgement is missing)

For handlers that support cancellation, keep the task active while `CANCEL_REQUESTED` is pending. Show `CANCELLED_CONFIRMED` only after an authoritative acknowledgement; on lost acknowledgement show `CANCEL_OUTCOME_UNKNOWN` and reconcile without blind replay. If the owning Core commits the result before cancellation is authoritatively confirmed, `CORE_RESULT_COMMITTED` wins, cancellation becomes unavailable, and the UI records that the cancellation request did not cancel the committed result. If cancellation is confirmed first, show `CANCELLED_CONFIRMED`; if ordering is unknown, reconcile the owning Core's canonical state. Unsupported handlers must not expose a cancel action.

Do not show a task as completed merely because the Agent finished local execution. `OUTCOME_UNKNOWN` must be represented by the owning Core's canonical task state and reason code; a Hub-local status must not bypass that reconciliation. A network loss while running produces an unknown/reconciliation state, not automatic replay.

### 4.5 Pause, resume and owner-priority preemption

- Pause request shows pending until the Agent acknowledges a safe pause point.
- If a handler cannot safely pause, the UI explains that limitation and offers only the supported cancellation/reconciliation action.
- Resume requires current authorization and a valid lease/task state.
- Owner-priority work may preempt only through the existing scheduler contract; the UI must not imply that an unsafe external operation can be interrupted or replayed.
- A network loss while running produces an unknown/reconciliation state, not automatic replay.

### 4.6 Revoke and credential rotation

Revoke confirmation identifies the exact Agent and states that its future authenticated operations will be rejected after the owning authority confirms the change.

- Successful revoke is shown only after an authoritative acknowledgement.
- Before revoking an Agent with an active lease, require an explicit disposition for that task (continue under a safely fenced owner, cancel with authoritative confirmation, or reconcile as unknown); revocation alone does not prove execution stopped.
- Lost acknowledgement becomes OUTCOME_UNKNOWN; reconcile before claiming revoked or issuing new credentials.
- Credential rotation is a separate owner-approved operation, not a side effect of reconnect.
- Never delete the last recoverable credential before a replacement is confirmed.

### 4.7 Resource controls

Resource-control UI is `FUTURE` until #76 supplies measured usage and enforceable limits. Show configured ceilings separately from observed usage:
- CPU ceiling and throttling state.
- Memory ceiling.
- Maximum concurrent tasks.
- Network allowance/metered-network state where supported.
- Storage quota and cleanup policy where supported.
- Pause-on-error and safe shutdown behavior.

If a sensor or measurement is unavailable, show **Не измеряется** rather than zero. No contribution or compute-reward controls are implied by this UX.

### 4.8 Diagnostics and error detail

Diagnostics may include timestamps, error category, task ID, handler ID, lease state and redacted transport status. They must exclude API keys, tokens, cookies, private keys, credential material, raw task payloads, conversation contents and unbounded filesystem paths or arbitrary command output.

Errors distinguish network, authentication, revoked, lease expired, unsupported handler, resource limit and unknown outcome. Each error explains whether retry is safe; no blind replay is offered.

### 4.9 Enrollment scenario matrix

Every enrollment attempt is bound to one invitation nonce, one authenticated Agent identity, a trusted Hub enrollment descriptor and one explicit owner decision. If the trusted descriptor or trust source is unavailable, enrollment is blocked; the UI must not downgrade to an arbitrary LAN endpoint. A device name, LAN address, process presence or a replayed code is never proof of identity.

| Scenario | Initial state | Owner action | Expected UI state | Result / retry behavior | Consent and security result |
|---|---|---|---|---|---|
| First-time enrollment | No enrollment record; one trusted, unexpired invitation is available | Review the authenticated Agent identity, fingerprint, Hub identity, requested scopes and resource limits; explicitly approve or deny | `AWAITING_OWNER_REVIEW`, then `APPROVAL_IN_PROGRESS`; show success only after authoritative acknowledgement | Ticket redemption's protocol response `ENROLLED` is not owner approval. Map it to `PAIRED_PENDING_APPROVAL` until the authenticated Hub owner-approval decision and scheduler-profile grant are committed; only then show approved `ENROLLED`. `DENIED` follows an explicit authoritative rejection. A lost acknowledgement is `OUTCOME_UNKNOWN`; reconcile the same attempt before retrying | Approval is explicit and bound to the displayed identity and exact scope set; denial grants nothing |
| Invitation expired | `INVITATION_ISSUED`, `AWAITING_AGENT_PROOF` or `APPROVAL_IN_PROGRESS`; the invitation TTL elapses before proof or before the approval transaction commits | Select **Create new invitation** only after reviewing the device identity again | Show `INVITATION_EXPIRED`; disable approval for the expired nonce, including when proof was already verified | Expiry is terminal. The approval commit must atomically re-check that the same invitation is still unexpired and that no owner approval has already been committed for it; if either condition fails, commit no new grant or worker. Ticket redemption (`consumed_at_ms`) is a separate protocol event and must not be used as the approval-commit guard: a ticket may already be consumed while owner approval is still pending. A new invitation uses a fresh nonce and restarts proof verification | No consent is consumed by expiry; verified proof alone never authorizes a later commit |
| Pairing proof rejected | `AWAITING_AGENT_PROOF`; the pairing endpoint returns only its non-disclosing `PAIRING_REJECTED` response | Do not approve or infer a wrong code, lockout, expiry or retry eligibility from this response. Re-check identity out of band; offer cancel/new invitation only after a separate authenticated owner-only status confirms the prior invitation is terminal or locked | Show the same generic `PAIRING_REJECTED` message. Do not expose a denial reason, attempt count or retry affordance unless a separate authenticated owner-only source explicitly provides the required state | Do not retry automatically. Reconcile invitation state through the trusted owner channel; only a confirmed terminal/locked state permits a fresh nonce and proof attempt | No grant or consent is created from a rejected proof; endpoint response discloses neither the reason nor retry eligibility |
| Authenticated identity / fingerprint mismatch | `AWAITING_AGENT_PROOF`; the presented identity or fingerprint differs from the trusted invitation descriptor | Stop the attempt; inspect the device and Hub identity, then explicitly cancel and restart only after verification | Show `IDENTITY_MISMATCH` / `ENROLLMENT_BLOCKED`; keep approval disabled and identify the mismatching field without exposing secrets | No enrollment, worker or lease is created. Do not retry the same invitation with a different identity; use a fresh invitation after investigation | A device name, LAN address or user confirmation cannot override the mismatch; no consent is requested or consumed |
| Concurrent identical approvals | One invitation/device is in `APPROVAL_IN_PROGRESS`; a second owner session submits the same authenticated identity and exact scope payload | The owner may wait or refresh the existing attempt; do not submit a different payload | Both sessions converge on the same `APPROVAL_IN_PROGRESS` and then the one authoritative terminal state | Idempotent duplicate returns the existing request's current state: pending while the first request is pending, and the committed result only after authoritative terminal acknowledgement; exactly one enrollment, grant and worker exists | One explicit approval is bound to one identity and one exact scope set |
| Concurrent conflicting approvals | One invitation/device is in `APPROVAL_IN_PROGRESS`; a second session submits a different identity or scope payload | Stop and inspect the authoritative device/invitation record; do not attempt a second approval | Show `APPROVAL_CONFLICT_REJECTED`; while the first request is pending, keep it in `APPROVAL_IN_PROGRESS` and do not display any decision as committed. Reconcile by the original request identity; show a terminal decision only after authoritative acknowledgement | Conflicting request is rejected. Reconcile the first request's authoritative result before a fresh invitation or new owner decision | The owning authority serializes decisions; no second grant, worker or lease is created |
| Trusted descriptor unavailable | No trusted Hub enrollment descriptor or trust source can be verified | Restore the trusted descriptor/trust source; do not approve an endpoint manually | Show `TRUST_SOURCE_UNAVAILABLE` and `ENROLLMENT_BLOCKED`; hide/disable approval | Retry only after the trusted descriptor is restored; never fall back to an arbitrary LAN endpoint | Owner consent cannot authorize an unverified endpoint and is not requested or consumed |

Additional rules:
- A retry of an in-progress approval is idempotent only when the authenticated Agent identity, invitation nonce, request identity and exact scope payload match the original attempt. Concurrent sessions retrying one logical approval must reuse the same request identity. After approval is committed, a repeat carrying that same identity, nonce, request identity and payload returns the original committed result and opens the existing device record; it must not create another enrollment, grant or worker. Retain the durable request/result binding for the lifetime of the authoritative enrollment record; do not invent a shorter UX-only retry window. A different request identity or changed payload is a distinct request and is rejected as replay/conflict.
- Concurrent approvals for the same invitation are serialized by the owning authority: identical payloads converge on one request state; conflicting payloads are rejected and require the owner to reconcile the first request. Inspect a committed device record only after authoritative terminal acknowledgement; while the first request is pending, retain `APPROVAL_IN_PROGRESS` and do not imply that a decision exists.
- The pairing endpoint may return protocol `ENROLLED` when the ticket is redeemed; the UI must still show `PAIRED_PENDING_APPROVAL` until the separate authenticated owner-approval/scheduler-profile commit is acknowledged by the Hub.
- `APPROVAL_IN_PROGRESS` is the single owner-visible in-flight approval state. `ENROLLMENT_COMMITTING` (if emitted by an implementation) is an internal persistence substate mapped to `APPROVAL_IN_PROGRESS`, not a second UI state; both concurrent sessions show the same pending state until authoritative acknowledgement.
- The Hub shows success only after authoritative enrollment acknowledgement. A lost acknowledgement is `OUTCOME_UNKNOWN`; reconcile the same attempt before retrying, and never silently create a second worker.
- Expiry, denial, lockout, replay rejection and revocation are distinct terminal states. They must not collapse into a generic red error or a green connected state.
- The owner sees the exact capability/resource summary again for every new invitation. Consent from another device, prior nonce or earlier enrollment is never inherited.

## 5. State matrix

| State | Entry evidence | Owner-visible action |
|---|---|---|
| Not enrolled | No authenticated enrollment record | Start enrollment |
| Enrollment pending | Signed invitation/proof awaits approval | Review identity/scopes or cancel |
| Owner consent denied | Owner explicitly rejects the displayed identity/scopes | No grant; issue a new invitation only after a new owner decision |
| Invitation expired | Invitation TTL elapsed before proof or before the approval transaction commits | Start a new invitation with a fresh nonce; an expired invitation cannot commit enrollment even if proof was previously verified |
| Pairing proof rejected | `AWAITING_AGENT_PROOF`; the endpoint returns generic `PAIRING_REJECTED` | Keep approval disabled and consult a separate authenticated owner-only status; do not infer a wrong code, attempt count, lockout, expiry or retry eligibility from the endpoint response | Show the same generic `PAIRING_REJECTED`; hide reason, attempt count and retry/cancel affordances until owner-only evidence establishes the allowed action | No automatic retry. A retry may be offered only when authenticated owner-only status explicitly confirms the attempt is still eligible; a fresh nonce is allowed only after terminal/locked status and identity re-verification | No grant or consent is created; the endpoint discloses neither reason nor retry eligibility |
| Invitation locked | A separate authenticated owner-only status confirms that the invitation is terminal/locked | Re-verify the Agent identity out of band, then create a new invitation | Show `INVITATION_LOCKED` only when the owner-only status confirms lockout; do not derive it from generic `PAIRING_REJECTED` | The locked invitation cannot be retried; issue a fresh nonce only after identity re-verification | No prior proof or consent is inherited |
| Identity mismatch / enrollment blocked | Authenticated Agent identity or fingerprint differs from the trusted invitation descriptor | Keep approval disabled; investigate and cancel the attempt, then issue a fresh invitation only after verification |
| Replay rejected | Invitation nonce or proof is reused by a different identity or terminal attempt | No worker/lease is created; investigate or start a new owner-approved enrollment |
| Paired / approval pending | Agent pairing proof exists, but the owning authority has not confirmed owner approval and granted capabilities | Show **Ожидает одобрения**; do not show approved/connected-with-grants or permit task execution |
| Already enrolled / approved | Same authenticated Agent repeats an idempotent request and the authoritative approval/grant record exists | Return the committed result and open the existing device record; never create a duplicate worker |
| Approval conflict rejected | Concurrent owner sessions submit different identity/scope payloads for one invitation | Reconcile the first request by its request identity with the owning authority; inspect a committed result only after terminal acknowledgement |
| Enrollment blocked | Trusted enrollment descriptor or trust source is unavailable | Restore the trusted descriptor; do not fall back to an arbitrary LAN endpoint |
| Revoked rejected | Previously revoked identity attempts to reconnect | Reject the old identity; require a fresh enrollment and owner consent |
| Connected / idle | Authenticated heartbeat and current trust | Inspect, pause, revoke |
| Running | Active valid lease and handler status | Inspect; pause/cancel only if supported |
| Paused | Explicit pause acknowledgement | Resume or revoke |
| Throttled | Configured resource cap reached | Keep the healthy connection color if authenticated; show an accessible **Ограничена нагрузка** label and inspect limits; resume only when safe |
| Disconnected | Heartbeat expired or transport unavailable | Wait/reconnect; no success claim |
| Error | Explicit failure response | Inspect redacted diagnostic |
| Outcome unknown | Request may have reached Hub/Core but ACK missing | Reconcile; do not replay blindly |
| Revoked | Authoritative revoke acknowledgement | New owner-approved enrollment only |

## 6. Accessibility and compact tray behavior

- Tray icon has a text status accessible to screen readers.
- Color is never the only status indicator.
- Keyboard navigation works in the detailed status window; every action has a visible label.
- Focus returns to the invoking row after dialogs close.
- High-contrast mode preserves state symbols and focus rings.
- Compact mode may collapse details but never hides revoked/error/unknown state.
- Notifications contain no task payload or private data.
- Quiet hours suppress noncritical notifications but never hide security revocation or owner approval requirements.

## 7. Acceptance checklist

- [ ] Agent is represented only as a subordinate worker inside the existing Hub UI.
- [ ] Enrollment is owner-approved and binds authenticated identity, fingerprint, scopes and resource limits.
- [ ] No arbitrary LAN endpoint or device-name-only trust.
- [ ] Green/gray/red semantics match actual authenticated evidence.
- [ ] Task progress distinguishes local result, Hub acknowledgement and Core commit.
- [ ] Pause/resume/cancel are offered only when supported by the handler contract.
- [ ] Resource ceilings and observed measurements are separate.
- [ ] Diagnostics redact credentials and payloads.
- [ ] Offline, revoked, explicit error and unknown outcome remain distinct.
- [ ] Keyboard, screen-reader, high-contrast and compact tray behavior are specified.
- [ ] Independent review and explicit owner design acceptance are recorded.

## 8. Dependencies and non-claims

- #123 is OPEN and specifies the intended Windows Hub HTTPS host, signed pairing, durable leases/heartbeats/results and scheduler. The Hub contract is not yet complete; enrollment, authenticated endpoint, durable idempotency/commit ACK, lease and scheduler interactions in this UX remain `FUTURE` until implemented and independently accepted.
- #76 is OPEN and specifies the Agent service lifecycle, heartbeat, typed handlers, resource reporting, revoke and credential rotation. These are requirements, not proof of implementation; service lifecycle and resource-control UI remain `FUTURE` until implemented and accepted.
- Shared visual tokens #679/#684 remain provisional. This specification defines information architecture, states, copy and accessibility only; exact token values and final visual styling remain FUTURE.
- This design does not implement or validate service lifecycle, installation, multi-node operation, network recovery, credential rotation, live two-PC enrollment or a ten-node test harness.
- No Agent runtime source, protocol, database, permission, cryptography or scheduler changes are included.
