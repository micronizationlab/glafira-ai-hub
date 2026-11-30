# GLAFIRA hierarchical work breakdown and step-order standard

**Status:** mandatory project governance rule  
**Owner:** Валерий Корчагин  
**Coordinator:** GLAFIRA  
**Applies to:** every human contributor, AI assistant, coding agent, reviewer, helper and all eleven workstreams  
**Canonical execution control:** `docs/GLAFIRA_EXECUTION_CONTROL.md`  
**Canonical history:** `docs/GLAFIRA_EXECUTION_LEDGER.md`

## 1. Canonical hierarchy

The entire GLAFIRA program uses one permanent dotted-decimal hierarchy. The root is project **1 — GLAFIRA**. Every child is numbered by appending the next integer to its parent's identifier.

| Level | Meaning | Example |
|---|---|---|
| 1 | Main project | `1 GLAFIRA` |
| 1.1 | Subproject | `1.1 Core` |
| 1.1.1 | Chapter within that subproject | `1.1.1 Identity and ownership` |
| 1.1.1.1 | Section | `1.1.1.1 Owner identity` |
| 1.1.1.1.1 | Task | `1.1.1.1.1 Define owner identity contract` |
| 1.1.1.1.1.1 | Subtask | `1.1.1.1.1.1 Add persistence migration` |
| 1.1.1.1.1.1.1 | Executable step | `1.1.1.1.1.1.1 Add migration test` |

The same rule continues to any depth needed. Do not invent a second numbering style for chapters, tasks, subtasks or individual actions.

## 2. Root project and eleven permanent subprojects

The root is always `1 GLAFIRA`. Its first-level subprojects map to the eleven permanent workstreams:

- `1.1` Core and owner authority
- `1.2` Backup and Recovery
- `1.3` Desktop Bridge and device pairing
- `1.4` Windows Desktop and Hub
- `1.5` Android application
- `1.6` iOS application
- `1.7` CI/CD, security and release engineering
- `1.8` Windows Agent
- `1.9` Commercial Network and compute economics
- `1.10` Multi-model runtime and specialist roles
- `1.11` Helper intake, review and integration

A workstream may contain many chapters, sections, tasks, subtasks and steps. The workstream list is stable; owner-approved scope changes may add children but must not silently repurpose an existing identifier.

### Owner operational direction-number crosswalk

The owner's operational direction numbering is not identical to the WBS top-level numbering. Preserve both labels in all dispatch and status reports:

- Owner direction **10 — Multi-AI / specialists** maps to WBS `1.10`.
- Owner direction **11 — Token / GCU** maps to WBS `1.9`.
- WBS `1.11` is the cross-cutting helper-intake, review and integration function. It is not a substitute for owner direction 11 and does not remove the requirement to give Token/GCU its own work or DESIGN fallback.

Do not renumber stable WBS identifiers to make the labels look sequential. The coordinator must show the owner direction number and WBS ID side by side so that Multi-AI and Token/GCU cannot disappear behind the integration lane.

## 3. Identifier stability and compatibility

1. Every node receives one unique permanent ID when it is first approved.
2. Never renumber an existing node because of reordering, cancellation, changed priority or a new architecture.
3. A cancelled or replaced node remains in the register as `CANCELLED` or `SUPERSEDED`, with a reason and replacement ID if applicable. Its number is never reused.
4. A split creates new child IDs beneath the original parent; it does not erase the original history.
5. Existing Program 150 acceptance IDs (for example `S016`) remain valid legacy acceptance references. Map each one to one or more WBS IDs in the plan/ledger; do not silently renumber or pretend the two namespaces are identical.
6. Every issue, branch, PR, commit, test report and ledger entry must include its WBS ID(s), plus any legacy Program Step ID(s).

## 4. Mandatory step-by-step execution

Every participant MUST work in this order:

1. Read this standard, execution control, current plan, ledger, relevant contracts and the assigned issue.
2. Refresh current `main`, open PRs, branches, changed files and exact-head CI; search for existing work before creating anything.
3. Identify the exact WBS leaf step being assigned. If it does not exist, propose its parent path and obtain coordinator/owner registration before implementation.
4. Confirm predecessor steps and dependencies. A step cannot start until every required predecessor is `DONE` with evidence.
5. Reserve the leaf step in the ledger before editing: executor, files, branch, base SHA, dependencies, acceptance criteria and tests.
6. Implement only that step. Do not combine unrelated steps or expand scope without updating the WBS and receiving approval.
7. Run the specified tests, inspect all failures and correct the source or test defects. Do not stop a test suite at its first failure if the suite can safely complete and produce a full defect list.
8. Record exact evidence and status in the ledger. A step is `DONE` only after its acceptance criteria, review, required exact-head CI, merge and post-merge checks are satisfied.
9. Only then start the next sequential step. If blocked, mark `BLOCKED`, record the reason and stop dependent work; do not silently skip ahead.
10. Report the completed step ID, evidence, remaining blocker and next eligible step to the coordinator.

## 5. Sequencing and parallel work

- Default execution within a task is sequential: `step N` before `step N+1`.
- Parallel work is allowed only for explicitly independent sibling tasks whose dependency graph, files, APIs, schemas and resources do not overlap.
- The eleven workstreams are independent delivery/release lanes by default. A cross-lane dependency is valid only when a specific API, schema, protocol, migration or artifact is technically required by the consumer; administrative sequencing, a shared parent issue or a shared documentation file is not enough.
- Independent PRs start from current Main and target Main. Do not stack PRs on unmerged PR branches unless the changes are inseparable parts of one deliverable and the technical dependency is documented. Do not create parent-reservation/child-reservation chains for unrelated work.
- Each accepted lane slice is released independently as soon as its own review, CI, security and acceptance gates pass. Do not hold it for unrelated lanes or bundle unrelated changes into one release. Keep cross-lane indexes in a separate integrator-owned update so shared docs do not block product releases.
- A lane with no concrete dependency-ready implementation, validation/test, research, intake, review, merge or post-merge verification task at equal or higher owner priority is assigned a standalone GLAFIRA DESIGN work item in that cycle, including deferred Multi-AI and Token/GCU. Preserve the implementation lane's DEFERRED/BLOCKED status; design is a separate deliverable, not implementation acceptance.
- Every parallel item needs its own WBS leaf ID, owner, branch, file reservation and acceptance criteria.
- One logical behavior or shared file set has one active implementation owner. Reviewers may inspect but must not create competing implementations.
- The eleventh workstream must collect helper work, map it to WBS IDs, deduplicate it and reserve ownership before integration.
- No participant may bypass a predecessor, change the owner-approved priority, or merge its own work around the integration gates.

## 6. Required record for every executable step

Each leaf step must have:

- WBS ID and title;
- parent task and legacy Program Step mapping, if any;
- objective and explicit out-of-scope items;
- accountable executor and independent reviewer;
- predecessor IDs and dependency graph;
- allowed files and exclusive file ownership;
- branch, base SHA, PR and changed-file list;
- implementation procedure in numbered micro-steps;
- acceptance criteria and positive, negative, failure, concurrency and recovery tests as relevant;
- exact CI workflow/job/run IDs and log evidence;
- WBS execution status: `PROPOSED`, `READY`, `RESERVED`, `QUEUED_PRIORITY`, `IN_PROGRESS`, `BLOCKED`, `BLOCKED_DEPENDENCY`, `IN_REVIEW`, `MERGED`, `DONE`, `CANCELLED` or `SUPERSEDED`;
- merge SHA, post-merge validation and next eligible WBS ID.

**Ledger projection for WBS statuses:** record the WBS execution status separately from the canonical reservation lifecycle status. `QUEUED_PRIORITY` is a dispatch overlay on canonical `READY` (or `RESERVED` when a reservation is already merged); record `dispatch_status=QUEUED_PRIORITY`, named executor and next dispatch point, without claiming active execution. `BLOCKED_DEPENDENCY` projects to canonical `BLOCKED` with `blocked_from` preserving the exact prior lifecycle state, `blocker_type=DEPENDENCY`, predecessor WBS IDs, evidence and next unblock action. When the dependency clears, append the resolution event and resume only to the saved prior state. `CANCELLED` and `SUPERSEDED` project one-to-one to their authorized terminal lifecycle states; `DONE` requires verified acceptance. The ledger must preserve both fields so no WBS state is lost or inferred.

A plan checkbox, document statement, green unrelated CI run or successful build alone is not completion evidence.

## 7. Change control

- The owner approves changes to project invariants, priorities, root/subproject structure, security boundaries and acceptance criteria.
- The coordinator maintains the canonical WBS and ledger, resolves duplicate assignments and enforces dependencies.
- Helpers may suggest a correction or architecture reset, but may not silently rewrite approved requirements.
- If evidence shows the current design is wrong, stop the affected dependent steps, create a numbered decision/reassessment task, compare options and migration/rollback costs, and record the owner's decision before implementation.
- Preserve working behavior and data. A rewrite is justified only when measured reliability, security, maintainability or delivery improves enough to justify migration risk.

## 8. Merge and reporting rules

The existing PR size, review, exact-head CI, owner approval, merge and post-merge rules in `docs/GLAFIRA_EXECUTION_CONTROL.md` remain mandatory. A WBS step does not become `DONE` merely because its PR merged. The ledger must link the exact PR, merge SHA, required CI runs, test evidence and any physical-device acceptance.

