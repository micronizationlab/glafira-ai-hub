# GLAFIRA Windows Desktop / Hub Workspace UX

**Work Item:** `GLAFIRA-S000-W03`  
**WBS:** `1.11.1.1.6.1.1`  
**Tracker:** #674 / umbrella #672  
**Exact Main pin:** `70879b2e5063e44930152b2c1ebb4d91553b4c7`  
**Owner authorization:** one-time WBS/path activation, 2026-12-01  
**Status:** design specification; independent review and owner acceptance pending

## 1. Product and authority model

Windows Desktop is GLAFIRA's primary desktop workspace and the Windows Hub transport/fleet host. It is not a second policy Core.

- The authenticated owning Core remains authoritative for projects, conversations, provider grants, credentials, owner approvals, canonical task state and result acceptance.
- The Windows Hub may own Hub-local transport state: authenticated Agent connections, heartbeats, capabilities, leases and delivery acknowledgements, subject to the existing contracts.
- A Hub-local status must never be presented as proof that Core accepted a result or changed canonical task state.
- The desktop UI must distinguish **transport received**, **Core accepted**, **result committed**, and **owner approved**.

The specification is grounded in #123 and related Core/Bridge issues. Any capability not present in the current contract is marked FUTURE / NOT IMPLEMENTED.

## 2. Visual and interaction direction

- Identity: ICQ 2003-inspired compact workspace, including the mandatory ICQ flower as the application identity mark.
- Finish: restrained Apple/macOS polish—clean surfaces, subtle depth, consistent spacing and legible typography. Do not imitate Windows XP/MS-DOS styling.
- Layout: persistent left navigation, central work area, optional right contextual inspector.
- Density: desktop-efficient, but never hide security state, owner approval or unknown outcomes in tooltips alone.
- Accessibility: keyboard-first navigation, visible focus, screen-reader names, high contrast, scalable text and reduced-motion support.
- Shared visual tokens #679 remain pending. Color, typography and component dimensions in this proposal are provisional, not final design-token values.

## 3. Global shell and navigation

### 3.1 Main window

**Regions**
1. Title bar: GLAFIRA flower, workspace/project title, window controls.
2. Left navigation: Chats, Projects, Tasks, AI Providers, Hub & Devices, Activity, Settings.
3. Main workspace: selected route.
4. Optional inspector: selected task, provider, device or project details.
5. Bottom status strip: Core connectivity, Hub connectivity and synchronization state shown independently.

**Rules**
- Collapsed navigation preserves text labels on hover/focus and exposes accessible names.
- The status strip never collapses Core and Hub into one generic green dot.
- No screen may imply that a Hub connection means the owning Core is reachable.
- Switching project/workspace does not silently change provider grants or execution mode.

### 3.2 Status semantics

| Status | Meaning | Presentation rule |
|---|---|---|
| Connected | Authenticated endpoint is reachable and trust is current | Green only after authenticated health evidence |
| Disconnected | No current connection | Neutral/gray |
| Offline | Previously known endpoint is currently unreachable | Neutral/gray; not revoked |
| Pending approval | Owner/Core decision has not completed | Amber/attention; no capability implied |
| Degraded | Partial service or dependency unavailable | Warning with exact affected subsystem |
| Error | Explicit failure | Red with reason and safe next action |
| Unknown outcome | Request may have been applied but acknowledgement is missing | Warning; never present as success or offer blind retry |
| Revoked | Owning authority confirmed revocation | Red/blocked; old credential cannot reconnect |

## 4. Screen inventory

### 4.1 Home / Workspace overview

**Purpose:** show the current work context without implying background execution that has not been evidenced.

**Components**
- Current project and recent conversations.
- Tasks grouped by state: queued, running, waiting for owner, result ready, completed, failed, unknown.
- Core and Hub connection cards, independently.
- Recent activity with source and timestamp.

**Actions**
- Open project/chat/task.
- Create a task only through the existing Core task API and its current approval boundary.
- Open connection diagnostics.

**States**
- Empty workspace: explain how to create/select a project.
- Core unavailable: read-only/local content may be shown only where already available; no new remote task is dispatched.
- Hub unavailable: local Core work may continue only when existing execution policy permits; show Agent fleet as unavailable.
- Unknown synchronization: show last confirmed state and reconciliation action; never invent a completion state.

