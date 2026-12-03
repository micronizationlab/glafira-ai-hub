# GLAFIRA Bridge Pairing UX

**Work Item:** `GLAFIRA-S000-W08`  
**WBS:** `1.3.1.1.1.1.1`  
**Tracker:** #677  
**Exact protected Main/path pin:** `6e0ff8a1648cd762bdc71d66f6c68cffdb7b0361`  
**Path-pin commit:** `fd0330818a603a4cae87d80ed46587d738eca676`  
**WBS activation:** `RESERVED → IN_PROGRESS`, 2026-12-02  
**Status:** draft UX specification; owner acceptance pending

## 1. Purpose and authority boundary

Specify the owner-visible Android ↔ Windows Desktop Hub pairing journey. The Windows Desktop Hub is the transport host and Agent-fleet coordinator; it is not a second GLAFIRA policy Core. The authenticated owning Core remains authoritative for projects, conversations, provider grants, credentials, task ownership and owner approvals.

This document describes UX and state handling only. It does not implement or approve a new pairing protocol, endpoint, cryptographic primitive, permission, or runtime behavior.

## 2. Current contract facts and known gaps

| Area | Current evidence | UX consequence |
|---|---|---|
| Windows Hub | #123 describes the HTTPS host, authenticated request pipeline, Agent pairing and Hub-local task/heartbeat operations. | Distinguish Hub transport enrollment from Core peer trust. |
| Core ownership | #366 and #381 define owner identity/generation, trusted-recipient requirements and stale-generation fencing. | A device name or local installation ID is not proof of owner authority. |
| iOS pairing mismatch | #392 records that iOS currently calls `POST /bridge/v1/pairing`, while the Windows host maps `POST /bridge/v1/pair`; the existing Agent ticket redemption is not the iOS owner-approval flow. | Do not present iOS peer pairing as end-to-end supported. The authoritative target and common versioned contract remain an owner/engineering decision. |
| Android transport | #137/#392 note that Android's Core gate is an authorization primitive, not an HTTPS listener. | Do not imply Android is hosting the pairing endpoint. |

Every UI state or action that depends on an unresolved server capability is marked **FUTURE / NOT IMPLEMENTED** at the point where it appears; this includes peer enrollment, approval, cancellation, revoke, credential rotation and reconnect controls until the matching role-specific runtime contract is implemented.

## 3. Entry points and screen inventory

### 3.1 Hub connection overview

Show:
- Hub identity and endpoint as supplied by the authenticated Hub connection profile.
- Certificate/fingerprint status only when obtained from the actual authenticated connection.
- Last authenticated contact time, connection state and current Core owner identity/generation where the protocol provides them.
- Actions (**FUTURE / NOT IMPLEMENTED** until the role-specific Hub/Core contracts are implemented and accepted): **Подключить устройство**, **Устройства**, **Диагностика**.

Do not infer trust from an IP address, hostname, device label or a successful TCP connection.

States:
- **Не подключено** — no authenticated session exists.
- **Подключение** — an owner-initiated handshake is in progress.
- **Подключено** — authenticated, currently reachable session with validated trust.
- **Нет связи** — previously paired identity, currently unreachable; not equivalent to revoked.
- **Ожидает подтверждения** — authenticated invitation/proof is pending an explicit owning-Core decision.
- **Отозвано** — trust/credential epoch was explicitly revoked; reconnect requires a new authorized enrollment.

### 3.2 Start pairing

The owner selects **Подключить устройство** (**FUTURE / NOT IMPLEMENTED**) and sees:
- Target role: Core peer device vs Windows Agent. These are separate enrollment types and credential models.
- Hub identity and the owner Core identity expected to authorize the relationship.
- Requested capabilities/scopes in plain language.
- A clear warning that pairing does not transfer project ownership or grant unrestricted filesystem/shell access.

The user may cancel before any trust is created. Cancellation must leave no paired device, session credential or granted scope.

### 3.3 Invitation and one-time proof

The invitation screen and its QR/manual-code generation are **FUTURE / NOT IMPLEMENTED**; they may display a QR code or manually entered code only if the authoritative protocol supplies a short-lived, single-use bootstrap proof.

Required UI properties:
- Explicit expiry countdown derived from the server-provided expiry.
- A visible role label (Core peer or Agent).
- A clear **Отменить приглашение** action.
- No reusable bearer credential, private key, API key or long-lived secret in the QR payload.
- No secret in logs, analytics, diagnostics or persistent history.
- Treat QR/manual proof as a short-lived, single-use secret: show it only while the invitation is pending, hide it immediately after redemption/cancellation/expiry, and never restore it from history.
- Apply platform capture protection while proof is visible (`FLAG_SECURE` on Android and the supported Windows display-capture exclusion where available). These are defense-in-depth only, not a guarantee against external cameras or privileged capture; recipient binding, one-time redemption and expiry remain mandatory.