Every cycle report must state the current `main` SHA, WBS ID, legacy step mapping, executor, branch/PR, changed files, tests and logs, merge/post-merge status, blockers and next eligible step.

## 9. Worked example

```text
1 GLAFIRA
└── 1.1 Core
    └── 1.1.1 Owner identity and task authority
        └── 1.1.1.1 Owner identity persistence
            └── 1.1.1.1.1 Define identity contract
                └── 1.1.1.1.1.1 Add contract fields
                    └── 1.1.1.1.1.1.1 Add validation test
                    └── 1.1.1.1.1.1.2 Add serialization test
                └── 1.1.1.1.2 Implement migration
                    └── 1.1.1.1.2.1 Add migration code
                    └── 1.1.1.1.2.2 Verify upgrade and rollback
```

The next executable step is not eligible until its predecessor is accepted and recorded. This rule is mandatory for every participant and every workstream.


## 10. Core task queue lifecycle — owner cancellation WBS reservation

The following owner-approved task maps to legacy Program Step 93. This is a parent reservation only; it does not claim any child leaf implementation complete.

- `1.1.3` — Core task queue and dispatcher.
- `1.1.3.1` — Task queue lifecycle.
- `1.1.3.1.1` — Owner cancellation of unclaimed tasks; Work Item `GLAFIRA-S093-W01`; issue #669.
- `1.1.3.1.1.1` — **Implement the safe owner cancellation path** (registered six-component subtask).
- `1.1.3.1.1.1.1` — `.1` storage/state primitive: state allowlist, project-bound transaction, owner-Core/generation fencing for target and every affected descendant, history, bounded propagation and unresolved-outcome preservation.
- `1.1.3.1.1.1.2` — `.2` owner API and Android queue UX: fresh one-use biometric proof, captured ownership fence, project-bound confirmation, restore-lock guard and distinct outcomes. Predecessor: `.1` DONE.
- `1.1.3.1.1.1.3` — `.3` policy/instrumentation acceptance for state/history/idempotence, owner-Core and generation fencing, project/dependency isolation, unknown outcomes, read-only expiry, deadline edges, independent attempt guard, approval audit and claim/cancel races. Predecessors: `.1` and `.2` DONE.
- `1.1.3.1.1.1.4` — `.4` restore/cancellation serialization acceptance. Predecessors: `.1` and `.2` DONE **and** production recovery-temp ownership isolation PR #703 merged and recorded DONE. `.4` does not depend on `.3`; `.3` does not depend on #703.

### Independent leaf and file ownership

- `.1` owns `app/src/main/java/com/micronizationlab/glafira/GlafiraTask.kt`, `app/src/main/java/com/micronizationlab/glafira/GlafiraTaskStore.kt`, and `app/src/test/java/com/micronizationlab/glafira/GlafiraTaskPolicyTest.kt`.
- `.2` owns `app/src/main/java/com/micronizationlab/glafira/GlafiraCoreOwnerApprovalStore.kt`, `app/src/main/java/com/micronizationlab/glafira/GlafiraCoreRuntimeOwner.kt`, and `app/src/main/java/com/micronizationlab/glafira/TaskQueueScreen.kt`.
- `.3` exclusively owns `app/src/androidTest/java/com/micronizationlab/glafira/GlafiraTaskCancellationInstrumentedTest.kt`.
- `.4` exclusively owns `app/src/androidTest/java/com/micronizationlab/glafira/GlafiraTaskRestoreCancellationInstrumentedTest.kt`.
- `.3` and `.4` are independent sibling leaves after `.1` and `.2`. They must not stack, share, or sequentially extend the same instrumentation file. Git branch ancestry does not alter WBS dependency order.

### Exact state and acceptance policy

- Only `QUEUED`, `WAITING_FOR_NETWORK`, and `WAITING_FOR_OWNER` may be cancelled, and only when `attemptCount == 0` and no unresolved execution-outcome marker exists.
- `RETRY_SCHEDULED` is never cancellable. Any prior attempt, unknown outcome, persistence-failure outcome, or unresolved marker is not cancellable regardless of the task's apparent waiting state. Tests must reject these cases both with and without a marker where applicable.
- `.1` managed-emulator/JVM evidence must prove named cases for `sameProjectDescendantsOnlyAreFailed`, `largeDependencyFanOutUsesBoundedBatches`, unrelated project/task/artifact preservation, each allowed state with zero attempts and no marker, each allowed state with an unresolved marker, any prior attempt, `RETRY_SCHEDULED`, unknown outcome without a marker, and persistence-failure outcome. It must also prove owner-Core identity and generation fencing for the target and every affected descendant.
- `.2` must capture task ID, project ID, ownerCoreId, ownerGeneration and stateVersion **before** confirmation/biometric authentication; show the project-bound confirmation; then obtain a fresh short-lived one-use biometric proof bound to that captured tuple and action. Pass the captured fence unchanged to storage. If any captured field changes before commit, reject; never reread and silently substitute a new generation after authentication. Distinct UI outcomes: cancelled, already claimed/attempted, stale ownership, restore in progress, approval expired/reused, and persistence/error.
- `.3` exact managed-emulator JUnit XML must cover allowed/disallowed states, independent attempt-count guard, `readOnlyExpiry`, deadline edges, owner-Core/generation fencing, project and dependency isolation, large fan-out, unknown/persistence-failure outcomes, approval audit, claim/cancel race, history, and `repeatedOwnerCancellationIsIdempotent` proving replay adds no duplicate history/Trace/dependency/artifact writes.
- `.4` must exercise actual maintenance-gate contention: cancellation passes its initial precheck; restore acquires and holds the gate and publishes its journal marker; cancellation attempts the held gate and is demonstrably blocked; after release, cancellation rechecks under the gate, rejects because restore is pending, and leaves task/history/Trace/artifacts unchanged. Also prove complete task/file restore, unrelated recovery-temp preservation and rollback-key retention on journal-delete failure.
- Unowned-temp preservation is blocked until production PR #703 is merged; no test-only workaround. PR #703 is currently CLOSED UNMERGED, so `.4` remains BLOCKED while `.1`, `.2` and `.3` are not blocked by #703.

### Numbered reproducible procedures

- `.1` storage: (1) load task and owning Core in one transaction; (2) capture owner ID, generation, state version, attempt count and outcome marker; (3) verify the task and every affected descendant belong to the same owning Core/generation; (4) enforce the exact three-state allowlist and zero-attempt/no-marker condition; (5) reject RETRY_SCHEDULED, any prior attempt and unknown/persistence-failure outcomes; (6) record cancellation/history atomically; (7) propagate only same-project descendants in bounded batches; (8) preserve unrelated tasks and artifacts.
- `.2` API/UI: (1) capture task/project/owner/generation/stateVersion before confirmation; (2) show exact project/task confirmation; (3) request fresh biometric proof after confirmation; (4) bind and consume proof once against the captured tuple; (5) pass the captured fence unchanged to storage; (6) reject stale owner/generation/state or restore lock; (7) render the distinct outcomes listed above.
- `.3` acceptance: (1) owner-bound fixtures; (2) allowed/disallowed state and attempt cases; (3) owner-Core/generation fencing for target and descendants; (4) project/dependency isolation and bounded fan-out; (5) unknown outcomes, read-only expiry and deadline edges; (6) approval audit and claim/cancel race; (7) repeated-cancel idempotence; (8) exact-head JVM/emulator CI.
- `.4` restore race: (1) create a test-owned journal generation marker; (2) hold restore under maintenance gate; (3) allow cancellation initial precheck to complete; (4) assert cancellation blocks on the held gate; (5) release gate and assert cancellation rechecks/rejects without mutation; (6) verify task/file restoration and unrelated-temp preservation; (7) force journal deletion failure and verify key preservation; (8) exact-head instrumentation and post-merge validation.

### Reservation and exact-base sequence — independent PR correction

- PR #738 and parent reservation PR #752 are already merged. PR #752's parent WBS hierarchy is active on Main; do not recreate it or create another parent-reservation PR.
- **One canonical reservation update, then implementation; no parent/leaf-pin chain.** Before reserving, scan the current Main ledger and every open PR/draft for duplicate WBS/Work Item/behavior and overlapping paths. Prepare one focused reservation update against the exact Main SHA and ledger blob, then merge that reservation into Main before any source edit or implementation dispatch, as required by Execution Control §14. Re-read Main and repeat the duplicate/path scan after the reservation merge. This is a manual single-flight coordinator control, not a GitHub-enforced mutex; do not claim races are technically impossible. Start implementation from the resulting current Main SHA in one focused implementation PR. Do not create additional parent, leaf-pin or reservation-refresh PRs unless a genuine ownership conflict or changed acceptance boundary requires one.
- `.1` is the next eligible implementation leaf after parent #752. `.2` starts only after `.1` is merged and accepted. `.3` and `.4` are separate sibling PRs after `.1` and `.2` are merged; `.4` additionally requires production PR #703 merged and recorded DONE. `.3` does not wait for #703, and `.4` does not wait for `.3`.
- Each independent leaf PR targets Main, not another unmerged branch. Re-read live Main and compare the PR base immediately before merge. If Main advanced, refresh only that leaf branch and rerun its exact-head checks; do not create a separate pin-refresh PR unless a real conflict or ownership change requires an independent review.
- Reservation commit is governance evidence only. Emulator evidence is still required on the implementation PR's exact head; a docs-only reservation must never be reported as platform acceptance.

