# GLAFIRA Android — operational screens UX

**Status:** proposal; owner approval required  
**Work item:** GLAFIRA-DESIGN-ANDROID-OPS-W01 · **WBS:** 1.11.1.2.2.1.1  
**Tracker:** #712 · **Umbrella:** #672  
**Dependencies:** workspace/chat predecessor #711/#714; shared tokens #679 provisional; provider selector #680; pairing #677; Backup & Recovery #678.

## 1. Baseline and ownership

The current TaskQueueScreen exposes task type, action details and requested scopes, but does **not** expose both the exact task ID and action hash on the visible approval card. Those are proposed requirements below, not existing behavior. Adding a task creates a draft; it does not execute external actions, publications or payments without separate owner confirmation.

Settings currently mixes provider keys, primary model, project consultation grants, biometric entry, sound/voice, microphone education, Password Vault, project export/history, app version and GitHub integration. This proposal reorganizes UX only; it does not claim every item is available or functional in every build.

This package owns Projects, Tasks, Settings and permission education. Chat shell/workspace is #711/#714; model/provider selector is #680; shared tokens #679; pairing #677; backup/recovery #678. Remain stacked on #714 until its predecessor work is accepted; do not independently retarget.

## 2. Navigation and Projects

Destinations: Projects, Tasks, Settings; Chat and Assistants remain in the primary workspace. Use one scrollable column on compact phones; allow a two-pane layout on wide screens, never a permanent three-column layout on a 360dp device.

Project rows show name, available description/last-used context, selected marker and supported actions. The global header shows the current project. Selecting a project must not silently change provider/model or data-sharing grants.

Project overview order: identity/selection; related chats and task count only when real data exists; project consultation grants; export/history; destructive actions separately. History deletion removes chats/pins but leaves the project; never label it project deletion.

Project states: empty (create only if supported), loading (stable title + progress), selected (explicit context), error (safe retry only if idempotent), long name (wrap/truncate visually but expose full accessible name).

## 3. Task queue and approvals

The queue and its pending-approval section are always scoped to the selected project. Apply the project predicate in the data query **before sorting and pagination**, not after loading a global first page. Discard a stale response if the selected project changes while loading. Show project name in the header and approval detail.

Task rows show title, concise status, priority and known reason/result. Keep raw IDs, hashes and diagnostics in details. Add-task fields: required title, required multiline instruction and explicit priority; actions Add/Cancel. State before save: “Задача сохраняется как черновое поручение. Внешние действия, публикации и платежи не выполняются без отдельного подтверждения владельца.”

Approval detail is a high-attention screen showing exact task ID, project, action/tool type and details, every requested scope, exact action hash, expiry, and separate Confirm/Reject actions. Task ID and hash must be visible and copyable. Changed task, hash, owner generation or expired approval invalidates confirmation; disable it and require a fresh request. Never collapse scopes into a generic Allow action. Biometric wording must match actual runtime behavior.

### Persisted states and actions

| State / condition | User-facing behavior |
|---|---|
| QUEUED | “В очереди”; no approval action unless a matching pending approval exists |
| WAITING_FOR_NETWORK | “Ожидает подключения”; retry only if known not sent |
| RETRY_SCHEDULED | “Повтор запланирован”; show next attempt only when supplied by scheduler |
| WAITING_FOR_OWNER + matching pending approval | “Требуется подтверждение”; open that exact, unexpired approval |
| WAITING_FOR_OWNER without approval | Show reason-specific Dry Run / restore review or reconciliation; never route blindly to approval |
| CORE_EXECUTION_OUTCOME_UNKNOWN | “Требуется сверка”; no generic retry or duplicate execution |
| RUNNING | Show confirmed execution only; no invented progress |
| COMPLETED / FAILED | Success only after confirmed terminal result; otherwise show known failure and safe action |
| CANCELLED / REJECTED | Distinguish cancellation from owner rejection; neither is a technical failure |
| OFFLINE / stale | Show connectivity and data freshness separately |

WAITING_FOR_OWNER is an umbrella state, not proof an approval exists. Resolve its reason and join to a pending-approval record before showing confirmation. Dry-run review, restore review and unknown outcome have distinct details/actions. Expired, missing or hash-mismatched approvals cannot be confirmed.

## 4. Settings grouping

| Section | Contents and guardrails |
|---|---|
| Аккаунт и безопасность | Owner identity, biometric entry, security status; retain Password Vault route; never expose secrets |
| Провайдеры ИИ | Masked key setup plus separate operational health |
| Главная модель | Primary coordinator, not an agent role |
| Консультации ИИ | Project-scoped providers allowed to receive context; show exact project/scope |
| Звук и голос | App sounds, notifications, spoken replies and voice input; separate OS microphone permission |
| Данные проекта | Export, copy history and delete history; exact project and consequence |
| Резервное копирование | Preserve explicit “Резервное копирование и восстановление” route to #678 |
| Устройства и интеграции | GitHub/device status only when confirmed; show access and revoke path |
| О приложении | Version/build; diagnostics must not expose secrets |