If the current contract cannot prove one-time use, expiry or recipient binding, the UI must show **Недоступно: безопасное приглашение не подтверждено**, not a fake QR or placeholder credential.

### 3.4 Identity and SAS comparison

Before approval, both devices display the same short authentication string (SAS) derived from the negotiated handshake transcript and bound to the invitation and peer identities. A static identity fingerprint may be shown as supplementary device identification only; it is not an equivalent SAS and must never replace the transcript-derived comparison.

The owner must compare both devices out-of-band (**FUTURE / NOT IMPLEMENTED** until transcript-derived SAS is supplied by the accepted handshake contract):
- **Совпадает** continues to the approval summary only after the owner confirms the transcript-derived SAS matches on both trusted channels.
- **Не совпадает** aborts and invalidates the invitation.
- **Не могу проверить** cancels without establishing trust.

Never auto-approve because device names match. Never accept a caller-supplied public key as a trust anchor without resolving it from the authenticated enrollment/trust registry.

### 3.5 Scope and owner approval

The approval summary and its **Разрешить / Отклонить** actions are **FUTURE / NOT IMPLEMENTED** until the role-specific owner-authority contract is implemented and accepted. The summary displays:
- Peer identity and role.
- Authenticated Hub identity.
- Requested scopes and the reason each is needed.
- Data classes that may be accessed.
- Expiry / key epoch where available.
- Explicit **Разрешить** and **Отклонить** actions.

Default is deny. Empty or unknown scope sets do not become broad access. A Hub Agent enrollment is not a Core peer enrollment and must not inherit Core project/conversation/provider grants.

Approval authority and terminal acknowledgement are role-specific: Core-peer enrollment requires an explicit decision and acknowledgement from the authenticated owning Core; Windows Agent enrollment requires the owner's explicit decision and authenticated terminal acknowledgement from the Desktop Hub's Agent-enrollment authority/local Agent store. The transport host must never approve a Core peer on behalf of its owning Core, and the Agent flow must not wait for or claim a Core approval that did not occur. If the authority is unavailable or its acknowledgement is lost, keep the operation pending/`OUTCOME_UNKNOWN` and reconcile the same operation identity; never silently approve or report denial.

### 3.6 Paired-device inventory

Each entry shows:
- Display name (informational only).
- Stable authenticated peer identity and role.
- Hub/owner Core identity association.
- Granted scopes, key epoch and enrollment date when supplied by the contract.
- Last authenticated contact.
- Current state: connected, offline, pending approval, revoked or error.

Empty state: when no paired devices exist, show **Нет подключённых устройств** with the next action **Подключить устройство**. Creating an invitation remains an explicit owner action; the empty state must not auto-create or expose a reusable proof.

Actions (all **FUTURE / NOT IMPLEMENTED** until the role-specific contract is implemented and accepted):
- **Подробнее**
- **Отозвать** (**FUTURE / NOT IMPLEMENTED**) — requires an authenticated acknowledgement from the authority that owns this enrollment type.
- **Обновить ключ** — only if the current role-specific protocol explicitly supports owner-approved rotation.

No device is marked connected solely because its process is running.

### 3.7 Revoke and rotate

Revocation requires explicit owner confirmation that names the selected peer and the effect:
- Stop future authenticated operations for the revoked peer.
- Invalidate the relevant credential/key epoch at the owning authority.
- Preserve an audit event without exposing secrets.
- Distinguish successful revocation from unknown outcome.

If the revoke response is lost, show **Результат отзыва неизвестен** and reconcile against the owning authority. Do not claim revoked and do not silently issue a replacement credential.

Rotation is a separate owner-approved operation. The UI must show old/new epoch transition only if supported by the protocol. A failed or ambiguous rotation must not delete the only valid recovery credential or create two active identities.

### 3.8 Reconnect and recovery

Reconnect/recovery actions are **FUTURE / NOT IMPLEMENTED** until the role-specific Hub/Core contract is implemented and accepted. On reconnect:
1. Authenticate the Hub endpoint using the configured trust anchor.
2. Revalidate peer identity and current key epoch.
3. Ask the owning Core to confirm current owner generation and grants.
4. Reconcile pending enrollment/revocation operations by stable operation identity.
5. Display the resulting authenticated state.

A previously paired but unreachable device is **Нет связи**, not **Отозвано**. A changed certificate/fingerprint, owner generation or revoked key epoch fails closed and requires explicit recovery/re-enrollment.

