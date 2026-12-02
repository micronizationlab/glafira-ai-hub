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
- The Desktop Hub coordinates enrollment, worker identity, leases, heartbeat and task transport under the existing contract.
- The authenticated owning Core remains authoritative for projects, conversations, provider grants, owner approvals and canonical task/result state.
- The Agent executes only typed, allowlisted, scoped task handlers. The UI must not imply generic shell access or unrestricted filesystem access.
- No hidden compute or silent data access is permitted.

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
| Stopped / service not running | Gray | Worker service is not running |
| Disconnected / not checked | Gray | No current authenticated health evidence |
| Explicit error | Red | A concrete service/task error was observed |
| Revoked / authentication failure | Red | Hub/Core authority confirmed revocation or credential authentication failure |
| Unknown outcome | Amber/warning in detail | Operation may have been applied but acknowledgement is missing; do not imply success |

A process being present is not sufficient evidence for green. Stale heartbeat is not “connected”. Offline is not revoked.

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

Actions: **Открыть**, **Приостановить / Возобновить** where supported, **Отозвать доступ**, **Диагностика**.

Do not expose secrets, private keys, bearer credentials, raw task payloads or sensitive file paths.

### 4.2 Enrollment and owner consent

Enrollment is initiated from the Hub, not autonomously by the Agent.

The owner reviews:
- Agent identity and device fingerprint.
- Authenticated coordinator identity.
- Requested typed capabilities/scopes.
- Resource ceilings and concurrency.
- Whether the worker can access local files, and the exact allowlisted locations/types where applicable.
- Data categories that may leave the device.

Default is deny. The Agent must not self-enroll, self-approve or widen scopes after update/reboot. A device name is not identity proof. If the authenticated enrollment descriptor or trust source is unavailable, enrollment is blocked rather than downgraded to an arbitrary LAN endpoint.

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
- ACKNOWLEDGED_BY_HUB
- CORE_RESULT_COMMITTED (only when the owning Core confirms)
- FAILED
- OUTCOME_UNKNOWN

Do not show a task as completed merely because the Agent finished local execution. A network loss while running produces an unknown/reconciliation state, not automatic replay.

### 4.5 Pause, resume and owner-priority preemption

- Pause request shows pending until the Agent acknowledges a safe pause point.
- If a handler cannot safely pause, the UI explains that limitation and offers only the supported cancellation/reconciliation action.
- Resume requires current authorization and a valid lease/task state.
- Owner-priority work may preempt only through the existing scheduler contract; the UI must not imply that an unsafe external operation can be interrupted or replayed.
- A network loss while running produces an unknown/reconciliation state, not automatic replay.

### 4.6 Revoke and credential rotation

Revoke confirmation identifies the exact Agent and states that its future authenticated operations will be rejected after the owning authority confirms the change.

- Successful revoke is shown only after an authoritative acknowledgement.
- Lost acknowledgement becomes OUTCOME_UNKNOWN; reconcile before claiming revoked or issuing new credentials.
- Credential rotation is a separate owner-approved operation, not a side effect of reconnect.
- Never delete the last recoverable credential before a replacement is confirmed.

### 4.7 Resource controls

Show configured ceilings separately from observed usage:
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

| Scenario | In-progress UI state | Terminal outcome | Retry behavior | Owner-consent behavior |
|---|---|---|---|---|
| First-time enrollment | `INVITATION_ISSUED` → `AWAITING_OWNER_REVIEW` → `AWAITING_AGENT_PROOF` | `ENROLLED` only after identity/proof verification and owner approval; `DENIED` if the owner rejects | A transient transport failure may resume the same unexpired invitation for the same authenticated device; after expiry or denial, issue a new invitation | Consent is explicit, scoped and bound to the displayed device fingerprint, Hub identity, capabilities and resource limits; denial grants nothing |
| Agent offline during enrollment | `WAITING_FOR_AGENT` while no authenticated handshake is received | `INVITATION_EXPIRED` when the invitation TTL ends, or `CANCELLED` when the owner cancels | Retry before expiry may resend the same invitation to the same device; after expiry create a fresh nonce and restart proof | No consent is consumed and no worker is enrolled while the Agent is offline or proof is incomplete |
| Duplicate or replayed enrollment | `ALREADY_ENROLLED` for an idempotent repeat from the same authenticated device; `REPLAY_CHECK` for a reused nonce | `ALREADY_ENROLLED` returns the existing device record without creating a second worker; a replay from another identity or a terminal attempt becomes `REPLAY_REJECTED` | Do not create another lease or worker. The owner may open the existing device record, revoke it, then start a new invitation | A prior approval cannot be replayed, transferred to another identity or used to widen scopes |
| Concurrent owner approvals | `APPROVAL_IN_PROGRESS` for the same invitation/device while an owner decision is being committed | One authoritative decision produces one `ENROLLED` result; a conflicting second payload becomes `APPROVAL_CONFLICT_REJECTED` and creates no second grant, worker or lease | An identical request returns the first committed result; a different scope/device payload must stop and be reconciled against the existing device record | Approval is serialized by the owning authority and bound to one identity and one exact scope set; two UI sessions cannot create two grants |
| Trusted descriptor unavailable | `TRUST_SOURCE_UNAVAILABLE` | `ENROLLMENT_BLOCKED`; no invitation can reach an approved/enrolled state | Retry only after the trusted Hub descriptor/trust source is restored; never fall back to a user-entered LAN endpoint | No consent prompt can authorize an unverified endpoint; owner consent is not requested or consumed until the trusted descriptor is available |
| Wrong pairing code / proof mismatch | `PROOF_REJECTED` with remaining-attempt guidance that does not reveal the correct code | `INVITATION_LOCKED` after the configured attempt limit; otherwise the current attempt remains rejected | Never retry the same rejected code automatically. After lockout, the owner must cancel and issue a new invitation/nonce | No consent is granted or consumed on a proof mismatch; the owner must review the identity and scopes again for a new invitation |
| Previously revoked device reconnects | `REVOKE_RECONCILIATION` only while an authoritative revoke result is unknown | `REVOKED` after authoritative acknowledgement; stale reconnect attempts become `REVOKED_REJECTED` | The old identity, invitation, lease and credentials cannot be resumed. A legitimate return requires a fresh enrollment with a new invitation and proof | Revocation is not reversed by reconnect or local UI action; fresh owner consent is mandatory for any new enrollment |

