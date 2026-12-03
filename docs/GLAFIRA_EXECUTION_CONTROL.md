# GLAFIRA execution control — mandatory for coordinator and every helper

**Canonical plan:** `docs/GLAFIRA_150_STEP_COMPLETION_PLAN.md`  
**Canonical execution history:** `docs/GLAFIRA_EXECUTION_LEDGER.md`  
**Control issue:** #548  
**Owner:** Валерий Корчагин. **Coordinator:** GLAFIRA.  
**Rule:** the 150 numbered acceptance steps are the only completion denominator. Items 151–200 are a separate extension backlog.

## 1. Session start — do this before any work

1. Read this file, `docs/GLAFIRA_HIERARCHICAL_WBS_STANDARD.md`, the full 150-step plan, execution ledger, collaborator handoff, engineering dispatcher rule, root `AGENTS.md` and `.github/copilot-instructions.md`.
2. Read issue #548 and refresh GitHub facts live: `main` SHA, open/closed PRs, branches, changed-file lists, commit ancestry, reviews, workflow runs, jobs, logs and artifacts relevant to active work.
3. Reconcile the ledger with the actual repository. Never trust a remembered SHA, an earlier chat summary, an old PR base or an old green CI run.
4. Search the plan and ledger for the exact step/acceptance criterion. Search current `main`, all open PR diffs and helper branches for the same behavior and files.
5. If the behavior already exists, do not implement it again. Verify it against the criterion and either record evidence, record a precise gap, or mark the candidate SUPERSEDED.
6. Reserve one unique Work Item ID per registered parent task, one Program Step ID (or explicitly approved cross-step task), one accountable executor, exact files, dependencies, tests and intended PR. Child executable-leaf reservations under that same registered parent reference the same Work Item ID; they do not create duplicate parent tasks. Record each leaf reservation in the ledger before editing.
7. If another active item touches the same behavior, API, schema, migration or files, stop and reconcile ownership before work begins.

## 2. Mandatory hierarchical WBS and strict sequence

- `1` is the GLAFIRA project; `1.1` is a subproject; `1.1.1` is a chapter; each deeper level appends one numeric component down to an individual executable step.
- The canonical rules, stable eleven-subproject map, legacy 150-step mapping and mandatory step-by-step procedure are defined in `docs/GLAFIRA_HIERARCHICAL_WBS_STANDARD.md`.
- Every issue, branch, PR, commit, test report and ledger entry must carry its hierarchical WBS ID(s). Existing Program 150 IDs remain compatibility references and must be mapped, not renumbered.
- No participant may start a dependent step before all predecessor steps are accepted and recorded DONE. A blocked predecessor blocks dependent work; skipping requires explicit owner approval and a recorded decision.
- Parallel execution is permitted only for independent sibling tasks with separate WBS IDs, executors, branches and exclusive file ownership. The coordinator must reserve ownership before implementation.
- Every participant must implement and report one executable leaf step at a time, including exact acceptance evidence and the next eligible step.

## 3. Work item identity and ownership

Every registered parent task has one stable Work Item ID: `GLAFIRA-S<step>-W<sequence>` (example: `GLAFIRA-S016-W01`); governance tasks may use `GLAFIRA-GOV-<domain>-W<sequence>` (for example, `GLAFIRA-GOV-WBS-W01`). Executable child leaves under the same parent reuse that parent's Work Item ID while retaining distinct WBS leaf IDs and distinct reservation records. Reuse across different parent tasks is prohibited. A task/reservation record must include:
- Step ID(s), short objective and acceptance criteria;
- one accountable executor (GLAFIRA or one named helper); reviewers are separate;
- allowed file paths and explicit out-of-scope paths;
- parent/base SHA, branch, PR/issue, changed-file fingerprint;
- dependencies and conflicts with other active work;
- tests, expected CI lanes and evidence links;
- status, last update, next action and blocker.

One logical behavior has one active implementation owner. Helpers may independently review or research, but must not implement overlapping changes. The eleventh workstream collects helper work first and reconciles it before new implementation.

**Owner-directive exception to dispatch ownership:** when the owner directly instructs GLAFIRA to perform a task, GLAFIRA is the accountable executor and must personally inspect, implement, test, diagnose, repair and prepare safe integration. Do not delegate that task to helpers or replace execution with comments/review requests. Helpers continue their current assignments in parallel and may contribute non-conflicting independent evidence. If an owner-directed task overlaps an active helper reservation or behavior, GLAFIRA must pause or formally transfer that assignment and record/fence the handoff before editing; never allow competing writes. Parallel helper work is restricted to non-overlapping scope. Any true permission, device, secret, dependency or safety blocker must be stated precisely only after all independently actionable work is completed. This does not bypass WBS, file ownership, review, CI or merge gates.

