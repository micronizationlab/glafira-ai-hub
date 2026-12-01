# GLAFIRA Android — operational screens UX

**Status:** proposal; owner approval required  
**Work item:** GLAFIRA-DESIGN-ANDROID-OPS-W01 · **WBS:** 1.11.1.2.2  
**Tracker:** #712 · **Umbrella:** #672  
**Dependencies:** shared tokens #679 remain provisional; model/provider selector detail #680 is separate.

## 1. Repository baseline and scope

Current TaskQueueScreen.kt shows task type, action details and requested scopes in approval detail, but its visible card does not expose the exact task ID and action hash. Treat those identifiers as required additions to the proposed approval detail, not as existing behavior. Adding a task creates a draft; it does not execute external actions, publications or payments without separate owner confirmation.

Current SettingsScreen.kt is a long mixed page containing provider API-key configuration, primary coordinator model, project-scoped peer consultation grants, biometric entry, sound/voice controls, microphone permission education, password vault, project export/delete/history, app version and GitHub integration. This document proposes a clearer information architecture; it does not assert every item is available or functional in every build.

This package owns detailed UX for Projects, Tasks, Settings and permission education. Chat shell/workspace predecessor #711/#714 remains a sequencing dependency; model/provider selection is #680; shared tokens #679 remain provisional; pairing is #677; Backup & Recovery route is owned by #678 and must remain accessible.

## 2. Navigation and page grouping

Suggested entry points:
- Projects — project list and selected project overview.
- Tasks — project-scoped task queue and owner approvals.
- Settings — grouped configuration and data controls.
- Chat and Assistants remain in the primary workspace defined by #711.

On compact screens, each destination is a single scrollable column with clear section headers. On wider layouts, project list/detail or settings navigation may become a two-pane layout. Do not add a permanent three-column layout to a 360dp phone.

## 3. Projects

### Project list

Each project row contains:
- Project name as the primary label.
- Short description or last-used context only when available.
- A selected marker for the current project.
- A secondary action menu for supported project actions.

The current project is visible in the global workspace header. Opening a project does not silently change a conversation's model/provider or grant new data-sharing permissions.

### Project overview

Suggested section order:
1. Project identity and current selection.
2. Related chats and task count, only when backed by real data.
3. Project-specific AI consultation grants summary.
4. Export/history actions.
5. Destructive actions in a separate danger section.

Project deletion/history deletion must be visually and semantically distinct. The current settings copy says deleting project history removes chats and pins but leaves the project. Keep this consequence explicit and do not label it as project deletion.

### Project states

| State | UX |
|---|---|
| No projects | Explain the empty state; show create action only if supported |
| Loading | Stable page title and progress indicator |
| Selected | Explicit selected label; project context visible |
| Error | Explain load failure; safe retry only if operation is idempotent |
| Long name | Wrap or truncate visually; expose full accessible name |

## 4. Task queue and owner approvals

### Queue hierarchy

1. Header: “Очередь задач” and current project.
2. Pending owner approvals section, if any.
3. Project task list.
4. Add-task action.
5. Empty state when no tasks exist.

Apply the selected-project predicate in the data query before sorting and pagination, not after loading a global page. The selected project name remains visible in the header and approval detail. Pending approvals are also filtered by project; a task from another project must never leak into this queue. If the selected project changes while loading, discard the stale result and request the new project page.

### Task row

Show task title, concise status, priority and reason/result metadata where available. Keep raw IDs, hashes and diagnostic payloads out of the primary row; place them in a details view. Approval detail must expose the exact task ID and action hash, with a copy affordance for each, so the owner can verify what is being approved. Do not invent progress percentages or completion timestamps.

### Add task flow

Fields:
- Название — required, persistent label.
- Что нужно сделать — required, multiline.
- Приоритет — explicit numeric/labelled control with current value.
- Actions: “Добавить” and “Отмена”.

Before submission, state plainly: “Задача сохраняется как черновое поручение. Внешние действия, публикации и платежи не выполняются без отдельного подтверждения владельца.” Do not imply that creating a queue item executes it.

### Owner approval detail

Approval is a separate, high-attention review surface. It must show the exact task ID, project, action type/details, every requested scope, exact action hash, expiry time and separate “Подтвердить” / “Отклонить” actions. The ID and hash must be visible and copyable; they are not currently both exposed by the baseline card. Never compress scopes behind a generic allow label. A changed task, action hash, owner generation or expired approval invalidates the old confirmation; hide/disable confirmation and explain that a fresh request is required. Biometric wording must match the actual runtime prompt.