### 4.2 Chat workspace

**Layout**
- Conversation list and project context on the left.
- Message timeline and composer in the center.
- Context inspector on the right: project, task links, selected provider and data-sharing scope.

**Message/task distinction**
- A submitted message is not itself proof of a completed task.
- Show queued, sent, provider responded, result committed and delivered states separately when the underlying contract exposes them.
- If an external request outcome is unknown, preserve it as unknown and do not automatically resend.
- Provider selection and data disclosure remain subject to current owner grants; no secret or vault data is shown in the context inspector.

**Composer states**
- Ready, sending, queued/offline, awaiting approval, failed-before-send, unknown-after-send, response available.
- Cancel is offered only while the underlying operation is safely cancellable.
- Retry is offered only when the operation contract proves it is safe or the owner explicitly confirms a supported retry.

### 4.3 Projects

**Project list**
- Name, last activity, local/remote availability and ownership status.
- Search and sort without exposing private conversation content in previews.

**Project detail**
- Overview, conversations, tasks, files/attachments, project-specific provider grants and history.
- Destructive actions require an explicit owner confirmation and show the exact scope.

**States**
- Loading, empty, available, stale/offline, access denied, deletion pending, deletion complete, unknown outcome.
- A deletion-pending project is not presented as active.
- No local Hub database becomes the canonical project store.

### 4.4 Task board and task inspector

**Task board**
- Columns or grouped list: Queued, Running, Waiting for approval, Waiting for dependency, Result ready, Completed, Failed, Unknown.
- Filters by project, agent/worker, provider, date and state.
- Each item shows canonical Core state separately from Hub transport state.

**Task inspector**
- Task identity and project.
- Owner Core identity/generation where available.
- Dependency/plan summary.
- Assigned worker and authenticated capability match.
- Lease/heartbeat and last confirmed contact.
- Progress with timestamp and source.
- Result receipt/ACK state.
- Approval requirement and audit trail.

**Safety rules**
- Hub lease expiry does not itself authorize unsafe replay.
- A received result is not shown as committed until Core confirms the canonical result commit.
- A stale owner generation is rejected; the UI shows a stale-worker/fencing explanation without exposing internal secrets.
- Unknown external effects remain quarantined for owner reconciliation.

### 4.5 Hub & Devices

**Hub overview**
- Hub service lifecycle and endpoint.
- Authenticated certificate/trust status.
- Hub-local scheduler health and last heartbeat.
- Core authority connection shown separately.

**Device list**
- Authenticated Agent identity, device label, last contact, capabilities, lease count and state.
- Connected/idle/running/paused/error/revoked states must be evidence-based.
- A running process alone does not mean a healthy authenticated worker.

**Device detail**
- Requested and granted capabilities.
- Resource ceilings and observed usage only where measurements exist.
- Current tasks and bounded progress.
- Pause/resume/revoke only where the existing contract supports the action and the owner has authority.
- Diagnostics redact credentials, tokens, private payloads and personal data.

**Multi-Agent states**
- No workers enrolled.
- Invitation pending.
- Pending owner approval.
- Connected and idle.
- Running bounded task.
- Paused/throttled.
- Disconnected/offline.
- Lease expired / reconciliation pending.
- Revoked.
- Hub restart recovery in progress.

Do not create a separate Agent application/window; the subordinate worker is represented inside the existing Hub workspace.

### 4.6 AI Providers

**Purpose:** show provider connection/availability and current owner grants, not to make silent provider choices.

**Provider row**
- Provider name and configured state.
- Connection status and last successful check.
- Model availability/quota only when verified.
- Free/paid tier disclosure and estimated request cost only with dated source data.
- Data-sharing classification and currently permitted context scope.

**Task-level choice**
- Default provider is visible.
- One-task override does not change the global default.
- Paid use requires pre-dispatch cost disclosure and owner permission.
- Fallback is explicit and owner-controlled; no automatic provider switch or paid fallback.

### 4.7 Activity and diagnostics

**Activity**
- Time, actor, task/device, event type, outcome and source.
- Distinguish Core events from Hub transport events.
- Redact secrets and avoid logging message payloads unless existing policy explicitly permits a bounded safe summary.