## 4. The mandatory implementation cycle

**Repair-on-discovery:** every executor/reviewer with write authority follows `docs/GLAFIRA_CODEX.md`. Defects discovered during inventory, implementation or validation are consolidated by root cause and fixed in the same cycle wherever authorized. Do not finish a cycle with finding-only comments or tests-only work when a source correction is possible. The cycle produces one repair register/report with the committed changes and evidence. Read-only reviewers hand off one deduplicated register to the named file owner.


1. **Inventory:** refresh main, PRs, branches, changed files and prior work.
2. **Define:** write hypothesis, source evidence, smallest change, risks, dependencies and tests.
3. **Reserve:** register Work Item ID and exclusive file/behavior ownership.
4. **Implement:** one logical change on one dedicated branch from fresh main (or documented dependency branch).
5. **Review diff:** verify only intended files changed; compare against all open PRs and main; reject duplicate hunks/behavior.
6. **Test:** run targeted tests first. Expand only to required project checks.
7. **Build/CI queue:** enqueue once per unique commit SHA + workflow/lane. Never run parallel builds. Reuse existing completed/in-progress run for the same SHA and workflow.
8. **Inspect and repair evidence:** read job results and failure logs; aggregate all findings for the owned scope into one deduplicated repair register. Fix source/test/configuration defects in the same cycle, then rerun the relevant checks on the corrected SHA. Classify only genuine environment failures, cancellations, timeouts or external blockers as unresolved. Never stop at a test report when a safe correction is possible.
9. **PR review:** one PR per independent change. Default target 50–150 changed lines, hard ceiling 200; larger work is split before implementation. No duplicate PR for an existing diff.
10. **Merge gate:** fresh base; no unresolved overlap/conflict; required review; exact-head checks all passed; required platform tests actually executed; no skipped/cancelled jobs counted as success; dependency PRs merged in order; owner approval where required.
11. **Merge and verify:** authorized maintainer merges; record merge commit; run/reuse post-merge checks for that exact main SHA; inspect logs.
12. **Close the loop:** only then mark acceptance criterion DONE, update plan checkbox if the whole numbered step is satisfied, append evidence to ledger, release file ownership and notify helpers.

## 5. Build and duplicate-work rules

- A build is identified by `(repository, commit SHA, workflow, job/lane, configuration)`, not by its display name or APK filename.
- Same identity + completed success: reuse the evidence; do not rebuild without a reason.
- Same identity + queued/in-progress: wait; do not create another run.
- Same identity + failure: inspect logs first; rerun only for a documented transient/infrastructure cause or after an identified correction.
- New commit SHA: new validation is required because the artifact changed.
- Different workflow/lane or materially different configuration: separate check is valid, but must be explicitly registered.
- Never create a second APK/installer for the same source SHA/configuration just to have another artifact. Record artifact SHA-256, version, source SHA and workflow run.
- Global cross-PR CI/build serialization is NOT IMPLEMENTED. Android is PR-keyed, iOS is ref-keyed and Windows workflows lack a shared queue. Issue #744 tracks the durable non-dropping FIFO queue/lock. Until it is implemented and verified, parallel platform build dispatch is BLOCKED; do not claim builds are globally serialized.
- Never call a cancelled, skipped, queued, in-progress or partial workflow a pass.

## 6. PR and branch rules

- Before creating a branch, search existing branches and PRs by feature, changed paths and patch/commit equivalence.
- Before creating a PR, search open and recently closed PRs. Reuse/update the existing work item if it is the same logical change.
- One PR = one independently testable logical slice; default 50–150 changed lines, max 200. Do not aggregate unrelated features.
- No direct push to main, no force-push, no blind cherry-pick/rebase, no merge of an oversized aggregate.
- A merged PR is not automatically a completed Program step; the step may require other slices and acceptance tests.
- Closed/superseded PRs remain historical evidence. Do not reopen merely to continue work; an explicit owner instruction to correct and finish a named existing PR is the exception. Reopen that same PR, preserve its history and merge it only after the ordinary gates pass. Otherwise extract only missing unique changes into a new bounded PR.

## 7. Definition of DONE