### Queue states

| State | Visible wording / behavior |
|---|---|
| Empty | “Очередь пока пуста” with add-task action |
| QUEUED | “В очереди”; no approval action unless a matching pending-approval record exists |
| WAITING_FOR_NETWORK | “Ожидает подключения”; offer retry only when the operation is known not to have been sent |
| RETRY_SCHEDULED | “Повтор запланирован”; show next attempt only when the scheduler supplies it |
| WAITING_FOR_OWNER + pending approval | “Требуется подтверждение”; open the matching, unexpired approval by ID |
| WAITING_FOR_OWNER without approval | “Ожидает решения владельца”; show the reason-specific Dry Run / restore review, or reconciliation action; never route blindly to approval detail |
| CORE_EXECUTION_OUTCOME_UNKNOWN | “Требуется сверка”; no generic retry or duplicate execution |
| RUNNING | Show confirmed execution state only; no invented percentage |
| COMPLETED / FAILED | Show success only for confirmed completion; otherwise show known failure and safe next action |
| CANCELLED / REJECTED | Show cancellation or owner rejection distinctly; neither is a technical failure |
| OFFLINE / stale data | Label connectivity and data freshness separately |

**Critical distinction:** WAITING_FOR_OWNER is an umbrella state, not proof that an approval exists. Resolve the reason and join to a pending-approval record before showing approval actions. Dry-run review, restore review and unknown execution outcome use their own details/actions. CORE_EXECUTION_OUTCOME_UNKNOWN always requires reconciliation; never offer generic retry. Expired, missing or hash-mismatched approvals cannot be confirmed.

## 5. Settings information architecture

Replace the current long mixed page with grouped sections. Keep one page with anchored sections on compact screens or a navigation list + detail pane on wider screens.

### Proposed sections

| Section | Contains | UX guardrail |
|---|---|---|
| Аккаунт и безопасность | Owner identity, biometric entry, security status | Never display secrets |
| Провайдеры ИИ | Provider key setup and live health | Mask keys; show configured separately from reachable, authenticated, rate-limited, quota-exhausted and unavailable |
| Главная модель | Primary coordinator selection | Explain that this is the coordinator model, not an agent role |
| Консультации ИИ | Project-scoped providers allowed to receive context | Show current project and exact sharing scope |
| Звук и голос | App sounds, chat notifications, spoken replies, voice input | Separate microphone permission from voice preference |
| Данные проекта | Export, copy history, delete history | State exact scope and irreversible consequence |
| Устройства и интеграции | GitHub connection and device links where supported | Show requested access and revoke path |
| О приложении | Version and build information | Diagnostics must not expose secrets |

### Provider key entry and health

Show configuration and operational health as separate facts: Not configured, Configured / not checked, Reachable, Authentication rejected, Rate limited (with Retry-After when supplied), Quota exhausted, Offline/unavailable, and Unknown. A saved key is not proof that a request can be served. Never echo a stored key; blank input must not erase it. Distinguish saved, rejected and not attempted, and show success only after secure storage confirms the write. Do not automatically switch providers on quota/authentication failure unless a separately approved policy permits it.

### Project-scoped consultation grants

This setting controls which providers may receive project context. Present the current project name prominently, then list each provider with a clear enabled/disabled state and concise data-sharing explanation. Changing the grant is an explicit owner action. Do not combine this with the primary model selector.

### Voice and microphone

Separate three concepts:
1. Voice input preference.
2. Android microphone permission state.
3. Spoken assistant response preference.

If permission is denied, explain that the operating system controls access and provide an “Открыть настройки Android” route only when appropriate. Do not imply that toggling voice preference itself grants OS permission. Never suggest background recording; current settings copy states microphone use begins only after the user's voice-input action.

### Export, history and backup actions

Project export must use the Android Storage Access Framework (user-selected Create Document / document destination) or an explicitly approved share flow; an app-private file path alone is not a user-retrievable export. Show the chosen destination, progress, completion/failure and a working “Открыть / Поделиться” action only when the returned URI supports it. If an existing destination is retained, provide a way to select or change it and verify that its persisted grant remains valid.

Copy history must operate only on the selected project's chats and pins; never select the globally most recently modified chat across projects. State the project and item count before copying. History deletion must name the exact project and state that chats/pins are deleted while the project remains; confirmation defaults to cancel.