Approval and cancellation for one invitation are serialized by the authority that owns that enrollment type. Exactly one terminal decision may commit. If approval wins, a later cancellation returns the committed approval result; if cancellation wins, a later approval is rejected and cannot create a grant. If the response is lost, show `OUTCOME_UNKNOWN` and reconcile the same operation identity before offering another action. The UI must never display both approval success and cancellation success.

## 4. State model

| State | Meaning | Allowed next actions |
|---|---|---|
| NOT_CONNECTED | No authenticated pairing session | Start pairing, view diagnostics |
| INVITATION_PENDING | One-time invitation created but not redeemed | Cancel, wait, expire |
| PROOF_REQUIRED | Peer presented proof; owner comparison required | Match, mismatch/abort, cancel |
| OWNER_APPROVAL_PENDING | Trust request awaits owning-Core decision | Approve, deny, cancel |
| PAIRED_OFFLINE | Trust exists; peer not currently reachable | Reconnect, inspect, revoke |
| PAIRED_CONNECTED | Authenticated peer is reachable and grants are current | Inspect, revoke, supported rotation |
| REVOKED | Owning authority confirms revocation | Start a new invitation |
| EXPIRED | Invitation expired before approval | Start a new invitation |
| CANCELLED | Owner explicitly cancelled the invitation before enrollment | Start a new invitation |
| DENIED | Owner explicitly denied the displayed identity or scopes | Start a new invitation only after a new owner decision |
| REPLAY_REJECTED | Nonce/proof was reused by a different identity or terminal attempt | Investigate; issue a fresh invitation only after owner review |
| APPROVAL_CONFLICT_REJECTED | Concurrent owner decisions supplied conflicting identity/scope payloads | Inspect the one committed result; do not create a second grant |
| ENROLLMENT_BLOCKED | Trusted Hub descriptor or trust source is unavailable | Restore the trust source; never fall back to an arbitrary LAN endpoint |
| PROOF_REJECTED | Pairing proof/fingerprint does not match | Cancel the attempt; require a fresh invitation and proof |
| INVITATION_LOCKED | Proof attempt limit was reached | Owner must cancel and issue a new invitation/nonce |
| REVOKED_REJECTED | A previously revoked identity attempted to reconnect | Reject the old identity; require fresh enrollment and owner consent |
| ERROR | Explicit failure with known outcome not covered by a more specific state | Retry only the failed safe step |
| OUTCOME_UNKNOWN | Request may have been applied but acknowledgement is missing | Reconcile; never blindly replay |

### Windows Agent enrollment-state crosswalk