A numbered step is DONE only when:
1. its complete acceptance criterion is satisfied in code/configuration;
2. regression tests cover success and relevant failure/recovery/security paths;
3. exact-head CI for all required lanes passed (not skipped/cancelled);
4. review and dependencies are resolved;
5. change is merged to main;
6. post-merge checks for the resulting main SHA passed;
7. evidence and final SHA/PR/run/artifact are recorded in the ledger.

A physical-device, two-PC, cloud-provider or owner-approval requirement cannot be replaced by unit tests or an emulator. Record it as BLOCKED/OWNER_ACCEPTANCE until actually performed.

## 8. Eleven workstreams (parallel analysis, exclusive implementation ownership)

1. **Core:** queue, owner identity/generation, grants, authorization, Trace, dispatcher, result outbox/ACK, recovery.
2. **Backup & Recovery:** encrypted archive, migrations, interruption/corruption recovery, cloud/SAF, clean restore.
3. **Bridge:** pairing, TLS pinning, protocol, replay/idempotency, durable ingress/outbox, ACK, reconnect.
4. **Windows Desktop/Hub:** independent Desktop Core, Hub transport boundary, lifecycle, leases, WPF UX, diagnostics, packaging.
5. **Android:** owner UX, chat→intent→Core→preview→approval→execution→result, settings, voice, physical acceptance.
6. **iOS:** native peer, shared contracts, Keychain/biometrics, simulator and device acceptance.
7. **CI/CD & security:** serialized workflows, exact-head checks, log diagnosis, permissions, secrets, supply chain.
8. **Windows Agent:** allowlisted handlers, sandbox/resources, durable results/ACK, fleet/two-PC acceptance.
9. **Token/economics:** non-issuing calculator and docs only until owner separately approves issuance/payment implementation.
10. **Multi-model & specialist architecture:** provider grants/data classification, cost attribution, role projects, no bypass of Core.
11. **Helper intake/integration:** inspect helper output first, deduplicate, reserve files, review exact diff, split bounded slices, validate, merge in dependency order, notify helper.

## 9. Priority and sequencing

Respect the complete owner-approved order: P1 Core → P2 Backup & Recovery → P3 Bridge / Windows Desktop-Hub / Android client integration → P4 iOS and specialist-agent feature work → P5 non-issuing Token/GCU. Android and Windows Desktop are the primary runtime surfaces, but client work does not displace Core or Backup. Bridge/Hub prerequisites precede dependent Android pairing. All eleven streams remain active for non-conflicting work without bypassing dependencies or shared-file ownership.

## 10. Current baseline and reconciliation

At creation of this control branch, `main` was `f2b5e4b087d4f2357e0354ec0cc56c228c0ed1ec`. The plan file still carried an older baseline SHA `b34c831c024b9db6157f3dea7fdfa9d9b650d337`; therefore the first task is a live reconciliation audit. The plan contains 200 numbered entries: original steps 1–150 and extension items 151–200. The prior literal checkbox count was 27/200, with 27 checked in the first 150, but that count must be revalidated against current main before it is used as a progress claim.

PR #410 is closed without merge and frozen as source-only. Do not reopen, push to it, or merge its aggregate branch. Any useful missing change must be uniquely mapped to a numbered step and extracted as a small PR.

## 11. Required reporting format

At the end of each work cycle publish one **11-lane matrix**. Every row is mandatory and includes:
- Owner operational direction number and WBS ID (including direction 10 = Multi-AI / `1.10`, direction 11 = Token/GCU / `1.9`, and WBS `1.11` = helper intake/integration);
- current Main SHA and the lane's complete ready queue / active Work Item;
- Work Item ID, Program Step (or approved S000 cross-step ID), accountable executor and exact owned files;
- artifact/issue/branch/PR and state (`PLANNED`, `QUEUED_PRIORITY`, `ACTIVE`, `BLOCKED`, `BLOCKED_DEPENDENCY`, `IN_REVIEW`, `CI_PASSED`, `MERGED`, `POST_MERGE_VERIFIED`, `DONE`, `CANCELLED`, `SUPERSEDED`);
- numeric counts for planned, started, DONE, blocked, in-review, CI-passed, merged and post-merge-verified leaves;
- what was already present (so it was not repeated), changes made, exact tests/run IDs/results/log diagnosis, merge SHA/post-merge CI if applicable, ledger update, next action and blocker owner.
- For every platform and test family, record `PASS`, `FAIL`, `SKIPPED` or `NOT RUN` separately; a skipped or unrun check is never counted as platform acceptance.