Keep the existing Backup & Recovery flow reachable from Settings through an explicit “Резервное копирование и восстановление” entry. Do not replace or hide its route when settings are regrouped. Backup export and project export are separate operations with separate destinations and consequences.

### Password vault

Keep the existing Password Vault reachable under “Аккаунт и безопасность” (or a clearly named “Хранилище паролей” subsection). Show its lock/availability state and entry route without exposing secrets or implying that ordinary provider-key settings are the vault. Preserve its existing authentication and recovery requirements.

### GitHub integration

Display connection state, connected account and requested repository access only when confirmed by the integration. The confirmation page must tell the owner to verify the application name and requested scopes. Keep GitHub token handling separate from AI provider keys. Provide a clear disconnect/revoke path if supported.

## 6. Responsive and keyboard behavior

- 360–599dp: one column; sticky section title only where it does not consume too much vertical space.
- 600–839dp: one content column with optional navigation rail.
- 840dp+: settings section list and detail pane; queue can show task list and selected task detail.
- Forms scroll as a whole when the keyboard opens; focused field remains visible.
- Primary submit/cancel actions must not be hidden behind the IME. If pinned action bars are used, ensure they do not cover the last field.
- Dialogs on small screens should become full-height or bottom-sheet forms when content is long.
- Long Russian labels and provider names wrap without horizontal scrolling.

## 7. Accessibility and status language

- Every control has a visible label or accessible name, role, state and action.
- Android touch targets are at least 48×48dp.
- Approval scope lists are read in logical order; confirm/reject actions have distinct accessible labels.
- Error, waiting, quota and recovery states use text + icon + semantic tone.
- Focus is visible; TalkBack announces current project and task status.
- Text scaling must not clip approval details, permission explanations or destructive consequences.
- Exact contrast values remain subject to #679 owner approval and measurement on actual component surfaces.

## 8. Owner decisions

1. Should Projects and Tasks be direct bottom-navigation destinations? Recommendation: yes, both are frequent owner workflows.
2. Should Settings use section anchors or a nested category list? Recommendation: section anchors on phone; list/detail on wide screens.
3. Should approval detail be a bottom sheet or full screen? Recommendation: full screen for multi-scope/high-impact approvals; sheet only for short, low-risk details.
4. Should task priority use a numeric 0–10 control or named levels? Existing UI exposes 0–10; retain it until owner changes the product semantics.
5. Should the current project label appear in every settings section? Recommendation: show it in all project-scoped consultation/data sections, not unrelated account sections.

## 9. Implementation handoff checklist

- [ ] Owner approves navigation and section grouping.
- [ ] Queue filters by project before pagination and never leaks another project's tasks.
- [ ] WAITING_FOR_OWNER is reason-resolved; only a matching, unexpired approval opens confirmation.
- [ ] Approval detail exposes task ID, action hash, project, scopes and expiry; confirmation re-reads the authoritative approval record immediately before submission.
- [ ] Negative test: `CORE_EXECUTION_OUTCOME_UNKNOWN` persisted as WAITING_FOR_OWNER with no pending approval opens reconciliation, never approval details, and exposes no generic retry.
- [ ] Negative test: a missing, expired, owner-generation-mismatched or action-hash-mismatched approval cannot be confirmed, including after the detail screen has remained open past expiry.
- [ ] Negative test: project B tasks outside the global first page remain visible when project B is selected; project A tasks never appear in project B's queue or copied history.
- [ ] WAITING_FOR_NETWORK permits retry only when the durable dispatch record proves the operation was not sent; UNKNOWN must reconcile instead.
- [ ] QUEUED, WAITING_FOR_NETWORK, RETRY_SCHEDULED, CANCELLED and unknown-outcome states have distinct wording/actions.
- [ ] Password Vault and Backup & Recovery retain explicit Settings routes.
- [ ] Copy history is selected-project-only; export uses a user-accessible SAF destination and handles cancelled/revoked URI grants.
- [ ] Provider configuration and provider health are separate; quota/auth/network states are actionable without automatic fallback.
- [ ] Voice preference and Android microphone permission are separate.
- [ ] Verify 360dp, keyboard, large text, TalkBack and landscape; this proposal is not functional proof.

**Non-claims:** no queue semantics, approvals, biometric flow, microphone permission, provider storage, export, deletion, GitHub access or settings behavior is changed by this document.