### Current status

- Parent reservation #752: MERGED to Main as `f1ed37a72c9aa33ad0da3672fb8d8bb615d2d27d`.
- `.1` (`1.1.3.1.1.1.1`): NEXT ELIGIBLE; no implementation is claimed started. Its one canonical leaf-reservation update must merge into Main before the implementation branch is created; no second leaf-pin amendment is required.
- `.2`: BLOCKED_DEPENDENCY until `.1` is merged and accepted.
- `.3`: BLOCKED_DEPENDENCY until `.1` and `.2` are merged and accepted; then independent of `.4` and #703.
- `.4`: BLOCKED_DEPENDENCY until `.1`/`.2` are merged and production PR #703 is merged and recorded DONE.
- Program Step 93 and parent task remain open until every required leaf, review, merge and post-merge acceptance is complete.

## 12. Canonical coordinator-governance WBS registrations

The following owner-approved cross-step governance work belongs to Workstream 11. These are governance tasks, not claims that any Program 150 implementation step is complete. For work-item identity, `S000` is reserved for explicitly owner-approved cross-step work (governance, design fallback or another cross-program task) that has no single legacy Program 150 step; it does not imply legacy Program Step 0.

- `1.11.2` — Coordinator execution governance.
- `1.11.2.1` — Cycle serialization and work assignment.
- `1.11.2.1.1` — Design fallback and ready-work governance; subtask `1.11.2.1.1.1`; executable leaf `1.11.2.1.1.1.1`; Work Item `GLAFIRA-S000-W01`; issue #685. This is the canonical corrected registration for PR #701.
- `1.11.2.1.2` — Eleven-workstream batch-cycle governance; subtask `1.11.2.1.2.1`; executable leaf `1.11.2.1.2.1.1`; Work Item `GLAFIRA-S000-W02`; issue #548. This is the canonical corrected registration for PR #721. The canonical per-cycle 11-lane matrix is defined in `docs/GLAFIRA_EXECUTION_CONTROL.md` Section 11; the current correction aligns that section with the WBS/Codex matrix schema.

For both leaves, the owner is the priority/override authority; GLAFIRA is the operational coordinator; independent review is separate from authorship; the allowed files and exact base SHA must be recorded in the canonical ledger before edits. Dispatcher output is evidence only. Action Pool A, issues, PRs, helper intake, branches and reservations must always be reconciled. Pool B is checked only if it exists or when Pool A is exhausted and Pool B is due to be created.

- `1.11.2.1.4` — Action Pool A priority and readiness reconciliation; subtask `1.11.2.1.4.1`; executable leaf `1.11.2.1.4.1.1`; Work Item `GLAFIRA-S000-W04`; issue #548. This is a WBS registration only; no active reservation or file edit is authorized until a separate exact-SHA reservation PR merges.
- `1.11.2.1.5` — contributor PR-size exception policy alignment; subtask `1.11.2.1.5.1`; executable leaf `1.11.2.1.5.1.1`; Work Item `GLAFIRA-S000-W05`; issue #548. This is a WBS registration only; `CONTRIBUTING.md` remains unreserved and must not be edited until its separate exact-SHA reservation PR merges.

### Batch-cycle acceptance and sequencing

- The coordinator may plan 3–5 real executable leaves per lane where the dependency graph permits; this is a planning target, not a quota. Do not fabricate steps, duplicate work or bypass predecessors.
- Each helper has at most one active assignment. A blocked or transferred assignment is suspended/handed off first, with its original status preserved and its reservation transferred; only then may the helper receive another assignment. A replacement taking over a task cannot also receive a DESIGN or second global-ready assignment.
- For each lane, scan its complete lane-local ready queue and active assignments, including implementation, validation/test, research, intake, review, merge, post-merge verification and active DESIGN. An active DESIGN package counts as assigned work and must be continued/handed off, never duplicated. A skipped CI lane is not platform acceptance.
- DESIGN fallback is governed by the complete global ready-work queue, not only a lane-local scan. First dispatch any equal- or higher-owner-priority dependency-ready implementation, validation/test, research, intake, review, merge or post-merge item anywhere in the program. Only when no such item is ready may DESIGN be actively dispatched to lanes whose own queues have no eligible work.
- Deferred Multi-AI/specialists and Token/GCU explicitly receive registered DESIGN packages while runtime implementation remains DEFERRED. If higher-priority work is ready, retain the package with a named executor and next dispatch point as `QUEUED_PRIORITY`; do not report it as actively executing, but do not omit the lane. This does not change implementation status.
- If the global priority gate permits DESIGN, first resume the lane's retained DESIGN package with its named executor only when its declared predecessors are ready. If any declared predecessor is pending, preserve the reservation and mark `BLOCKED_DEPENDENCY`; do not start any part of that leaf. A genuinely independent scope must be registered as a separate WBS leaf with no dependency on the pending predecessor, its own exclusive path and acceptance; never bypass the original leaf's predecessor order. Never give one helper a second active package. Otherwise retain the blocked package and its next unblock action; do not mislabel a dependency block as an owner/permission/security blocked cycle. Create a replacement package only when no retained package exists or it has been closed by verified `DONE` or authorized terminal `CANCELLED` or `SUPERSEDED` transition. On closure, clear the active assignment and release its file reservation while preserving WBS/history and any replacement ID. Stop otherwise-ready work only for a genuine owner/permission/security boundary with named blocker and unblock action.