Do not omit a lane. Distinguish a registered/queued DESIGN fallback from active execution and from deferred runtime implementation. An issue, reservation commit, comment, PR creation or status check is not substantive implementation progress.
No vague “done”, no hidden progress, no repeated work, no second build without a reason.


## 12. Mandatory fallback project — GLAFIRA DESIGN

Every one of the eleven workstreams must receive one bounded assignment in each coordinator cycle; a lane must not be silently left idle. Before using the design fallback, the coordinator/dispatcher checks the full ready-work queue and assigns the highest-ranked eligible, dependency-ready item available to that lane: implementation, validation/test, research, intake, review, merge or post-merge verification. Any ready work at equal or higher owner priority takes precedence over design, including independent work at the same priority; do not leave a merge-ready PR or actionable review/intake task idle merely because the lane's originally assigned item is blocked. Only when no eligible implementation/validation/research/intake/review/merge/post-merge item at equal or higher owner priority is ready may the coordinator actively dispatch a distinct, dependency-ready work package in the separate **GLAFIRA DESIGN** project tracked by issue #672. Every lane without its own eligible task still retains a registered DESIGN fallback with named executor and next dispatch point; while the global priority gate is occupied, report it as `QUEUED_PRIORITY`, not active and not omitted. If the global priority gate permits DESIGN, first resume the lane's retained DESIGN package with its named executor only when its declared predecessors are ready. If any declared predecessor is pending, preserve the reservation and mark `BLOCKED_DEPENDENCY`; do not start any part of that leaf. A genuinely independent scope must be registered as a separate WBS leaf with no dependency on the pending predecessor, its own exclusive path and acceptance; never bypass the original leaf's predecessor order. Never give one helper a second active package. Otherwise retain the blocked package and its next unblock action; do not mislabel a dependency block as an owner/permission/security blocked cycle. Create a replacement package only when no retained package exists or it has been closed by a verified `DONE` or authorized terminal `CANCELLED` or `SUPERSEDED` transition. On closure, clear the active assignment and release its file reservation while retaining the immutable WBS/history record and any replacement ID. A skipped CI lane caused by change-aware selection is not itself evidence that the platform is validated; it can trigger design fallback only after the full ready-work check.

The original implementation/test/acceptance outcome is immutable and must be preserved exactly, including **BLOCKED**, **NOT RUN**, **SKIPPED**, **CANCELLED**, **OWNER_ACCEPTANCE**, or any other recorded state. Report design fallback progress separately; never overwrite or reinterpret the original lane outcome. Design work is a separate deliverable and never substitutes for required tests, physical-device acceptance, security review, owner approval or merge gates.

### Design scope and boundaries

- Product identity: ICQ 2003 + Apple/macOS polish, retaining the ICQ flower.
- One coherent system for Android, iOS, Windows Desktop and Windows Agent.
- Shared color and typography tokens, spacing, surfaces, iconography, controls, navigation, motion, accessibility, and loading/empty/error/model-status/quota states.
- Screen specifications for Chat, Projects/Control Center, Agent Network, model/provider status, Task Queue, Settings, pairing and Backup/Recovery.
- Design may not change Core behavior, owner authority, permissions, cryptography, database schemas, Bridge protocols or security/approval boundaries.

### Assignment rules