Additional rules:
- A repeated request is idempotent only when the authenticated Agent identity, invitation nonce and request identity all match the still-live attempt. Any mismatch is a replay rejection, not a second enrollment.
- Concurrent approvals for the same invitation are serialized by the owning authority: identical payloads converge on one result; conflicting payloads are rejected and require the owner to inspect the committed device record before any fresh invitation.
- The Hub shows success only after authoritative enrollment acknowledgement. A lost acknowledgement is `OUTCOME_UNKNOWN`; reconcile the same attempt before retrying, and never silently create a second worker.
- Expiry, denial, lockout, replay rejection and revocation are distinct terminal states. They must not collapse into a generic red error or a green connected state.
- The owner sees the exact capability/resource summary again for every new invitation. Consent from another device, prior nonce or earlier enrollment is never inherited.

## 5. State matrix

| State | Entry evidence | Owner-visible action |
|---|---|---|
| Not enrolled | No authenticated enrollment record | Start enrollment |
| Enrollment pending | Signed invitation/proof awaits approval | Review identity/scopes or cancel |
| Owner consent denied | Owner explicitly rejects the displayed identity/scopes | No grant; issue a new invitation only after a new owner decision |
| Invitation expired | Invitation TTL elapsed before authenticated proof | Start a new invitation with a fresh nonce |
| Proof rejected / locked | Pairing code or fingerprint does not match; attempt limit may lock the invitation | Do not retry the same code; owner must issue a fresh invitation |
| Replay rejected | Invitation nonce or proof is reused by a different identity or terminal attempt | No worker/lease is created; investigate or start a new owner-approved enrollment |
| Already enrolled | Same authenticated Agent repeats an idempotent request | Open the existing device record; never create a duplicate worker |
| Approval conflict rejected | Concurrent owner sessions submit different identity/scope payloads for one invitation | Inspect the one committed result; do not create another grant or worker |
| Enrollment blocked | Trusted enrollment descriptor or trust source is unavailable | Restore the trusted descriptor; do not fall back to an arbitrary LAN endpoint |
| Revoked rejected | Previously revoked identity attempts to reconnect | Reject the old identity; require a fresh enrollment and owner consent |
| Connected / idle | Authenticated heartbeat and current trust | Inspect, pause, revoke |
| Running | Active valid lease and handler status | Inspect; pause/cancel only if supported |
| Paused | Explicit pause acknowledgement | Resume or revoke |
| Throttled | Configured resource cap reached | Inspect limits; resume only when safe |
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

- #123 is the authoritative dependency for the Windows Hub enrollment/coordinator endpoint and Agent scheduler contract. Those route, credential, lease and scheduler semantics remain FUTURE until committed and independently accepted.
- #76 tracks the Agent service, heartbeat, typed-handler and resource-control runtime. The implementation and physical acceptance gates remain open; this UX document does not claim those capabilities are complete.
- Shared visual tokens #679/#684 remain provisional. This specification defines information architecture, states, copy and accessibility only; exact token values and final visual styling remain FUTURE.
- This design does not implement or validate service lifecycle, installation, multi-node operation, network recovery, credential rotation, live two-PC enrollment or a ten-node test harness.
- No Agent runtime source, protocol, database, permission, cryptography or scheduler changes are included.