**Diagnostics**
- Core status, Hub status, worker status, storage and network status.
- Export preview lists included files/categories and redaction behavior.
- Unknown or unavailable measurements are shown as “not measured,” not zero.
- Copy/export actions require a visible confirmation and must not include credentials.

### 4.8 Settings

Groups:
- Account / owner identity.
- Core connection and recovery.
- Hub endpoint and trust.
- Devices and capabilities.
- AI providers and data-sharing grants.
- Notifications and sound.
- Appearance and accessibility.
- Diagnostics and export.

Permission education must distinguish application settings from OS permissions. Do not imply that enabling a UI toggle grants an OS permission or changes a provider grant.

## 5. Keyboard, focus and accessibility

- Navigation shortcuts are discoverable and do not conflict with text entry.
- Focus returns to the originating control after dialogs close.
- Destructive actions place focus on the dialog title and default to Cancel.
- Every icon-only control has an accessible name.
- Status is conveyed with text/icon plus color, never color alone.
- Tables/lists support keyboard navigation and announce row identity and state.
- Long-running task progress announces meaningful changes without flooding screen readers.
- Reduced-motion mode disables nonessential transitions.
- High-contrast mode preserves visible focus and state distinction.

## 6. Responsive desktop behavior

- Wide: left navigation + central workspace + right inspector.
- Medium: right inspector becomes a collapsible drawer.
- Narrow: single-column route with back navigation; security and owner-approval details remain visible in the primary flow.
- Window resize preserves the selected task and draft state.
- No critical action is accessible only through hover or tray menus.

## 7. Loading, empty, error and cancellation matrix

| Surface | Loading | Empty | Error / degraded | Cancellation |
|---|---|---|---|---|
| Workspace | Skeleton with Core/Hub status | No project or task guidance | Preserve last confirmed data with stale label | Navigation is always safe |
| Chat | Sending state with operation identity | New conversation guidance | Failed-before-send vs unknown-after-send | Only before irreversible dispatch |
| Projects | Project list loading | Create/select project | Access/deletion outcome shown explicitly | Confirm before destructive operation |
| Tasks | State-specific progress | No tasks / no workers | Lease/result/ACK failure shown separately | Only when current contract confirms safe cancellation |
| Hub | Service and trust check | No enrolled devices | Certificate, auth, offline or unknown state | Stop invitation/enrollment if not yet committed |
| Providers | Connection check | No configured provider | Quota/auth/network distinct | Stop before request dispatch |
| Diagnostics | Collecting redacted metadata | No diagnostics available | Partial export clearly marked | Cancel collection before packaging |

## 8. Implementation acceptance criteria

- Every screen maps to an existing Android/Core/Bridge/Windows contract or is explicitly FUTURE.
- Hub transport and Core authority are visibly separate.
- Task lifecycle distinguishes delivery, execution, result commit and acknowledgement.
- Unknown outcomes are never presented as success and never blindly retried.
- Owner approvals and provider grants remain Core-owned.
- Device identity/capabilities are authenticated, not trusted from UI labels.
- Secrets and personal payloads are excluded from diagnostics by default.
- ICQ flower and ICQ 2003 + restrained macOS visual direction are present.
- All interactive states include keyboard, focus, screen-reader and error behavior.
- No claim of live two-PC, multi-Agent or physical-device acceptance is made by this document.

## 9. Known implementation gaps and owner decisions

1. #123: complete Core-owned outbox/inbox, result/ACK, restart and multi-Agent reconciliation remain runtime acceptance work.
2. #123: Hub-local scheduling must not become a second policy Core.
3. #392: iOS pairing route/response and Windows Agent enrollment are not the same protocol; authoritative iOS pairing target and common contract remain unresolved.
4. Shared visual token values remain provisional pending #679 owner acceptance.
5. The exact owner-facing treatment of provider cost disclosure and paid-use confirmation must follow the existing grant/approval contract; no UI design can create permission.

## 10. Non-claims

This design does not implement Desktop runtime, Hub host, Bridge protocol, TLS, cryptography, database, provider integration, task scheduler, owner approval, physical-device pairing or two-PC acceptance. These remain separately tracked engineering deliverables.