- Before assigning a design package, register its canonical hierarchical WBS executable leaf in the execution ledger, map it to a Program 150 step or an explicitly owner-approved cross-step task, and record its issue, executor, exact allowed path, dependencies, base SHA, branch, acceptance and tests. Reservation must precede edits.
- One helper = one active bounded assignment. A blocked helper does not self-select another task; the coordinator assigns a distinct design package.
- The design packages in issue #672 have separate platform/component ownership and non-overlapping files or document sections.
- The design foundation/tokens precede dependent visual specifications. A package may begin only when its declared predecessors are ready; information architecture/wireframes may proceed independently if the issue explicitly marks visual tokens as pending. No duplicated edits or competing source-of-truth files.
- If the global priority gate permits DESIGN, first resume the lane's retained DESIGN package with its named executor only when its declared predecessors are ready. If any declared predecessor is pending, preserve the reservation and mark `BLOCKED_DEPENDENCY`; do not start any part of that leaf. A genuinely independent scope must be registered as a separate WBS leaf with no dependency on the pending predecessor, its own exclusive path and acceptance; never bypass the original leaf's predecessor order. Never give one helper a second active package. Otherwise retain the blocked package and its next unblock action; do not mislabel a dependency block as an owner/permission/security blocked cycle. Create a replacement package only when no retained package exists or it has been closed by a verified `DONE` or authorized terminal `CANCELLED` or `SUPERSEDED` transition; clear the active assignment and release its file reservation on closure while retaining WBS history. Record a blocked cycle only for a genuine owner, permission or security boundary, naming the blocker, its owner and the next unblock action. Do not duplicate an assignment, fabricate a deliverable or violate dependency order.
- Each package has its own branch and focused PR and must follow `docs/engineering/PR_SIZE_AND_MERGE_POLICY.md`: target 50–150 changed lines, up to 5 files; 151–200 lines only for one coherent independently testable unit and up to 5 files; up to 200 lines across 6–10 files only with written owner/integrator approval before implementation begins; 201–300 lines only with written justification and explicit owner/integrator approval before implementation begins and limited to 5 files unless a separate file-count exception is also approved. If both limits are exceeded (201–300 lines and 6–10 files), one written pre-implementation approval must satisfy both conditions; over 300 lines or 10 files must be split. Tests and required documentation count toward the limits.
- When the original lane becomes actionable again (for example, review requests a code correction), the coordinator pauses or hands off the active design package before reactivating the original assignment. The helper never holds two active assignments. Preserve the design package's file reservation during pause/handoff; on terminal closure as DONE, CANCELLED or SUPERSEDED, explicitly release its file reservation while retaining its WBS history and recording any replacement ID.
- Design proposals require owner review before implementation lanes treat them as accepted. A mockup or design document is not implementation completion.
- The coordinator still owns cross-lane intake, deduplication, review, CI, merge sequencing and post-merge verification.

This rule applies whenever a lane would otherwise be idle for a cycle. It does not authorize parallel work on conflicting files or weaken the dependency order of P1 Core, P2 Backup & Recovery, P3 Bridge/Desktop.

## 13. Three-pass non-response escalation and design reassignment

- A coordinator pass is one completed eleven-workstream reconciliation cycle in which the assigned executor receives a concrete task, the current blocker/acceptance evidence is made available, and the coordinator checks for a substantive response or a new verifiable artifact.
- A substantive response means a code/document change, commit, review that resolves or precisely answers findings, a completed required check with inspectable logs, or a concrete blocker report with evidence and a next action. A bot status ping, reaction, repeated promise, unchanged PR head, or comment that does not address the requested work is not a substantive response.
- After THREE consecutive coordinator passes with no substantive response, the coordinator records the three pass dates/evidence and automatically transfers the task to GLAFIRA or another available qualified executor. The original bot/helper is removed from active ownership; preserve its branch/PR and history, but do not wait for it or permit overlapping edits.
- The replacement executor first checks the exact current main SHA, WBS reservation, dependencies, changed files and existing work. It then takes ownership in a dedicated branch and continues from the last verified state; no work is discarded or duplicated.
- After transfer, rescan the full ready-work queue. Assign the returning helper the highest-priority eligible implementation, validation, intake, review, merge or post-merge task available. Use GLAFIRA DESIGN only when no equal- or higher-priority ready task exists; any design package must have its own WBS leaf, issue, branch, allowed files, acceptance criteria and reservation. It must not overlap another active design reservation or replace the original implementation task's status.
- If the original executor responds after transfer, it must stop editing the transferred implementation. It may contribute review evidence only when explicitly requested by the coordinator.
- A genuine external dependency, unavailable permission, owner-only acceptance or infrastructure outage is a BLOCKED state, not proof of laziness. The coordinator still transfers actionable work where possible and records the exact blocker; design fallback is assigned only if no higher-priority ready task exists.
- This escalation rule does not weaken dependency order, exact-head CI, review, owner approval, physical-device acceptance or merge gates. No direct merge to main is authorized by the transfer itself.

## 14. Canonical reconciliation — owner authority, reservations, batch dispatch and recovery

This section is the controlling clarification wherever earlier wording in this file, the completion plan, WBS standard, ledger, helper instructions or dispatcher guidance conflicts.

### Owner authority and priority

- The owner alone sets or changes priorities, directly assigns/reserves work, approves cross-priority exceptions, overrides assignments and stops work. GLAFIRA is the operational coordinator and performs queue reconciliation, selection and dispatch within the owner's current decisions. Neither a helper nor Project Dispatcher may assign work independently.
- The complete current owner-approved order is: **P1 Core → P2 Backup & Recovery → P3 Bridge / Windows Desktop-Hub / Android client integration → P4 iOS and specialist-agent feature work → P5 Token/GCU implementation**. Android and Windows Desktop are the primary runtime surfaces, but neither client feature work nor Bridge/Desktop integration displaces Core or Backup. Within P3, Bridge protocol/Hub host prerequisites precede dependent Android pairing/client work; independent Android UX work is eligible only after Core and Backup dependencies are clear. Token/GCU remains non-issuing and lower priority. Workstream 11 is cross-cutting intake/integration, not a product priority; it may perform the required review/CI/merge/post-merge action for an eligible higher-priority item before lower-priority implementation.
- A stale P0/P1/P4 ranking in an engineering dispatcher document is subordinate to this current owner-approved order until the owner changes it. The coordinator records the exact owner decision and its date when changing priority.