- Preserve reservations through active, blocked, suspended and transferred states. Release only on verified DONE or authorized terminal CANCELLED/SUPERSEDED, with reason and replacement recorded.
- Cross-workstream tasks retain their owning Core/Workstream; they are not collapsed into a single runtime Core queue. Workstream 11 is an integration/intake view, not a second durable assignment queue.
- Global cross-PR build serialization is currently NOT IMPLEMENTED: current workflows use per-PR/per-ref groups or no workflow-level concurrency. Until a durable non-dropping FIFO queue/lock is implemented and verified (tracked in issue #744), parallel platform build dispatch remains BLOCKED. A fixed GitHub Actions group with one replaceable pending slot is not sufficient.
- The PR-size policy permits a file-count-only exception for one coherent task of up to 200 changed lines and 6–10 files, only with written owner/integrator approval before implementation. A 201–300-line exception is limited to 5 files unless a separate file-count exception is also approved; when both limits are exceeded, one written pre-implementation approval must satisfy both conditions. More than 300 changed lines or 10 files must be split.
- Every cycle report uses the canonical 11-lane matrix defined in `docs/GLAFIRA_EXECUTION_CONTROL.md` Section 11 and records numeric counts per lane for planned, started, DONE, blocked, in-review, CI-passed, merged and post-merge-verified leaves. Sub-actions are not separate WBS steps.
- The same matrix schema is normative across Codex, Execution Control, Completion Plan, Ledger, AGENTS.md and Copilot instructions; other documents may add fields but must not contradict it, and a lane may not be omitted or reported only as DEFERRED. Exact-head docs/security/dispatcher checks, independent review, owner approval and post-merge verification remain required.

### Windows Desktop / Hub UX design registration

- `1.11.1.1.6` — Windows Desktop / Hub workspace UX task.
- `1.11.1.1.6.1` — subtask: information architecture and screen inventory.
- `1.11.1.1.6.1.1` — executable design deliverable: `docs/design/WINDOWS_DESKTOP_HUB_UX.md`; Work Item `GLAFIRA-S000-W03`; issue #674 / umbrella #672.
- This is an explicitly owner-approved cross-step DESIGN fallback task, not a Program 150 implementation step. It may be assigned only when the source lane has no eligible equal- or higher-priority ready work; its source lane's original status remains unchanged. Current source lane #123 is OPEN and READY AFTER the governance/WBS reservation gate, so W03 is NOT ACTIVE / NOT ASSIGNED and no design branch/draft is authorized yet. Re-evaluate only after a concrete blocker and complete ready-work scan are recorded on issue #674.
- The six-component subtask is not itself an executable leaf. The seven-component ID above is the only executable reservation target. Drafting requires a separate pre-edit implementation reservation recording the exact current main SHA, implementation branch, executor, independent reviewer, exclusive file and acceptance.
- Shared visual tokens remain PENDING until #679 is accepted. Information architecture may proceed only if issue #674 explicitly records the token-pending marker. Retain the ICQ flower in the product identity and acceptance criteria.


## 11. Defect discovery and immediate repair — owner-approved Codex rule

- `1.7.1` — Defect prevention and repair execution.
- `1.7.1.1` — Consolidated defect repair.
- `1.7.1.1.1` — Repair actionable defects in the same execution cycle.
- `1.7.1.1.1.1` — One-pass defect register, implementation and evidence.
- `1.7.1.1.1.1.1` — Apply the mandatory GLAFIRA CODEX to all eleven workstreams and all participants with write authority. Normative procedure: `docs/GLAFIRA_CODEX.md`. This registration does not authorize bypassing ownership, dependencies, review, CI or owner approval.


### Independent deferred-lane design fallback registrations

These are standalone, owner-directed DESIGN deliverables for lanes whose runtime implementation is deferred. They are not dependent on a shared design-token release, each other, or any Core/Desktop release. The source implementation lanes remain DEFERRED.

#### Multi-AI and specialist experience — issue #680

- `1.10.1` — Multi-AI provider selection and specialist experience.
- `1.10.1.1` — Owner-facing model/provider selection UX.
- `1.10.1.1.1` — Standalone deferred-lane design package.
- `1.10.1.1.1.1` — Provider selection, availability, quota and privacy states.
- `1.10.1.1.1.1.1` — `docs/design/MULTI_AI_SELECTOR_UX.md`; Work Item `GLAFIRA-S000-W06`; issue #680.
- **Accountability / executor / status:** GLAFIRA is the accountable coordinator and designated executor when this package is dispatched; it is not actively executing while `QUEUED_PRIORITY`. Dispatch only after the global priority gate opens, then record the active start and exact Main SHA. The working specification in issue #680 is preparatory evidence, not the reserved artifact or implementation completion. Amazon Q is optional secondary review only, not the assigned executor. Runtime Multi-AI/provider integration remains DEFERRED.
- **Numbered design procedure:** (1) inventory provider/model choices and define default-vs-task override; (2) specify connection, quota, rate-limit, auth-expired, degraded and unknown-outcome states; (3) define owner-grant and data-classification gates, including default-deny for vault/credentials; (4) specify free/paid tier, price provenance and pre-dispatch cost confirmation; (5) define explicit fallback and no-silent-retry behavior; (6) specify keyboard, screen-reader, small-screen and reduced-motion requirements; (7) map each state to positive/negative/unknown-outcome acceptance cases; (8) submit artifact for independent review and owner design approval.
- **Acceptance:** standalone `docs/design/MULTI_AI_SELECTOR_UX.md`; every state has entry/exit and recovery behavior; no provider dispatch without current owner grant and permitted data class; paid requests require pre-dispatch disclosure; unknown outcomes are reconciled, not blindly retried; no silent cross-provider fallback; accessibility checklist complete; exact-head Docs CI, Security Scan, Project Dispatcher and independent review pass. Shared-token-dependent visual details remain PENDING until #679 is accepted.

#### Token/GCU owner experience — issue #767

- `1.9.1` — Token/GCU product experience and compute economics.
- `1.9.1.1` — Owner-facing GCU measurement, contribution and GLF settlement UX.
- `1.9.1.1.1` — Standalone deferred-lane design package.
- `1.9.1.1.1.1` — Consent, measurement, reward estimate, wallet and disclosure states.
- `1.9.1.1.1.1.1` — `docs/design/TOKEN_GCU_UX.md`; Work Item `GLAFIRA-S000-W07`; issue #767.
- **Accountability / executor / status:** GLAFIRA is the accountable coordinator and designated executor when this package is dispatched; it is not actively executing while `QUEUED_PRIORITY`. Dispatch only after the global priority gate opens, then record the active start and exact Main SHA. The working specification in issue #767 is preparatory evidence, not the reserved artifact or implementation completion. Amazon Q is optional secondary review only, not the assigned executor. Runtime issuance, wallet settlement, compute rewards and marketplace implementation remain DEFERRED.
- **Numbered design procedure:** (1) distinguish measured GCU, eligible GCU, accepted GCU and settled GLF; (2) specify per-device consent, resource caps, pause and revoke; (3) define reward lifecycle states and provenance; (4) design wallet views without enabling ledger writes or transfers; (5) specify cost/energy assumptions and prohibit guaranteed-return claims; (6) define outage, dispute, reversal and unknown-settlement handling; (7) specify privacy, retention and accessibility; (8) submit artifact for independent review and owner design approval.
- **Acceptance:** standalone `docs/design/TOKEN_GCU_UX.md`; default contribution OFF; every resource cap is owner-visible and enforceable in the design; estimates are never balances; GCU and GLF are never conflated; transfers remain disabled pending separate owner authorization; unknown settlement is reconciled by transaction ID before retry; all lifecycle/error/accessibility states documented; exact-head Docs CI, Security Scan, Project Dispatcher and independent review pass. No issuance, payment, wallet mutation or compute execution is authorized.

The two packages have one accountable GLAFIRA coordinator and designated executor for dispatch, but remain QUEUED_PRIORITY and have no active authoring until the global priority gate permits design execution; Amazon Q is optional secondary review, not a substitute executor. Only one package may be ACTIVE per executor. Each artifact starts from the exact current Main SHA after its single canonical reservation merges; its implementation PR records that base SHA and reservation merge SHA and requires independent review plus owner design approval. No separate pin-amendment PR is required. No runtime implementation is authorized by these registrations.


## 13. Strict-Main WBS reservation uniqueness and merge safety

The repository remains owned by the personal GitHub account. Native GitHub Merge Queue and organization transfer are out of scope. Prior live audit observed strict up-to-date disabled and privileged bypass available in `Protect main`; re-read actual ruleset and bypass actors before acceptance. Never claim repository-enforced serialization without fresh evidence. The checker MUST compare the proposed merge candidate with the exact protected-Main ledger; parsing only the candidate ledger is insufficient.

- 1.7.1.2 — PR reservation and merge safety.
- 1.7.1.2.1 — Validate active WBS reservations against the protected Main ledger.
- 1.7.1.2.1.1 — Implement strict-main reservation uniqueness check.
- 1.7.1.2.1.1.1 — Add the required GLAFIRA WBS Reservation Uniqueness PR check, parser and regression fixtures (Work Item `GLAFIRA-GOV-WBS-W01`, issue #736).

**Identity and registry model.** New executable task IDs use `GLAFIRA-S<step>-W<sequence>`; new governance IDs use `GLAFIRA-GOV-<domain>-W<sequence>`. `GLAFIRA-GOV-WBS-W01` is valid. Three exact pre-existing identifiers are grandfathered as immutable legacy aliases: `GLAFIRA-GOV-W01` (governance parent record), `GLAFIRA-CI-W01` (historical CI record) and `GLAFIRA-CODEX-W01` (the registered Codex reservation at WBS `1.7.1.1.1.1.1`, PR #761). They remain valid only at their existing registered records and may not be newly assigned, copied to another parent, or used for a new reservation. The validator must accept those exact legacy records and reject malformed or relocated uses; migrations require an append-only alias/migration event preserving the old identifier. A Work Item ID identifies a registered parent task, not an individual child reservation. Multiple executable leaves may reference the same Work Item ID only when each is explicitly nested under that same parent; reuse across different parents is invalid. The legacy top-level execution-ledger registry is frozen historical data and must not be rewritten by a new reservation. New executable reservations are added through an append-only registry extension with a dedicated `Registered parent` column; the parent is explicit data, never inferred from the Step label or guessed from the Work Item ID. Existing legacy rows remain unchanged until a separately authorized migration. For every executable reservation row, parsers join it to **all** detailed reservation records matching both Work Item ID and Registered parent, and include each matching detail exactly once. A missing/ambiguous parent or missing detail for an executable reservation fails closed; the index row itself is never counted as a reservation. **Legacy parent-only migration rule:** pre-existing registry rows with no executable child reservation may use `PARENT_ONLY:<label>` only when they claim no reserved source paths and are not represented as executable leaves. Pre-existing rows whose parent cannot yet be established must be explicitly marked `LEGACY_UNRESOLVED`; they must remain BLOCKED or OWNER_ACCEPTANCE, claim no reserved paths, and cannot authorize branch/source work. These explicit unresolved rows are not passes and must be migrated by an append-only event that records the verified parent, detailed leaf record and evidence before they can become executable. Any attempt to activate an unresolved row or attach paths fails closed. `GLAFIRA-S016-W01` is linked to parent `1.1 Core` and detail leaf `1.1.4`; W06 is linked to parent `1.7.2.1.1.1` and leaf `1.7.2.1.1.1.1`. Duplicate WBS-leaf checks run across the complete detailed ledger, including terminal history; distinct detailed reservations may never reuse a WBS leaf ID except the narrowly defined, owner-authorized and fully evidenced duplicate-Main conflict pair in **Merge concurrency and bypass** below. This exception applies only to the exact historical pair linked by its conflict incident, terminal SUPERSEDED event and replacement reservation; it does not authorize any new or unrelated duplicate. Exclusive-path collision checks apply to every reservation that has not reached a path-releasing terminal state, including RESERVED, IN_PROGRESS, BLOCKED, IN_REVIEW, MERGED and OWNER_ACCEPTANCE. A path is released only after verified DONE or authorized terminal CANCELLED/SUPERSEDED. A path is released only after verified DONE or authorized terminal CANCELLED/SUPERSEDED; the terminal record and its WBS identity remain immutable history but no longer block a new reservation of that path. Legacy active reservations without Work Item IDs remain protected by a stable key derived from canonical WBS leaf plus tracker; missing or ambiguous identity fails closed.

**Immutable reservation identity and append-only events.** Reservation identity, canonical WBS leaf, registered parent, tracker, original authorization and reserved paths are immutable. Status and current executor are projections of an append-only event chain, not free-form edits. Every transition appends a unique event containing reservation key, sequence, from/to values, actor, timestamp, reason and evidence. The validator permits a projection change only when the corresponding event is appended in the same candidate and preserves every prior event. The candidate is compared to exact protected Main; deletion, rewriting, reordering or omission of prior events is rejected.

**Lifecycle state machine.** Canonical status values are `PROPOSED`, `READY`, `RESERVED`, `IN_PROGRESS`, `IN_REVIEW`, `MERGED`, `OWNER_ACCEPTANCE`, `DONE`, `BLOCKED`, `CANCELLED` and `SUPERSEDED`; descriptive labels such as “NOT IMPLEMENTED” are notes, not status values. PROPOSED is inactive and may become READY only after scope/dependency review. READY may become RESERVED only after exact path ownership, base SHA and required authorization are recorded. RESERVED→IN_PROGRESS requires a registered implementation branch and the first authorized post-reservation commit to any reserved deliverable path (source code or documentation); that first commit must atomically include the matching registry `Status` projection and append-only transition event; a frozen pre-reservation candidate does not count. A Draft PR remains IN_PROGRESS. IN_PROGRESS→IN_REVIEW occurs only when the PR is marked Ready for review; this also applies when a corrected PR is re-marked Ready after requested changes. IN_REVIEW→IN_PROGRESS is allowed for requested corrections. IN_REVIEW→MERGED requires that PR's exact merge commit SHA. MERGED→OWNER_ACCEPTANCE is used when technical acceptance and post-merge checks pass but owner-controlled physical/device acceptance remains. `OWNER_ACCEPTANCE` is a non-executable acceptance gate, never a source-edit authorization; OWNER_ACCEPTANCE→DONE requires explicit owner acceptance evidence. OWNER_ACCEPTANCE→BLOCKED is allowed only with `blocked_from=OWNER_ACCEPTANCE` and a concrete blocker. MERGED→DONE remains available when no owner-only acceptance is outstanding. Any nonterminal state may enter BLOCKED only with blocker identity/evidence and a `blocked_from` field preserving the exact prior state. Repeated blocker updates while already BLOCKED append evidence but MUST NOT overwrite the original `blocked_from`. BLOCKED may resume only to that recorded prior state after a timestamped blocker-resolution event and evidence; this includes `blocked_from=MERGED`: restore to MERGED, then require the ordinary MERGED→DONE acceptance gate. **Narrow terminal recovery exception:** an owner-authorized duplicate-Main conflict may transition `BLOCKED→SUPERSEDED` without first resuming to `blocked_from`, but only through a separate append-only terminal event that preserves the original `blocked_from`, records reason `DUPLICATE_MAIN_CONFLICT`, quiesced-branch and revoked-write evidence, and the approved replacement reservation ID. This exception is not a resume and does not permit any other BLOCKED→terminal transition. A BLOCKED record may never jump directly to DONE or bypass its saved prior state. CANCELLED requires a reason, quiesced branch and revoked write-access evidence. SUPERSEDED requires all of those plus the replacement reservation ID. Missing or ambiguous evidence preserves the reservation as active.

**Executor handoff.** The registered parent task and reservation identity do not change. Current executor may change only through an append-only handoff event recording old executor, new executor, authorizing coordinator/owner, reason, timestamp, branch/commit handoff and proof that old write access stopped before new access begins. A non-response escalation does not silently alter the record. Reserved paths and WBS parent remain unchanged unless a separate reservation amendment is approved.

**Exclusive paths.** Exclusive path overlap among currently active reservations (RESERVED, IN_PROGRESS, BLOCKED, IN_REVIEW, MERGED and OWNER_ACCEPTANCE) is rejected. OWNER_ACCEPTANCE continues to hold its reserved paths until verified DONE or authorized terminal CANCELLED/SUPERSEDED. A path released after verified DONE or authorized terminal CANCELLED/SUPERSEDED may be reserved by a new Work Item/WBS leaf; the prior terminal reservation remains in history and its WBS leaf ID is never reusable. A path held by any active reservation remains unavailable. This is not a sequential-sharing exception within one logical work item, and it does not change the no-sharing rule for GLAFIRA-S093-W01. Section 10 is authoritative: .3 exclusively owns `app/src/androidTest/java/com/micronizationlab/glafira/GlafiraTaskCancellationInstrumentedTest.kt`; .4 exclusively owns `app/src/androidTest/java/com/micronizationlab/glafira/GlafiraTaskRestoreCancellationInstrumentedTest.kt`. They are separate sibling leaves and must not share, stack or sequentially extend the same instrumentation file. The historical PR #696 same-file arrangement was superseded by PR #752 and cannot authorize future overlap.

**Exact-SHA validation and freshness.** Run on pull_request opened/synchronize/reopened/ready_for_review/edited. When protected Main advances, a push-to-main reconciliation must enumerate open PRs and rerun/dispatch validation for each current merge candidate. Every result records exact base SHA and head SHA. If checked base differs from current protected Main, the result is stale/UNKNOWN and must fail closed; an unchanged PR head does not make an old green check reusable. Any parse, dispatch or evidence failure is non-green.

**Merge concurrency and bypass.** A live Main reread is not an atomic compare-and-set, mutex or protection against concurrent privileged merges. With no native Merge Queue and privileged bypass available, the coordinator uses a single-flight procedure: one reservation merge at a time; after each merge, reread Main and rescan all reservations before allowing the next. If bypass, concurrent merge or unexpected Main advance occurs, stop all reservation dispatch/merges, enumerate affected PRs, compare exact base/head and full candidate ledgers against new Main, resolve collisions and rerun validation before resuming. If duplicate WBS leaves have already reached Main, preserve both original reservation records and all prior events unchanged; append a conflict incident naming both reservation IDs, merge SHAs and detection evidence. Keep the earlier canonical reservation as the valid owner; transition the later conflicting reservation to `BLOCKED` with `blocked_from` equal to its prior state and reason `DUPLICATE_MAIN_CONFLICT`, quarantine its branch and revoke further writes. Preserve that original `blocked_from` through all subsequent blocker updates. The owner may then explicitly authorize the one terminal `BLOCKED→SUPERSEDED` recovery transition, without resuming the prior state, through an append-only event that preserves `blocked_from` and records reason `DUPLICATE_MAIN_CONFLICT`, quiesced-branch and revoked-write evidence, and a link to a separately approved replacement reservation with a new Work Item/WBS leaf. Append a resolution event linking both original records, the later record's terminal disposition, replacement ID and owner decision. Only after that terminal event may its exclusive paths be released. The two original records and their original duplicate WBS values remain immutable historical evidence; the validator may tolerate that exact historical duplicate pair only when the complete incident + terminal disposition + replacement chain is valid and owner-authorized. No other duplicate leaf is exempt: any unlinked, active, incomplete or unauthorized duplicate remains fail-closed. Never delete, rewrite or renumber either historical record. This is an operational stop-and-reconcile rule, not repository-enforced serialization.

**Required regression acceptance.** Include positive and negative fixtures for: PROPOSED/READY activation; every allowed and forbidden lifecycle transition; BLOCKED resume only to prior state including BLOCKED(from MERGED)→MERGED→DONE; owner-authorized duplicate recovery BLOCKED→SUPERSEDED preserving blocked_from; repeated BLOCKED updates cannot overwrite blocked_from; unauthorized BLOCKED→SUPERSEDED rejected; CANCELLED/SUPERSEDED reason and replacement ID; executor handoff audit; append-only event tampering; registry index not double-counted; governance ID accepted; same-parent Work Item reuse accepted and cross-parent reuse rejected; duplicate WBS leaf rejected across active/terminal history; path overlap rejected when the prior owner is active; path re-reservation accepted after verified DONE or authorized terminal CANCELLED/SUPERSEDED; exact grandfathered legacy IDs `GLAFIRA-GOV-W01`, `GLAFIRA-CI-W01` and `GLAFIRA-CODEX-W01` accepted only at their registered records and rejected when newly assigned/relocated; registry index joined to all matching detailed records exactly once; deletion/downgrade; separate .3/.4 paths accepted and overlapping paths rejected; stale base and Main-push revalidation; malformed/missing identity; exact base/head output; bypass/concurrent merge stop-and-reconcile including two already-merged duplicate records and append-only recovery. Workflow must fail closed on incomplete comparison.


**Controlled shared-ledger exception:** the canonical execution ledger is a shared file and is not ordinarily eligible for whole-file ownership by one leaf. A reservation may explicitly grant a narrow ledger sub-scope only when it names the exact Work Item ID. The reservation PR may perform a one-time append-only creation of that Work Item's registry-extension row and detailed reservation record; it must not reformat or rewrite existing legacy registry rows. After registration, only that row's `Status` projection may change, and only in the same commit as its matching append-only transition event; later events for the same Work Item ID may be appended. All other rows and prior history remain immutable. This sub-scope is recorded as an allowed path in both the reservation and the detailed WBS record. No other reservation/ownership PR may merge during the single-flight window. W06 is the current explicit instance.

### Owner-authorized exception protocol for a known false-green check
A false-green check is never re-labelled PASS. A one-time exception may be used only when the repository owner explicitly authorizes the exact PR, exact base/head, exact waived check, scope and reason in writing; the append-only ledger records the run/job evidence and the remaining required checks. The exception applies only to the named PR and scope, does not alter the check's conclusion, and cannot be reused by a follow-on pin or implementation PR. The final exact-head evidence (base SHA, final head SHA, required check names, run IDs and job IDs) must be published in a top-level PR conversation comment after the last review-driven commit; this does not change the PR head. After merge, record the evidence and exact merge SHA in a separate append-only ledger amendment. Never commit final-check evidence to the PR head it validates. For the sole owner-authorized docs-only reservation PR #788, the owner's explicit approval is the only required human approval; no third-party human approval is required. Automated review findings remain technical input and actionable findings must be triaged. Security scanning, all other applicable exact-head checks, path/ownership validation and post-merge reconciliation remain mandatory. **Current sole exception:** owner authorization on 2026-11-27 applies only to docs-only reservation PR #788 on live Main base `8f0a8354434c031e1b6f331f2b69b15256d9d7c5`; the Project Dispatcher false-green remains NOT PASSED. It does not authorize Dispatcher implementation or production-source integration.

## 14. Dispatcher inventory reconciliation reliability

- `1.7.2` — Dispatcher inventory reconciliation.
- `1.7.2.1` — Exact open-PR inventory and base/head identity comparison.
- `1.7.2.1.1` — Bounded inventory transport and failure-state reporting.
- `1.7.2.1.1.1` — Large-inventory and injected-failure regression.
- `1.7.2.1.1.1.1` — Fix argv overflow and fail-closed comparison handling; Work Item `GLAFIRA-S000-W06`; owner-approved cross-step work in Workstream 7 CI/CD & security under the owner's 2026-11-27 instruction to continue all 11 workstreams (not Program Step 0); issue #768.
- **Immediate parent:** `1.7.2.1.1.1` — Large-inventory and injected-failure regression.
- **Reserved implementation paths:** `.github/workflows/glafira-project-dispatcher.yml`; `docs/GLAFIRA_PROJECT_DISPATCHER.md`; `docs/GLAFIRA_SHARED_PROJECT_CONTEXT.md`; `docs/GLAFIRA_EXECUTION_LEDGER.md` (controlled shared-ledger sub-scope: only the `GLAFIRA-S000-W06` registry `Status` cell and append-only W06 status events; no other ledger rows or history may change). Comparison/fetch/test helper scripts are generated under `$RUNNER_TEMP` by the workflow and are not repository paths. `.coderabbit.yaml` is outside this WBS leaf and must be split from candidate PR #791.
- **Predecessors / dependencies:** none. Independent of #744's durable non-dropping FIFO build queue.
- **Executor:** GLAFIRA is the designated executor. Earlier candidate PR #791 (`36b912af`) is frozen and superseded for this repair. Current focused implementation candidate is PR #795 (`fix/dispatcher-fail-closed-inventory-20261127`, head `ce186427baf06c1525a7f5c2e262c11d9f43bf9d`); its current head predates the reservation merge and is not eligible for merge yet. After #788 merges, rebase PR #795 onto exact current Main, verify the single-file W06 scope, and create the first authorized post-reservation commit to a reserved deliverable path (source code or documentation). That same commit must update only the W06 registry `Status` projection and append the matching transition event, triggering `RESERVED→IN_PROGRESS`; the candidate's historical pre-reservation commits do not count. Continue PR #795 as the sole W06 implementation PR; if its scope cannot be reconciled, close it as superseded and preserve useful commits in a fresh Draft PR. The same implementation PR carries an exact-Main pin attestation recording its base SHA and tested head SHA; no separate pin PR or pre-merge pin merge is required. It remains Draft until all tests and owner approval pass, then becomes Ready for review. CodeRabbit/Proofline findings are advisory technical input, not required human approvals; the owner is the sole approver. No Amazon Q-only assignment.
- **Acceptance:** large PR inventory passes without argv overflow; jq/script parse or execution failure becomes explicit UNKNOWN/degraded and cannot be mistaken for changed refs; UNKNOWN/degraded MUST make the Project Dispatcher check conclude failure (or another explicitly non-green conclusion), never green/success; genuine inventory deltas remain detectable; exact PR number/head SHA/non-empty base SHA matching remains intact; regression fixture covers large input, injected failure and real inventory changes. **Owner-approved, narrowly scoped exception — 2026-11-27 (reaffirmed):** PR #788 is documentation-only and may merge after refresh onto current Main, the owner's explicit approval and all other applicable exact-head checks pass, notwithstanding the known false-green Project Dispatcher result. The owner is the sole human approver for this reservation; no third-party human approval is required. Automated review findings remain technical input and actionable defects must be triaged. The Dispatcher result is explicitly NOT PASSED / WAIVED FOR THIS DOCS-ONLY RESERVATION ONLY; latest exact-head reproduction: PR #788 head `3a38c5919d7f72de0c9632f71398d00b9fd4a2fb`, run `46033550520`, job `140623132644` reported GitHub success while the log ended with `/usr/bin/jq: Argument list too long`; this is a false-green, not a pass. This waiver is recorded under the owner's explicit instruction and must not be requested again. It does not waive Security Scan, applicable docs/path checks, technical triage of actionable findings or final ownership rescan. It does not authorize Dispatcher implementation, the implementation pin amendment, or any implementation PR. The implementation source merge remains blocked until the false-green defect is fixed and verified on its exact source head; the owner is the sole human approver. A dedicated Draft implementation PR may be prepared after the reservation merge solely to implement/test the fix; the leaf remains RESERVED until the registered branch has its first authorized post-reservation source commit. The frozen pre-reservation candidate #791 does not count. That new commit triggers RESERVED→IN_PROGRESS and the same implementation PR must update only the W06 registry `Status` cell and append the corresponding W06 status event to `docs/GLAFIRA_EXECUTION_LEDGER.md`, without rewriting any other row or prior entry. The Draft PR remains IN_PROGRESS while Draft; marking it Ready for review triggers IN_PROGRESS→IN_REVIEW. The same implementation PR must include the exact-Main pin attestation recording its base SHA and tested source head SHA; no separate pin PR or pre-merge pin merge is required. Before marking Ready, the corrected Dispatcher workflow must run on the exact source head without jq/parse/transport errors, and large-inventory plus injected-failure regressions must prove injected jq/script failure yields explicit UNKNOWN/degraded and a non-green Dispatcher conclusion, while genuine inventory deltas and exact PR/head/non-empty-base matching remain correct. Independent review and all applicable checks must pass. A green conclusion accompanied by jq/parse/transport errors is failure, not a pass. Missing, skipped, stale or inconclusive evidence blocks source integration. Docs CI is required only if present; path-gated workflow lint may be skipped for docs-only changes. The implementation PR must run the regression harness and all exact-head platform checks selected by its changed paths; skipped is not passed.
- **Reservation lifecycle / mutual exclusion:** this WBS registration is not implementation authorization. Use a single-flight coordinator procedure: one reservation merge at a time, followed by a fresh Main read and full ownership rescan. A live reread is not an atomic mutex or compare-and-set and cannot prevent a concurrent privileged merge or bypass. No atomic merge guard or Merge Queue has been configured or verified. For this single owner-authorized #788 documentation reservation only, the owner accepts the residual concurrency risk of the single-flight procedure; this cannot be reused for another reservation. If Main advances unexpectedly or a bypass/concurrent merge occurs, stop all reservation merges and reconcile every candidate against exact new Main before resuming. After reservation merge, canonical status remains `RESERVED` until the registered implementation branch has its first authorized post-reservation commit to any reserved deliverable path (source code or documentation); the frozen pre-reservation candidate #791 does not count; current implementation candidate #795 must be rebased and receive a new authorized post-reservation commit. That new commit triggers `RESERVED→IN_PROGRESS`; the same implementation PR must append the matching W06 status event to `docs/GLAFIRA_EXECUTION_LEDGER.md` without rewriting any existing ledger content. A Draft implementation PR remains `IN_PROGRESS`; only when it is marked Ready for review append `IN_PROGRESS→IN_REVIEW`. Requested corrections append `IN_REVIEW→IN_PROGRESS`; when the corrected PR is re-marked Ready, append `IN_PROGRESS→IN_REVIEW` again. The same implementation PR carries the exact-Main pin attestation; after all evidence and owner approval pass, the PR may be marked Ready and merged. Only its exact merge commit permits `IN_REVIEW→MERGED`; acceptance and post-merge checks permit `MERGED→DONE`. The branch must be refreshed onto live Main and duplicate ownership rescanned immediately before merge. Reservation merge alone never authorizes source integration.
- **Status:** `RESERVED` after reservation registration and after the docs-only reservation PR merges. Transition only through the canonical state machine above; descriptive labels are not statuses.

## 17. Core pending-delivery recovery guard — GLAFIRA-S000-W10

- **Ancestor chain:** `1.1` — Core; `1.1.7` — pending delivery and provider-dispatch safety; `1.1.7.1` — recovery-aware dispatch preflight.
- **Task:** `1.1.7.1.1` — Fail-closed pending delivery during unsafe Core recovery.
- **Subtask:** `1.1.7.1.1.1` — Shared recovery preflight at the provider-dispatch boundary.
- **Executable leaf:** `1.1.7.1.1.1.1` — Make pending delivery honor the shared no-follow recovery guard and prove provider/result-write suppression; Work Item `GLAFIRA-S000-W10`; issue #828.
- **Owner approval:** explicit owner directive on 2026-11-28 to create the shared defect register and act across all 11 workstreams; this authorizes the W10 cross-step registration, not bypassing implementation gates.
- **Accountable executor:** GLAFIRA (active assignment begins after a fresh priority scan is recorded).
- **Independent reviewer:** Proofline (review-only; not the executor); owner acceptance remains a separate gate.
- **Reservation-PR allowed paths:** `docs/GLAFIRA_HIERARCHICAL_WBS_STANDARD.md` §17 and the W10 registry row + detailed W10 record only in `docs/GLAFIRA_EXECUTION_LEDGER.md`. No other ledger row, prior event or history may be edited.
- **Reservation PR evidence:** PR #834; branch `wbs/GLAFIRA-S000-W10-pending-delivery-journal-guard`; exact base SHA `06b9bfdee05c9cc626b5fafb7446870b53a0cc5c`; changed files are WBS §17 and only the W10 registry row + detailed W10 record in the ledger.
- **Exclusive implementation paths after reservation merge:** `app/src/main/java/com/micronizationlab/glafira/PendingDelivery.kt` and the new focused test `app/src/androidTest/java/com/micronizationlab/glafira/PendingDeliveryInstrumentedTest.kt` only. The first authorized implementation commit may additionally update only the W10 `Status` cell and append W10 lifecycle events in `docs/GLAFIRA_EXECUTION_LEDGER.md`, and update only the matching W10 projection in `docs/GLAFIRA_HIERARCHICAL_WBS_STANDARD.md` §17, in the same commit as required by §13. No other WBS section, ledger row or prior history is authorized.
- **Dependencies:** PR #827 must merge first because it supplies the shared symlink-safe `GlafiraCoreBackupCoordinator.hasInterruptedRestore` guard; exact post-merge Main/path ownership pin is required before source edits. No dependency on #832 or UI work.
- **Reservation predecessors:** (1) owner approval recorded above; (2) a fresh complete Action Pool A / ready-work scan in #782 immediately before assignment, recording timestamp, Main SHA and priority-relevant ready item IDs; (3) verify no equal- or higher-priority item became dependency-ready between scan and assignment. If the pool changes, repeat the scan. Until the fresh scan is evidenced, keep this leaf PROPOSED and inactive.
- **Implementation predecessors only:** #827 must merge first; then inspect its exact merged source, verify the shared guard rejects symlink paths without following/deleting targets, and record a separate exact post-merge Main/path pin. These implementation prerequisites do not block W10's PROPOSED → READY or READY → RESERVED reservation lifecycle.
- **Numbered procedure:** (1) read the merged shared guard and its no-follow semantics; (2) replace marker-only `restore.pending` detection in `isPendingDispatchBlocked` with the shared guard, failing closed on any unsafe journal state; (3) preserve early return before queue claim, provider request, history append, result persistence and delivery ACK; (4) add a narrow injectable online/provider seam only if required for deterministic tests, with production defaults unchanged; (5) create an instrumentation fixture whose journal path is a symlink to a target without `restore.pending`; (6) call the actual `executePendingMessage` production path and assert the provider callback is never invoked, the queue remains unclaimed and no result/history writes occur; (7) compare target artifacts byte-for-byte before/after; (8) test absent journal and normal pending-marker cases; (9) test normal dispatch with deterministic validated-online/provider success; (10) run Android JVM, instrumentation, Debug APK, Shared Contracts, Security Scan and exact-head Dispatcher, inspecting JUnit counts and complete logs.
- **Acceptance:** symlinked journal directory without `restore.pending` blocks the actual `executePendingMessage` path before provider execution and result persistence; target artifacts remain byte-for-byte unchanged; no marker/normal journal preserves dispatch behavior; a real pending marker remains blocking; deterministic normal dispatch still claims, calls provider, stores result and completes; no symlink is followed, deleted or modified; exact-head independent review and all required CI pass.
- **Out of scope:** changes to archive format, backup/recovery implementation, cryptography, provider protocol, queue schema, retry policy, UI, unrelated Core files or runtime scheduling.
- **Lifecycle:** owner approval is recorded above; fresh priority scan → PROPOSED → READY before reservation merge; exact PR #834 merge SHA → READY → RESERVED. Source implementation remains blocked until #827 is merged and the separate exact post-merge Main/path pin is recorded. If post-merge reconciliation is interrupted, reconcile the merged PR and append READY → RESERVED with its exact merge SHA before accepting any subsequent reservation.


## 11.5 Governed durable Core memory — Program Step 24

- `1.1.5` remains assigned to **Core authority boundaries** by approved `docs/adr/ADR-0001-runtime-coordination-local-core-not-github.md`; Step 24 memory must not reuse it.
- `1.1.6` — Governed durable Core memory (new, unique WBS node; `1.1.4` remains assigned to GLAFIRA-S016-W01 and `1.1.5` remains assigned to ADR-0001).
- `1.1.6.1` — Shared Core database persistence; extend `GlafiraTaskStore` migration framework and existing `glafira_core_tasks.db`.
- `1.1.6.1.1` — Encrypted memory schema and repository.
- `1.1.6.1.1.1` — Build encrypted scoped memory persistence.
- `1.1.6.1.1.1.1` — W01: existing-Core-DB migration, Keystore crypto, project deletion and portable snapshot integration; Work Item `GLAFIRA-S024-W01`; issue #780; reservation PR #793; Program Step 24.
  - **Objective:** add encrypted memory storage primitives to the one authoritative Core database and ensure those rows survive portable Core backup/restore and are irreversibly removed during idempotent project deletion before repository APIs are implemented.
  - **Predecessors:** the `GLAFIRA-S093-W01` storage/state primitive leaf (`.1`) must reach verified DONE before W01 may claim or edit `GlafiraTaskStore.kt`; the typed `MemoryRepository` / `CoreMemoryRecord` contracts exist in `GlafiraCoreContracts.kt`.
  - **Out of scope:** no second database, no repository CRUD/search/export implementation, no plaintext FTS/index, no UI or agent auto-promotion, no task queue semantic changes, no key bytes in portable backup.
  - **Exclusive paths:** `app/src/main/java/com/micronizationlab/glafira/GlafiraMemoryCrypto.kt`; `app/src/main/java/com/micronizationlab/glafira/GlafiraPortableCoreSnapshot.kt`; `app/src/main/java/com/micronizationlab/glafira/ProjectManager.kt`; `app/src/test/java/com/micronizationlab/glafira/GlafiraMemorySchemaMigrationTest.kt`; `app/src/androidTest/java/com/micronizationlab/glafira/GlafiraMemoryBackupInstrumentedTest.kt`; `app/src/androidTest/java/com/micronizationlab/glafira/ProjectManagerDeletionInstrumentedTest.kt`.
  - **Deferred exclusive implementation paths:** `app/src/main/java/com/micronizationlab/glafira/GlafiraTaskStore.kt` remains owned by GLAFIRA-S093-W01 `.1` until verified DONE. `app/src/main/java/com/micronizationlab/glafira/GlafiraCoreBackupCoordinator.kt` and `app/src/main/java/com/micronizationlab/glafira/BackupArchive.kt` remain owned by the active Backup & Recovery work item / PR #798 until it is verified DONE. W01 is BLOCKED from editing these paths in the meantime. Each path may be claimed only after release through an owner-approved reservation amendment, a fresh exact-Main scan and a non-overlapping path check.
  - **Procedure:** migrate v12→v13 additively in the existing Core DB; authenticate record ID/schema/scope/classification/kind/status/expiry as AES/GCM AAD; use a durable deletion intent so failure in later project cleanup leaves the project non-usable and retryable until all deletion completes; resume pending deletion intents idempotently during application startup or project loading before the project can become selectable; never persist decrypted memory outside the authenticated archive; the `GlafiraCoreBackupCoordinator` and `BackupArchive` staging flow must stream or use encrypted ephemeral staging with crash-safe cleanup; preserve and execute the existing portable v2→v3 migration chain, then migrate v3 snapshots by adding an empty memory table for the new schema; restore logical payloads by re-encrypting with the destination installation's Keystore key.
  - **Acceptance:** additive transactional v12→v13 migration preserving existing rows; tampering with security labels fails GCM authentication; project deletion intent is durable/idempotent and retry completes without re-exposing a partially deleted project; no plaintext staging survives process interruption; legacy v2 and v3 archives restore compatibly through the existing ordered migration chain; clean-install/cross-device restore decrypts successfully; missing destination key fails closed without partial restore; exact-head JVM, Debug APK, Shared Contracts, managed-emulator Backup/Restore, Security Scan, Dispatcher, Docs CI and independent review.
- `1.1.6.1.1.1.2` — W02: implement the existing `MemoryRepository` contract; Work Item `GLAFIRA-S024-W02`; issue #780; predecessor W01 DONE.
  - **Authoritative API:** the Kotlin declarations in `app/src/main/java/com/micronizationlab/glafira/GlafiraCoreContracts.kt` are normative. Preserve `CoreMemoryRecord`, `MemoryIdentifier`, `MemoryQuery`, `MemoryAccessContext`, `MemoryExport`; every method accepts `MemoryAccessContext` as an untrusted request envelope, but the repository MUST require a CoreAuthority-issued, unforgeable capability and derive the effective principal/project/role/scope/classification from that capability before decrypting or acting; caller-supplied context fields alone never authorize access. This requires an explicit coordinated contract amendment before W02 implementation.
  - **Exclusive paths:** `app/src/main/java/com/micronizationlab/glafira/GlafiraSqliteMemoryRepository.kt`; `app/src/main/java/com/micronizationlab/glafira/GlafiraCoreRuntimeOwner.kt`; `app/src/test/java/com/micronizationlab/glafira/GlafiraSqliteMemoryRepositoryTest.kt`.
  - **Acceptance:** require a valid CoreAuthority-issued capability; reject caller-constructed or stale contexts; derive actor/project/role/scope/classification from the trusted principal before decrypt; authenticated AAD metadata; no unscoped get-all; agent writes default PROPOSED; owner-only confirmation; bounded deterministic search; update/delete/export with provenance, expiry, supersession and tombstones; exact-head tests and independent review.
- **Reservation freshness:** immediately before reservation merge, re-scan current Main and all open reservation PRs/drafts for duplicate WBS leaf and cross-parent Work Item ID reuse and overlapping full repository-relative paths; reconcile any overlap before activation.
- **Execution boundary:** W01 must merge and be recorded DONE before W02 is dispatched. Both leaves use the existing Core database; no parallel memory database is permitted. Program Step 24 remains OPEN until persistence, lifecycle, owner-control and context-integration acceptance is complete.

## 15. Bridge pairing UX design reservation — GLAFIRA-S000-W08

- **Task:** `1.3.1.1.1` — Owner-visible Android↔Windows Hub pairing UX.
- **Subtask:** `1.3.1.1.1.1` — Pairing invitation, proof comparison, approval, device inventory, revocation and recovery screens.
- **Executable leaf:** `1.3.1.1.1.1.1` — Specify and validate the complete Bridge pairing UX; Work Item `GLAFIRA-S000-W08`; issue #677.
- **Accountable executor:** GLAFIRA (owner-authorized; W08 reservation is READY under the explicit 2026-11-30 owner priority override; design artifact remains gated by merge and exact post-merge path pin).
- **Independent reviewer:** Proofline (review-only; not the executor); owner acceptance remains a separate gate.
- **Reservation-PR allowed paths:** `docs/GLAFIRA_HIERARCHICAL_WBS_STANDARD.md` §15 and the W08 registry row + detailed W08 record only in `docs/GLAFIRA_EXECUTION_LEDGER.md`. No other ledger row, prior event or history may be edited.
- **Exclusive future deliverable:** `docs/design/BRIDGE_PAIRING_UX.md` only, after this registration is accepted/merged and an exact post-merge Main/path ownership pin is recorded.
- **Dependencies:** #123 Windows Hub enrollment/pairing contract; #366 owning-Core/trusted-recipient boundary; #392/#381 Android client dependency chain; shared tokens #679/#684 (wireframes only until approved).
- **Predecessors / priority gate:** the two-pool scan is recorded in #782 at 2026-11-30 12:55:11 UTC against protected Main `c450fee8513b061c8d77c1cde68815dbb2f61ca0`: Action Pool A contained 82 open PRs; P0 #260/#266 and P2 Backup #790 plus the stacked recovery chain remain active; #828 is blocked by closed-unmerged #827; #858 still requires its own WBS reservation. Workstream 11 intake checked #706/#707/#708/#709/#710/#727/#430/#473; no helper-authored report or new helper PR was found in those assigned items. The pools are not empty of higher-priority work. The owner explicitly overrides the no-higher-priority hold for this **documentation-only W08 reservation** so it can proceed in parallel and unblock W09; no runtime/source paths or build/release capacity are taken from P0/P2 work. Re-read Main and both pools immediately before the design assignment; any intervening relevant change invalidates the pin.
- **Numbered procedure:** (1) inventory actual Android client and Windows Hub pairing contracts; (2) specify expiring invitation and QR/manual-code fallback; (3) specify one-time bootstrap proof and visual SAS/fingerprint comparison with mismatch abort; (4) permit controlled display of the short-lived, one-time bootstrap proof only on the owner-approved enrollment screen, with explicit expiry/single-use behavior; (5) prohibit reusable credentials, private keys and bearer secrets from logs, diagnostics, screenshots and persistent UI; (6) specify least-privilege scopes and explicit owner approval/denial; (7) specify paired-device inventory, revoke/rotate, reconnect and restart recovery; (8) define loading/empty/success/error/expired/cancelled/revoked and accessibility states; (9) map each action to an existing contract or mark it FUTURE.
- **Acceptance:** complete state/screen/control inventory; no trust based on device name or arbitrary LAN endpoint; SAS comparison and ephemeral QR/manual-code proof are displayed only in the controlled owner-approved enrollment flow; no reusable credentials or secrets are logged or persisted; distinct paired/connected/offline/pending/revoked states; independent review and owner approval. This design does not establish live LAN/two-PC acceptance.
- **Out of scope:** TLS, cryptography, protocol, permissions, runtime, database/schema, Android HTTPS server, Hub authority and security-policy changes.
- **Lifecycle:** PR #801 merged successfully at `995c143c252fc93454c45c646af18a0657c9235e`; W08 READY → RESERVED is now recorded against that exact merge SHA. Design-file editing remains blocked until a separate exact post-merge Main/path pin authorizes the exclusive future deliverable.


## 18. Core claim-to-handler interruption boundary — GLAFIRA-S016-W03

- **Ancestor chain:** `1.1` — Core; `1.1.4` — Core failure-injection matrix.
- **Task:** `1.1.4.1` — Claim-to-handler handoff interruption.
- **Subtask:** `1.1.4.1.1` — Deterministic cancellation after durable claim and before handler invocation.
- **Acceptance subtask:** `1.1.4.1.1.1` — Verify safe recovery and exactly-once subsequent read-handler execution.
- **Executable leaf:** `1.1.4.1.1.1.1` — Add isolated instrumentation proving the post-claim/pre-handler interruption boundary; Work Item `GLAFIRA-S016-W03`; issue #260; Program Step 16.
- **Immediate parent:** `1.1.4.1.1.1`.
- **Owner authorization:** current owner instruction on 2026-11-30 to continue execution across all 11 workstreams, with P1 Core first. This authorizes this bounded reservation only; it does not authorize merge or production changes.
- **Executor:** GLAFIRA coordinator.
- **Independent reviewer:** Proofline (review-only); owner acceptance and merge remain separate.
- **Reservation-PR allowed paths:** this §18 and only the `GLAFIRA-S016-W03` registry extension row, detailed record and lifecycle events in `docs/GLAFIRA_EXECUTION_LEDGER.md`. All other rows and prior history are immutable.
- **Exclusive implementation path after reservation merge and exact post-merge pin:** `app/src/androidTest/java/com/micronizationlab/glafira/GlafiraCoreClaimHandlerHandoffInstrumentedTest.kt` (new file only).
- **Dependencies:** none. This slice uses the current-Main `GlafiraCoreTaskExecutor`, `GlafiraTaskAuthorizer` and `GlafiraTaskStore` APIs. It is independent of #266/#366 because it creates no recipient, outbox, sender, receiver or ACK behavior. It does not depend on #828/#827 or any Backup/Bridge descendant.
- **Procedure:** (1) enqueue a READ_ONLY `project.read` task; (2) execute with an authorizer that throws `CancellationException` after the executor has durably claimed the task; (3) assert the handler was not invoked, task remains RUNNING and history contains QUEUED → RUNNING; (4) close and reopen the Core SQLite store; (5) use a fresh executor with an authorized fake read handler; (6) verify interrupted-task recovery schedules the safe read and the handler executes exactly once; (7) verify final task/result/history consistency.
- **Acceptance:** deterministic test demonstrates the claim→authorization→handler handoff boundary; no handler invocation occurs before interruption; safe READ_ONLY work is recovered after SQLite reopen; exactly one later handler invocation commits the terminal result; no external provider/network calls, live writes or paid services; exact-head Android JVM, Debug APK, Shared Contracts, managed-emulator instrumentation, Security Scan, Project Dispatcher and independent review pass as applicable. Cancelled/skipped jobs are not passes.
- **Non-claims:** this is a deterministic coroutine-cancellation simulation at the exact post-claim/pre-handler boundary, not an OS process-kill test, not a full Step 16 completion, and not proof of outbox/receiver ACK.
- **Out of scope:** production executor behavior, test hooks in production, task schema, provider routing, result outbox/ACK, Desktop lease model, workflows, UI, Backup/Restore and unrelated tests.
- **Lifecycle:** PROPOSED → READY is recorded only after scope, dependency and path review on exact Main. READY → RESERVED requires this reservation PR's accepted merge SHA and a fresh post-merge Main/path pin. Implementation remains blocked until that pin. The first implementation commit must change only the reserved new test file and atomically update only this Work Item's Status projection plus its append-only RESERVED → IN_PROGRESS event in the ledger. Draft implementation remains IN_PROGRESS; Ready-for-review triggers IN_REVIEW. Final merge is owner-controlled.