Provider configuration and health are separate. Health states: Not configured; Configured/not checked; Reachable; Authentication rejected; Rate limited (show Retry-After when supplied); Quota exhausted; Offline/unavailable; Unknown. Each observed health state includes its last-checked time and evidence source. Rate limits are rechecked no earlier than the supplied Retry-After; quota exhaustion is a last-observed provider state, not a permanent configuration state, and offers an explicit owner-triggered recheck. Credential replacement invalidates the previous health observation but does not imply Reachable until a real provider response confirms it. A saved key does not prove the provider can serve requests. Blank key input must not erase a saved key. Show save success only after secure storage confirms it. Do not silently switch providers on auth/quota failures without a separately approved policy.

Project consultation grants explicitly identify the current project, each provider and the data-sharing consequence. Changing a grant is an owner action; do not combine it with primary-model selection.

Voice input preference, Android microphone permission and spoken-response preference are three separate controls. If permission is denied, explain OS ownership and offer Android settings only when appropriate. No background recording; microphone use begins only after the owner's voice-input action.

## 5. Export, history and integration

Project export uses Android Storage Access Framework (user-selected Create Document/destination) or an approved share flow. An app-private path alone is not a user-retrievable export. Show destination, progress, completion/failure and Open/Share only when the returned URI supports it; allow destination selection/change and handle invalid persisted grants.

Copy history operates only on the selected project's chats/pins, never the globally most recently modified chat across projects. State project and item count. History deletion names the project and says chats/pins are deleted while the project remains; default confirmation to Cancel. Export, copy and delete are separate actions.

Keep Password Vault under Account & Security with its lock/availability state and existing authentication/recovery requirements. Keep Backup & Recovery reachable from Settings; project export and backup are separate operations. GitHub integration shows account/scopes only when confirmed, explains app identity and requested access, separates GitHub credentials from AI keys, and provides disconnect/revoke when supported.

## 6. Visual system — ICQ 2003 with restrained macOS gloss

- Use the shared semantic palette and component roles in `docs/design/DESIGN_TOKENS.md`; Android Compose must consume the matching `GlafiraDesignTokens` implementation rather than introducing one-off colors.
- Preserve the recognizable ICQ-era chat character: compact message rhythm, clear sender identity, friendly green accents and the five-petal green GLAFIRA flower as the brand mark. Use the approved vector asset when available; do not substitute a flower emoji or invent a different mark.
- Add restrained Apple/macOS-style polish only at component level: one soft surface gradient, a thin top-edge highlight, one subtle border and one elevation layer. The shared `Gloss` primitives define the light/dark endpoints; do not add full-screen glass, blur, stacked shadows or animated reflections.
- Keep task/approval screens calmer than the chat surface. High-attention approval details use clear hierarchy and visible scope/hash/expiry, not decorative gloss that competes with the decision.
- Light and dark themes preserve the same semantic roles and status meanings. Green is not a universal success indicator: use the documented neutral/warning/danger/information colors with text and icons, and never rely on color alone.
- The visual layer must not alter security semantics, project scoping, consent, provider health or destructive-action confirmation.

## 7. Responsive, accessibility and handoff

- 360–599dp: one column; 600–839dp: one column + optional rail; 840dp+: section list/detail pane.
- Forms scroll with IME; focused field and submit/cancel remain visible. Long dialogs become full-height/sheets. Long Russian labels wrap.
- Controls have visible/accessibility labels, role, state and action; Android targets ≥48dp; TalkBack announces project and task state; focus is visible; text scaling must not clip scopes, expiry or destructive consequences.
- Error/waiting/quota/recovery use text + icon + semantic tone. Contrast values remain provisional pending #679 owner approval and measurement.

Owner decisions: direct Projects/Tasks destinations (recommend yes); phone section anchors vs wide list/detail (recommend anchors/list-detail); approval full screen for multi-scope/high-impact; retain current 0–10 priority until owner changes semantics; show project label only in project-scoped sections.

Handoff: [ ] owner approves navigation; [ ] project filter precedes pagination; [ ] reason-resolved WAITING_FOR_OWNER; [ ] approval ID/hash/scopes/expiry; [ ] distinct queued/network/retry/cancelled/unknown states; [ ] vault and backup routes retained; [ ] selected-project copy and SAF export; [ ] provider health separated from key setup; [ ] voice preference separated from microphone permission; [ ] 360dp/IME/large text/TalkBack/landscape acceptance.

**Non-claims:** this proposal changes no Core queue semantics, approvals, biometric or microphone behavior, provider storage/dispatch, export/deletion implementation, GitHub access or backup behavior. Functional/security/device acceptance remains separate.