### Complete ready-work reconciliation

- Before every assignment, inspect both the engineering dispatcher Action Pool and the Workstream 11 helper-intake/integration pool, plus issues, PRs, review requests, branches, reservations, CI failures, queued/running jobs and post-merge actions. An Action Pool item remains actionable even if it has no issue, PR, branch or ledger reservation yet; register it before dispatch.
- The dispatcher is evidence only for PR/CI state. It is not the canonical queue, selector, reservation service or assignment authority. Workstream 11 is an intake/reconciliation view over existing GitHub/WBS records, not a second persisted runtime queue or Core authority.
- Dispatch the highest-ranked dependency-ready item under the owner priority order. Do not send a helper to DESIGN while equal- or higher-priority implementation, validation, intake, review, merge or post-merge work is ready. A lower-priority item may be selected only when no higher-priority eligible item exists and the assignment is recorded as such.

### Atomic reservation and single-flight dispatch

- The canonical reservation ledger is the append-only ledger on protected `refs/heads/main`. A reservation is not active and no work may be dispatched until its reservation record is merged into the current mainline ledger.
- Reservation integration is single-flight coordinator procedure, not repository-enforced compare-and-set: allow only one reservation merge at a time. Before each merge, read the exact current Main SHA and full ledger; reject stale candidates, reconcile their base and ownership, then validate the exact merge candidate. After each merge, reread Main and rescan every open reservation before dispatching the next. If Main advances unexpectedly, a privileged bypass occurs, or concurrent merges are detected, stop all reservation merges, enumerate affected PRs, reconcile full ledgers and exact base/head SHAs, resolve collisions and rerun validation before resuming. A reread is not an atomic mutex and must never be described as one.
- Reservation commits use a single-flight coordinator procedure: one reservation/integration merge at a time; after each merge, re-read main and scan for duplicate WBS leaf IDs, cross-parent Work Item ID collisions, conflicting executor assignments and file/behavior ownership before the next reservation or dispatch. Repeated Work Item IDs across child leaves of the same registered parent are valid references to one parent task, not duplicate task identities. A stale branch or a green check on an old base is not a reservation. The current GitHub ruleset `Protect main` (27810315) enforces non-fast-forward protection and required status contexts, but its strict-check policy is false, it has no merge queue, and privileged repository roles can bypass it. Therefore the single-flight reservation gate is currently a coordinator/owner procedure, not a repository-enforced mutex: if an owner bypass, concurrent merge or unexpected Main advance occurs, stop dispatch, re-read the ledger and reconcile before proceeding. Do not claim the ruleset alone provides atomic reservation.
- The reservation record must identify the canonical WBS executable leaf, owner-approved cross-step mapping where applicable, Work Item ID, predecessor(s), accountable executor, independent reviewer, exact allowed files, branch, base SHA, acceptance and status. File ownership is scoped to the listed paths/behavior; recording a ledger entry does not reserve the entire ledger file against unrelated append-only reservations.

### Durable handoff and lost acknowledgement

- Persist every delivery transition in the ledger/assignment record: `RESERVED_NOT_DISPATCHED`, `DISPATCHED_AWAITING_ACK`, `DISPATCH_ACKNOWLEDGED`, `SUSPENDED`, `TRANSFERRED`, and terminal `DONE`, `CANCELLED` or `SUPERSEDED`. Each transition records actor, timestamp, exact task/WBS identity, generation/fencing token, recipient and evidence.
- For `RESERVED_NOT_DISPATCHED`, resume the same reservation or first record an authorized terminal `CANCELLED` or `SUPERSEDED` transition with reason and replacement ID (if any); only then release it. A reason-only release is not permitted. For `DISPATCHED_AWAITING_ACK`, do not blindly retry, release or reassign: first reconcile with the recipient. If the recipient cannot be reached, revoke its assignment lease/capability and advance the monotonic fencing generation in the canonical record; all subsequent writes from the old generation must be rejected. Only after revocation/fencing is durably committed may a replacement receive the work. An ACK alone is not proof of stop; it must identify the exact assignment and generation.
- Delivery retries are idempotent and retain the same assignment identity/idempotency key. Never create a second active assignment while the first generation remains valid. An unresolved or unknown handoff remains BLOCKED/IN_FLIGHT, not silently released.
- A coordinator restart must resolve every nonterminal delivery state from the durable record before issuing new work. Recovery is idempotent; repeated reconciliation cannot create duplicate assignments.