The Windows Agent UX (#872 / W09) is more granular than this shared Bridge surface. Preserve its exact terminal reason in the operation/device record; do not collapse the following states into generic `ERROR`:

| Windows Agent detail state | Shared Bridge state | Required invariant |
|---|---|---|
| `INVITATION_ISSUED` / `WAITING_FOR_AGENT` | `INVITATION_PENDING` | No worker, lease or grant exists yet |
| `AWAITING_AGENT_PROOF` | `PROOF_REQUIRED` | Proof is bound to the same invitation nonce and authenticated identity |
| `AWAITING_OWNER_REVIEW` / `APPROVAL_IN_PROGRESS` | `OWNER_APPROVAL_PENDING` | Consent is scoped and serialized by the owning Core |
| `ENROLLED` (ticket redeemed, owner approval not yet confirmed) | `OWNER_APPROVAL_PENDING` | Pairing-ticket redemption alone does not grant capabilities or mark the Agent as paired. Move to `PAIRED_CONNECTED` / `PAIRED_OFFLINE` only after authenticated Desktop Hub owner-approval acknowledgement, then derive reachability from authenticated heartbeat |
| `ALREADY_ENROLLED` | Existing paired state | Return/open the existing device record; never create a second worker or lease |
| `DENIED` | `DENIED` | No grant is created or inherited |
| `INVITATION_EXPIRED` | `EXPIRED` | Old nonce is terminal; a new invitation is required |
| `CANCELLED` | `CANCELLED` | Cancellation is distinct from expiry and technical failure |
| `REPLAY_REJECTED` | `REPLAY_REJECTED` | Reused proof cannot create a grant, worker or lease |
| `APPROVAL_CONFLICT_REJECTED` | `APPROVAL_CONFLICT_REJECTED` | One authoritative decision wins; conflicting payloads are rejected |
| `TRUST_SOURCE_UNAVAILABLE` / `ENROLLMENT_BLOCKED` | `ENROLLMENT_BLOCKED` | No arbitrary LAN fallback and no consent prompt for an untrusted endpoint |
| `PROOF_REJECTED` | `PROOF_REJECTED` | Mismatch grants no access and is not automatically retried |
| `INVITATION_LOCKED` | `INVITATION_LOCKED` | Lockout requires owner cancellation and a fresh nonce |
| `REVOKE_RECONCILIATION` | `OUTCOME_UNKNOWN` | Reconcile the same operation identity; do not claim revocation before authority acknowledgement |
| `REVOKED` | `REVOKED` | Old credentials/leases remain invalid |
| `REVOKED_REJECTED` | `REVOKED_REJECTED` | Old identity cannot reconnect; fresh owner-approved enrollment only |

The Bridge UI may group presentation, but it must retain the exact Agent state, reason code and operation identity in diagnostics and audit. Only an authenticated owning-Core response can move an operation into a terminal success/revocation state.

## 5. Error and cancellation copy

- **Отпечатки не совпали.** Подключение отменено. Проверьте устройство и создайте новое приглашение.
- **Приглашение истекло.** Старый код больше не принимается. Создайте новое приглашение.
- **Ожидает подтверждения владельца.** Результат ещё не подтверждён доверенной стороной; не повторяйте действие автоматически.
- **Доступ отклонён владельцем.** Устройство не получило доступ. Это сообщение показывается только после явного подтверждения отказа от authority, владеющей данным типом подключения.
- **Результат операции неизвестен.** Не повторяйте действие автоматически. Сначала обновите состояние с доверенной стороны.
- **Сертификат или ключ изменился.** Подключение остановлено. Требуется проверка владельца.
- **Устройство отозвано.** Старые полномочия больше не действуют.

For endpoint rejections, display only the generic `PAIRING_REJECTED` state/message supported by the current endpoint contract for denied, expired, replayed and already-enrolled cases. Do not infer or persist an exact Agent rejection reason from an HTTP status, missing field or client-side guess. Preserve a more specific reason/operation identity only when it is returned by an authenticated, privacy-safe owner-authority source; otherwise retain the generic rejection in UI, diagnostics and audit. Richer reason-specific copy remains `FUTURE` until that source is implemented and accepted.

## 6. Accessibility and responsive behavior

- All actions have visible labels; icons are supplementary.
- Focus order follows the security sequence: identity → fingerprint → scopes → approval.
- Screen readers announce peer role, fingerprint comparison result, expiry and state transitions without reading secret payloads.
- Error states remain visible and are not communicated by color alone.
- Keyboard-only operation supports compare, approve, deny and cancel.
- On narrow Android screens, use a single-column stepper; on Desktop, keep peer identity and requested scopes visible together.
- High-contrast and large-text modes must not truncate fingerprints or requested scopes.

## 7. Acceptance checklist

- [ ] Core peer and Windows Agent enrollment are visibly distinct.
- [ ] No trust is inferred from device name, IP address or process state.
- [ ] One-time proof is shown only when expiry, single use and recipient binding are supplied by the protocol.
- [ ] SAS/fingerprint mismatch aborts pairing.
- [ ] Requested scopes are explicit and default-deny.
- [ ] Owner approval is performed by the authenticated owning Core.
- [ ] Connected, offline, pending, revoked, expired and unknown-outcome states are distinct.
- [ ] Lost acknowledgements are reconciled, not blindly retried.
- [ ] Reusable secrets never appear in logs, diagnostics, screenshots or persistent UI.
- [ ] iOS/Windows route and response mismatch in #392 is explicitly tracked; no end-to-end iOS pairing claim is made.
- [ ] Independent review and explicit owner design acceptance are recorded.

## 8. Non-claims and unresolved decisions

This specification treats Windows Desktop Hub as the authoritative HTTPS/TLS transport host; Android and iOS are clients. Android must not be introduced as a second HTTPS host. The existing `POST /bridge/v1/pair` route is Windows Agent ticket redemption and must not be reused for Core-peer enrollment.

The following remain unresolved and are marked FUTURE / NOT IMPLEMENTED:
- A committed, versioned Core-peer route and canonical request/response DTOs on Windows Hub.
- The exact credential envelope and authenticated owner-approval/revocation contract for Core peers.
- A shared Android/iOS client contract and golden fixtures aligned with the Windows Hub implementation.
- Live LAN pairing, two-PC enrollment, physical-device revocation or restart acceptance.
- Any new TLS, cryptographic, permission or Core authority behavior.

Resolve these through #123 and the owning-Core/Bridge contract work before implementing UI behavior. The UX must not imply that the proposed peer flow is already supported end-to-end.