### One active assignment, transfer and DESIGN fallback

- Each helper has at most one active bounded assignment. A planned successor is not an assignment. Before a blocked assignment is suspended or transferred, record its original status and blocker, transfer its exclusive reservation, and fence the former executor from editing. Only then may the replacement receive one new item.
- After three consecutive completed coordinator passes without substantive, verifiable progress, GLAFIRA may take over the actionable implementation task; any substantive response resets the consecutive-pass count. Preserve the original task's status and history; the returning helper must stop editing it. The helper receives a distinct DESIGN assignment only after the transfer is complete and only if it has no other active assignment.
- A helper that takes over a transferred task must not also receive a DESIGN fallback or a second global-ready task in the same cycle. Re-evaluate its slot only after the transferred task is completed or formally suspended/handed off.
- Keep reservations while work is active, blocked, suspended or transferred. Release a reservation only after verified `DONE` or authorized terminal `CANCELLED`/`SUPERSEDED`; record the reason and replacement ID for the latter two. Never release merely because an executor missed an ACK or a task is temporarily blocked.

### Eleven-workstream cycle and build serialization

- Every cycle reconciles all eleven workstreams, but the 3–5 leaf target is aspirational and never a quota. Count only genuine executable leaves. Record numeric counts of planned, started, DONE, blocked, in-review, CI-passed, merged and post-merge-verified steps per lane; sub-actions are evidence within a leaf, not extra steps.
- Work may proceed concurrently only for independent leaves with separate WBS IDs, executors, branches and non-overlapping files/behavior. **Global cross-PR build serialization is currently NOT IMPLEMENTED.** Inspection of current Main found Android concurrency keyed by PR number, iOS keyed by ref, and no workflow-level concurrency on Windows Agent/deployment/Desktop Hub/UI workflows. These groups permit the same lane to run across different PRs. Until a durable non-dropping FIFO queue/lock is implemented and verified, global build serialization remains BLOCKED; do not claim it is enforced or schedule overlapping platform build lanes. A separate tracked CI queue task, issue #744, is required; it remains BLOCKED and unreserved until a WBS leaf and exact-base reservation are approved. GitHub Actions concurrency with one pending slot is not sufficient if it can replace/drop earlier pending runs.
- A leaf reaches DONE only after acceptance, independent review of the exact head, exact-head CI, authorized merge and post-merge checks. A PR, comment, started job, skipped job or partial green suite is not DONE.

### PR-size exceptions — one consistent approval deadline

- The binding size policy is `docs/engineering/PR_SIZE_AND_MERGE_POLICY.md`. Any ordinary 201–300-line exception requires written owner/integrator approval **before implementation starts**; approval at PR submission is too late. More than 300 changed lines must be split, subject only to a specific written owner-authorized exception recorded under Section 9 for its named PR and existing scope.
- The five-file limit is independent of line count. A file-count-only exception for 6–10 files and no more than 200 changed lines requires written approval before implementation, a single coherent change, exact file list and reason. A 201–300-line exception is limited to 5 files unless a separate file-count exception is also explicitly approved; if both limits are exceeded, one written pre-implementation approval must satisfy both exception conditions. More than 10 files or more than 300 changed lines must be split.
- All mandatory review steps, design fallback instructions and branch guidance must use these same deadlines and limits. No local wording may weaken or delay the binding approval gate, except where the binding policy records a specific Section 9 owner-authorized exception for a named PR and existing scope.

**One-time owner-authorized exception (2026-12-01):** PR #843 (`fix/dispatcher-graphql-streaming-20261128`) is explicitly exempt from both the changed-line and changed-file size ceilings in this document and takes precedence over the ordinary split and pre-implementation approval rules above. Do not require it to be split, reduced, or rejected on size grounds. This exception applies only to the existing PR #843 and its current Dispatcher repair scope; it does not waive correctness, security, independent review, exact-head CI, dependency, or merge gates, and it grants no exception to any other PR.

**Immutable approval baseline (2026-12-01 09:05:48 UTC):** The owner-authorized size waiver is pinned to the exact diff from base `4701c2926607ff0494b097a3030e32a8beee7bff` through approved head `b6c24831eac0f53d8d44fac19853f444e0721b0e` (five changed files, 441 changed lines). These SHAs define the approved revision; the mutable branch name is not the approval boundary. No later commit, even to one of the same five files, inherits this size waiver automatically. A later revision may receive an extended waiver only through a new explicit written owner approval naming its exact base SHA, head SHA, changed-file/line scope, and reason. Until then, assess later changes independently under the ordinary size policy. All correctness, security, review, exact-head CI, dependency-order and merge gates remain mandatory.


### Dispatcher repair evidence — PR #843 — 2026-12-02

- The Actions fallback inventory now validates each REST response page before projection. Missing or malformed `workflow_runs` envelopes, invalid run identities/status/timestamps/URLs, malformed PR associations, and staged row-count mismatches fail closed without partial output. Regression fixtures cover a valid response, null PR associations, an API error envelope, and a non-array `workflow_runs` value. Implementation: `a266a25bd55228f344199bb3706dbee0f5875142`; fixture: `0a32a89da0d3f028e43db886fd9640f0b790b549`; fixture newline correction: `ca6de158d0760105157ad859ca89b6b6c3788536`.
- Missing exact PR/head/base matches are explicitly scoped to the newest 1,000 Actions runs, rather than implying a repository-wide absence. Implementation and fixture expectation update: `c77b5fe41ffbd477b6cd61f5f8d778ffb7fd43a5`.
- Focused local jq 1.7 schema checks passed. The embedded GitHub Actions workflow fixtures have not yet run on the current PR head; no exact-head CI pass is claimed.
- These notes stay in this already-approved changed path. The execution-ledger file was restored to the PR base to avoid silently expanding the approved five-file set.

- Follow-up compatibility check: the REST workflow-run schema accepts all documented run states (`queued`, `in_progress`, `completed`, `waiting`, `requested`, `pending`) rather than rejecting valid waiting/requested/pending runs. Implementation: `5644cbd1e26b0c89cc2d94a107bf4d7d1246a638`; regression fixture: `c8a8892845afc3f233046db7c9b24b104b1d40c4`. Focused jq 1.7 validation including `waiting` passed locally; full workflow remains unrun.

- Follow-up PR GraphQL schema hardening: each open-PR node must now have an integer positive PR number, a string title, and an HTTPS URL before it can enter the inventory. This prevents fractional IDs and malformed/missing render fields or non-HTTPS links from being accepted as valid inventory rows. The validator deliberately permits HTTPS fixture hosts so tests do not depend on production hostnames. Commits: `c9b360df2bcc7a822331978eb7353b73adfe4a99`, `0ec0325aeed43ce34a5e92fb389ca56b27fc1ea7`. Focused local jq checks and full embedded workflow tests remain pending.
- Regression fixtures added to the embedded Dispatcher test suite for fractional PR numbers, missing titles, and non-HTTPS URLs. Each fixture asserts fail-closed rejection before any nested status-check request and verifies no partial inventory is emitted. Commit: `2d6bc26ebff5b8ced220b5037e4f1a3ad714d311`. Local jq 1.7 checks passed for valid HTTPS fixture acceptance and all three rejection classes; the full embedded workflow test suite and exact-head Actions CI are still pending.

- Additional GraphQL PR URL validation: the prior HTTPS-prefix check accepted an empty authority (for example, `https:///1`). The validator now requires a non-empty host-like authority, and the embedded invalid-node fixture loop includes this malformed URL case. Focused local jq 1.7 checks passed for a valid HTTPS fixture URL and rejected empty-authority, hostless-query, and HTTP URLs. Workflow fixture execution and exact-head Actions CI remain pending. Implementation and fixture commits: `ab5314bbd05251ca0fe490476ae745cdbbd60ee4`, `a1c02ec70bd75661913ba7d6b3e23386b568c6ef`.

- Follow-up URL-host syntax check: the non-empty HTTPS authority validation was tightened to reject malformed host labels (leading/trailing hyphens and empty labels), not merely an empty authority. The embedded invalid-node loop now includes `https://-invalid.example/1`. Local jq 1.7 checks accepted valid example, localhost and port-bearing HTTPS URLs and rejected empty authority, leading/trailing-hyphen labels, empty host labels and HTTP. The full embedded workflow suite and exact-head Actions remain pending. Implementation: `15a09bab4dbf0ee9539a0c8a0fb12b4bfb4c7109`.
