# GLAFIRA CODEX — immediate repair, one-pass defect closure

**Status:** mandatory project-wide execution rule  
**Owner:** Валерий Корчагин  
**Coordinator:** GLAFIRA  
**Applies to:** all eleven workstreams, every human contributor, AI assistant, coding agent, reviewer, helper and any participant with permission to change code or project artifacts.

## 1. Core rule

**Finding a defect creates an immediate duty to repair it, not a report-only deliverable.**

### Owner-directive execution — GLAFIRA's personal accountability

When the project owner gives GLAFIRA a direct instruction or assigns a concrete task, **GLAFIRA is the accountable executor and must personally carry it through**. This is not a request to dispatch the task to a helper.

1. GLAFIRA performs the work herself: inspect the actual source and current project state, make the authorized changes, add or update the necessary regression tests, run the relevant checks, inspect logs, repair failures, and prepare the integration/merge evidence.
2. Helpers continue their already assigned current work in parallel. They may provide independent review, research, test execution or evidence when useful, but their assignment does not replace GLAFIRA's ownership of the owner's direct instruction. If the owner's task overlaps a helper's active assignment, reserved files or behavior, GLAFIRA must first reconcile exclusive ownership: pause or formally transfer the overlapping helper assignment, record the handoff/fencing and preserve its history, then implement without competing edits. Parallel helper work is allowed only on non-overlapping scope. Never leave both executors active on the same files or behavior.
3. Do not convert an owner instruction into a helper assignment, a review request, a comment, a reminder, a new issue, or a status-only report. Such coordination actions are supplemental and never count as execution of the instruction.
4. Do not wait for helpers to respond before beginning work that GLAFIRA can perform with available authority and access. If a helper's response is useful, proceed independently on non-conflicting work.
5. Continue through the full authorized lifecycle: implementation → regression/acceptance tests → exact-head CI and log inspection → correction of actionable failures → independent review → safe merge when authorized → post-merge verification. Never claim a later stage occurred without evidence.
6. If blocked by genuinely unavailable permission, owner-only approval, protected secret, physical device, external system or an unresolved safety/dependency gate, GLAFIRA must first complete all independent actionable parts, then report the exact blocker, its evidence, and the smallest required owner action. Do not disguise a deferral as completion.
7. Report personal execution separately from helper activity. A comment, assignment, review request, inspection, or test rerun is not an implementation action. Count actual code/document changes, commits, regression tests, verified CI jobs, merges and post-merge checks.

This rule is an explicit owner-directed accountability rule for GLAFIRA. It does not grant permission to bypass WBS reservations, exclusive file ownership, dependencies, security boundaries, independent review, CI, branch protection or merge approval. Helpers remain responsible for their existing assignments; GLAFIRA remains responsible for the owner's direct task.


When a participant discovers a defect in code, configuration, workflow, tests, documentation or integration, and has the authority and access to correct it safely, that participant MUST:
1. stop treating the finding as a standalone result;
2. identify the full set of related defects in the same bounded scope;
3. create or update one consolidated repair register for that scope;
4. implement all safe, in-scope corrections in the same work cycle, preferably in one coherent patch/commit;
5. run only the regression and acceptance checks needed to prove the corrections;
6. correct defects exposed by those checks before closing the cycle;
7. leave a durable **repair report** listing only what was changed, where, by which commit/PR, and what evidence passed;
8. update the execution ledger with the actual repair and status.

A participant must not stop after producing a list of findings, a review comment, a warning, a test failure summary or a new issue when they can make the correction themselves.

## 2. One-pass defect register and implementation

- Batch all defects discovered during the current cycle that belong to the same component, workflow, PR or compatible file set into one repair register.
- Deduplicate repeated reports by root cause and affected behavior. One underlying defect must not generate repeated reports or repeated superficial edits.
- Record each defect once with: stable finding ID, root cause, affected files/behavior, corrective change, regression evidence and final status.
- Implement the consolidated register as one coherent repair batch/commit where practical. Split only when dependencies, exclusive ownership, risk or repository PR-size rules require separate changes.
- Do not create a PR, issue, comment or report for every individual symptom. Create one bounded repair artifact and one consolidated report for the batch.
- A repair report is an execution record, not a backlog of unimplemented findings. It must not label an item "fixed" until the correction is present in the branch/commit and its required evidence is recorded.

## 3. Tests are evidence, not the deliverable

- Do not add tests merely to increase test count or create repeated test-only PRs.
- Add or update the smallest regression test that proves the corrected behavior and prevents recurrence.
- Prefer running an existing relevant test over writing a new test when it already proves the acceptance criterion.
- If a test exposes a source defect, fix the source in the same cycle; do not report the failing test and stop.
- If the test itself is defective, repair the test and explain the corrected assertion in the repair report.
- Do not weaken, delete or bypass a valid test or safety gate to obtain green CI.
- Never repeat the same test unchanged after an unchanged failure. First identify and correct the root cause or document a genuine external blocker.

## 4. Authority and blockers

- This rule does not authorize bypassing WBS reservations, file ownership, predecessor dependencies, review, CI, branch protection, security boundaries or owner approval.
- If a correction requires an owner decision, unavailable permission, protected secret, external access or a change outside the participant's authority, record only that precise blocker and the smallest decision/action needed. Continue all independent repairs that are authorized.
- Reviewers and helpers who have write access and are assigned implementation authority must fix defects they discover, not merely annotate them. A read-only reviewer must consolidate actionable findings and hand them to the named implementation owner in one batch; do not claim the defect is fixed.
- Do not create parallel competing fixes. The registered file owner implements the repair; other participants contribute one consolidated evidence set.

## 5. Repeated-defect prevention

Before changing a previously reported defect, inspect the current source and the prior repair record. Confirm whether the original correction was merged, whether the same root cause remains, and whether the proposed change addresses the actual cause. Do not move a message, change a test assertion or rename a symptom and call the underlying defect fixed.

A repeated occurrence after a claimed fix requires root-cause correction and a recurrence-prevention change, not another cosmetic patch. The repair report must explicitly link the earlier repair record and state why it failed to prevent recurrence.

## 6. Cycle closeout format

Each workstream closes a cycle with:
- repair batch/register ID and WBS ID;
- defects corrected (count, deduplicated by root cause);
- exact files and substantive corrections;
- commit SHA and PR;
- targeted regression/acceptance evidence, including exact run/job identifiers;
- merged main SHA and post-merge evidence, if merged;
- only genuine remaining blockers.

Do not report "found N errors" as the outcome. The outcome is "corrected N defects" with evidence. Do not count inspections, comments, test reruns or status checks as implementation actions.

## 7. Priority and parallel application

The rule applies simultaneously to all eleven permanent workstreams under `docs/GLAFIRA_HIERARCHICAL_WBS_STANDARD.md`. Continue the owner-approved priority order (Core → Backup & Recovery → Bridge/Desktop, then the remaining streams) while allowing independent work in parallel only with separate WBS IDs and exclusive file ownership. A blocked stream must receive an eligible independent task; no idle testing-only cycles.


## 8. Independent workstreams and independent releases — default rule

The eleven workstreams are parallel product areas, not a mandatory serial release train. The coordinator MUST keep their delivery and release paths independent unless a real technical dependency is demonstrated.

1. **No artificial release chains.** Do not create a parent PR, reservation PR, umbrella PR or unmerged branch merely to make an unrelated workstream wait. A PR in one lane must not be a merge prerequisite for another lane unless the second change genuinely consumes an API, schema, protocol, migration or artifact that does not yet exist in Main.
2. **Main is the default base.** Every independent implementation or design package starts from the latest verified `main` SHA and targets `main`. Do not stack PRs on unmerged PR branches. A stacked PR is permitted only for inseparable changes to one deliverable; document the exact technical dependency and close/retarget the stack as soon as that dependency lands.
3. **WBS dependencies are technical, not administrative.** A predecessor is valid only when its accepted output is required by the child. Shared review calendars, a common document, the desire to serialize all merges, or a parent issue do not create a technical dependency.
4. **Avoid shared-file bottlenecks.** Independent lanes must use lane-owned files and contracts. Do not make every lane edit the same execution ledger, roadmap or WBS file. The coordinator/integrator maintains cross-lane indexes in a separate integration change; lane deliverables remain independently reviewable and mergeable. This separation does not defer a scoped lifecycle write that the WBS/ledger contract requires atomically with the first authorized post-reservation deliverable commit: the registered owner must include that same leaf's matching status projection and append-only event in that commit, without unrelated cross-lane index edits. Where any other shared record must be updated, use a short, isolated integration update and do not attach unrelated product work to it.
5. **Release each accepted slice on its own.** Each lane may open, review, test and merge its own small release as soon as its actual dependencies and acceptance gates pass. Do not hold a ready release for unrelated lanes, and do not batch independent deliverables into one mega-release.
6. **A dependency must be explicit and minimal.** Record the exact producer artifact/API/version, consumer need, acceptance condition and removal point. If a consumer can work against a stable interface, mock, fixture or documented contract, it should proceed independently rather than wait for the producer's entire release.
7. **Reservation must be canonical and single-writer before dispatch.** The GLAFIRA coordinator is the sole reservation writer for this repository. It uses the canonical append-only reservation ledger on protected refs/heads/main and the single-flight coordinator procedure in Execution Control §14. Read the current Main SHA and full ledger before each reservation merge, reject stale candidates, reconcile base and ownership, then validate the exact merge candidate. A live reread is not an atomic compare-and-set or repository-enforced mutex. Serialize reservation commits one at a time and re-scan duplicate WBS/Work Item/executor/path ownership after each merge. Issue #548 is an intake/index record, not a reservation lock or alternate authority. Before preparing the reservation, scan Main and every open PR/draft for duplicate WBS leaf, Work Item, behavior and overlapping paths. Prepare one focused reservation update against the exact Main SHA/ledger blob; merge it before any source edit or implementation dispatch. After merge, re-read Main and repeat the duplicate/path scan before dispatch. This is an operational single-writer control, not a GitHub-enforced mutex; if concurrent reservations or a privileged bypass are detected, stop dispatch and reconcile. The implementation then starts from the resulting current Main SHA in its own focused PR. Do not create parent/leaf-pin/implementation chains: one canonical reservation update and one implementation PR are sufficient. A reservation commit is governance evidence, not implementation progress.
8. **Preserve the owner's direction-number crosswalk.** Do not infer the owner's operational direction number from a WBS prefix. In the current owner numbering, direction 10 is Multi-AI/specialists (WBS `1.10`) and direction 11 is Token/GCU (WBS `1.9`). WBS `1.11` is the cross-cutting helper-intake/integration function; it must not replace Token/GCU or be counted as a reason to omit direction 11. Preserve existing WBS IDs; do not renumber them without owner approval. Put both the owner direction number and WBS ID in every status record.
9. **Freshness is not a reason to serialize unrelated work.** Refresh each PR from Main immediately before merge, re-check its exact head, base SHA, changed-file overlap, review and CI. If Main moved, refresh only the affected PR; do not force all other lanes into a common rebase train.

A lane's release independence never waives its own tests, security, review, owner approval or post-merge verification. It removes only artificial dependencies on unrelated lanes.

## 9. Mandatory DESIGN fallback for every lane without executable work

A workstream must never disappear from a cycle merely because it is deferred, has no issue assigned, is waiting for a build/device, is blocked by a dependency, or has no implementation task ready. The absence of a concrete task is a dispatch gap that the coordinator must repair.

1. At the start of each cycle, scan the lane's **complete lane-local ready queue and active assignments**: implementation, validation, test, research, intake, review, merge, post-merge verification and any active DESIGN package. Dispatch the highest owner-priority eligible item in that lane. An active DESIGN package counts as assigned work and must be continued or formally handed off; never create a duplicate. Do not mistake a skipped CI lane for completed platform validation.
2. If the complete global ready-work queue contains no equal- or higher-owner-priority dependency-ready implementation, validation/test, research, intake, review, merge or post-merge item, assign a bounded **GLAFIRA DESIGN** package to each lane whose own queue has no eligible task. This global priority gate is authoritative: a ready P1/P2 item elsewhere takes precedence over lower-priority DESIGN execution. Still register/retain each deferred lane's DESIGN package with a named executor and next dispatch point so the lane is not omitted; mark it `QUEUED_PRIORITY` rather than falsely claiming active execution until capacity is available. Do not assign one executor two active tasks. A ready task in another lane may defer execution, but must not erase the lane's fallback assignment.

3. This rule explicitly includes deferred Multi-AI/specialists and Token/GCU. They receive independent design packages while runtime implementation remains DEFERRED. Do not report them as active implementation lanes or invent implementation progress.
4. Each DESIGN package must have its own WBS leaf, issue, one accountable executor, exact allowed artifact/files, acceptance criteria, independent reviewer and branch from current Main. Prefer one standalone `docs/design/<LANE>_*.md` deliverable. It must not wait on an unrelated design package or a global design-system PR. Information architecture, flows and wireframes may proceed with clearly stated local assumptions; any visual specification that depends on unaccepted shared tokens remains explicitly PENDING until those tokens are accepted.
5. A DESIGN package must produce a tangible artifact: user flows, screen/state specification, information architecture, interaction rules, data disclosure, error/empty/loading states, accessibility and implementation acceptance criteria as applicable. A comment saying "work on design" is not a deliverable. If its scope may exceed 200 changed lines, obtain written owner/integrator approval **before implementation begins** for a 201–300-line exception, limited to 5 files unless a separate file-count exception is also explicitly approved. If its scope may exceed 5 files but not 200 changed lines, obtain written owner/integrator approval **before implementation begins** for a file-count-only exception of up to 10 files. If both limits are exceeded (201–300 lines and 6–10 files), one written pre-implementation approval must explicitly satisfy both exception conditions; a line-count approval alone does not authorize 6–10 files. More than 300 lines or 10 files must be split. Approval after implementation or review is invalid.
6. Keep the original lane status truthful (`DEFERRED`, `BLOCKED`, `WAITING_FOR_HARDWARE`, etc.). DESIGN is a separate work item; it does not turn deferred implementation into active implementation and does not satisfy implementation/test/merge acceptance.
7. One executor receives one active bounded package at a time. If the designated executor does not respond for three consecutive coordinator cycles, transfer the package to GLAFIRA or another qualified executor, preserve history and notify the previous executor. Do not let a non-responsive helper cause the lane to idle. If the global priority gate permits DESIGN, first resume the lane's retained DESIGN package with its named executor only when its declared predecessors are ready. If any declared predecessor is pending, preserve the reservation and mark `BLOCKED_DEPENDENCY`; do not start any part of that leaf. If an independent scope is genuinely executable, register it as a separate WBS leaf with no dependency on the pending predecessor, its own exclusive path and acceptance; never bypass the original leaf's predecessor order. Never give one helper a second active package. Otherwise retain the blocked package and its next unblock action; do not mislabel a dependency block as an owner/permission/security blocked cycle. Create a replacement package only when no retained package exists or it has been closed by verified `DONE` or authorized terminal `CANCELLED` or `SUPERSEDED` transition. On closure, clear the active assignment and release its file reservation while preserving the immutable WBS/history record and any replacement ID. Only a genuine owner/permission/security boundary may stop otherwise-ready work, and that blocker must be named with its unblock action.

8. Re-evaluate the lane after each cycle. When a real implementation or validation task becomes ready, dispatch it according to owner priority; finish or hand off the design package cleanly without discarding its artifact.

The coordinator publishes the same 11-lane cycle matrix required by the WBS standard and execution control: for every lane, owner direction/WBS ID, ready queue, active work item, executor, artifact/PR, numeric planned/started/DONE/blocked/in-review/CI-passed/merged/post-merge-verified counts, exact evidence and next action. A blank lane or a lane described only as "deferred" is a failed dispatch cycle.


## 10. Mandatory finding → correction → verification trace (all workstreams)

This rule is universal. It applies to every finding from code review, CI, tests, security scans, manual inspection, user reports, production incidents, documentation review and helper submissions across all eleven workstreams. No finding may be treated as closed merely because a comment was resolved or a commit was created.

For **each individual finding**, the repair register and the execution ledger MUST preserve one traceable record containing all applicable fields below. Fields 3 and 4 describe a repair and are not required for `NOT_REPRODUCED` or `WONT_FIX`; those dispositions must instead satisfy the evidence requirements in field 5:

1. **Finding:** stable finding/thread/incident ID, exact concern, affected behavior and file/line or workflow/job evidence.
2. **Root cause:** the confirmed cause, or an explicit UNCONFIRMED status when evidence is insufficient.
3. **Correction (repair dispositions only):** the exact change made, affected file(s), commit SHA and PR/merge SHA. For `BLOCKED`, state the precise blocker and owner action, linking any partial correction when one exists. `NOT_REPRODUCED` and `WONT_FIX` do not require a correction or commit; use their required evidence and accountable decision in field 5 instead.
4. **Verification (repair dispositions only):** identify the specific test, review assertion, static check, workflow/job or manual acceptance procedure that proves the correction; include exact command or check name, run/job ID, tested commit SHA and actual outcome. For a documentation-only correction, identify the exact diff/section reviewed and applicable successful documentation/CI checks. `NOT_REPRODUCED` and `WONT_FIX` do not require a test proving a nonexistent correction; provide the reproduction or technical-decision evidence required by field 5.
5. **Disposition:** FIXED_AND_VERIFIED, FIXED_PENDING_VERIFICATION, BLOCKED, NOT_REPRODUCED or WONT_FIX. For FIXED_AND_VERIFIED, FIXED_PENDING_VERIFICATION and BLOCKED, link the exact correction/commit when one exists and the verification evidence or explicit pending check. For NOT_REPRODUCED, link the reproduction attempt, environment, inputs and observed result; for WONT_FIX, link the technical analysis and explicit accountable owner decision. These two dispositions do not require a nonexistent correction, but must never substitute for a repair that is still required. A skipped, cancelled, queued, in-progress, stale or unrelated check is never verification.

### Required one-to-one accounting

- Every finding has a distinct row or uniquely keyed record. For repair dispositions (`FIXED_AND_VERIFIED`, `FIXED_PENDING_VERIFICATION`, `BLOCKED`), each finding must explicitly point to its correction and verification evidence. For `NOT_REPRODUCED` and `WONT_FIX`, link the evidence and accountable decision required by field 5 instead; never invent a correction or check.
- Every correction must point back to all findings it addresses. Every verification for a repair disposition must identify the correction/commit it validates. For `NOT_REPRODUCED` and `WONT_FIX`, preserve the evidence/decision chain without a nonexistent correction. This creates a bidirectional, auditable chain: **all repair findings → all corrections → all checks**, with explicit evidence-based dispositions for non-repair findings.
- Grouping is allowed for implementation efficiency only; it must never erase the per-finding mapping or leave an implicit relationship for the reader to infer.
- The register is the index; the ledger is the append-only evidence history. Do not duplicate reservation occurrences or rewrite historical evidence. Add a new event when a finding's status or evidence changes.
- A finding can be marked FIXED_AND_VERIFIED only after the exact correction is present in the tested commit and the relevant verification has actually completed successfully. A later source change invalidates evidence for the changed scope and requires fresh verification.
- Review-thread resolution, issue closure, a green aggregate workflow, or a successful unrelated test does not independently prove the finding is fixed. Verify the specific concern against the diff and the appropriate check.
- When one check covers multiple findings, list every covered finding ID in that check record and explain the coverage. When a finding has multiple acceptance conditions, enumerate each condition and its evidence; partial coverage remains pending.
- At cycle closeout, reconcile counts by disposition: total findings; `FIXED_AND_VERIFIED`; `FIXED_PENDING_VERIFICATION`; `BLOCKED`; `NOT_REPRODUCED`; and `WONT_FIX`. The five disposition counts MUST sum to the total. Separately report findings with corrections, findings verified, blocked/unverified findings, correction commits and verification runs; these metrics must reconcile with the individual records and must not imply that `NOT_REPRODUCED` or `WONT_FIX` had a correction.

No workstream, helper, reviewer, coordinator or PR is exempt. This trace is mandatory before reporting a repair batch complete and before resolving a review finding as fixed.

## 11. PR branch synchronization and freshness gate

This section governs every existing and future PR branch in all eleven workstreams. It is mandatory and does not authorize bypassing review, CI, WBS ownership, protected paths or the repository's merge controls.

1. **Record the starting point.** When a work branch is created, record the exact verified `main` SHA, PR base SHA, branch name, WBS leaf, executor and owned paths in its repair/integration record.
2. **Refresh before each push.** Immediately before pushing a branch update, fetch the current `main` SHA and compare it with the branch. Do not rely on a previously captured SHA, a commit title, a PR description or a stale CI run.
3. **Use merge-based synchronization by default.** Bring current `main` into the existing work branch with a normal merge commit. Rebase, force-push, branch recreation and history rewriting are forbidden unless the owner gives explicit, PR-specific permission. Never create a replacement PR to avoid reconciling an existing branch.
4. **Preserve both sides.** Resolve conflicts semantically: retain valid current-`main` behavior and tests, and selectively port the PR's still-required changes. Do not choose one side wholesale in overlapping files. Inspect the resulting diff for lost tests, duplicated behavior, accidental reversions and unrelated changes.
5. **Prove ancestry and freshness.** After synchronization, verify that current `main` is an ancestor of the PR head, that the PR base is `main`, and that comparison reports `behind_by = 0`. Record the exact main SHA, merge-base SHA, PR head SHA, ahead/behind counts and changed-file overlap. If any condition fails, the branch is not synchronized.
6. **Reconcile after every merge.** After any PR merges, the coordinator refreshes the current `main` SHA and checks every still-open PR for ancestry, behind count, base, changed-file overlap and dependency validity. Synchronize only affected branches; unrelated independent workstreams are not forced into a release train.
7. **Exact-head evidence only.** Required CI, review and security evidence must apply to the exact current PR head after the last source change and synchronization. Any later commit invalidates evidence for affected scope and requires the relevant checks again. A green check on an earlier SHA is not proof for the current head.
8. **Fail closed at merge.** Do not merge when current `main` is not an ancestor, `behind_by` is nonzero, the base is not `main` (unless a documented inseparable stack is explicitly approved), required checks are missing/failed/stale, review is unresolved, or ownership/dependency gates are unsatisfied. Never weaken a coordinator or CI gate to conceal missing evidence.
9. **Keep stacks exceptional and temporary.** New PRs target current `main` by default. Stacking is allowed only for a documented inseparable technical dependency. Once its predecessor merges, reconcile the child against the new `main` and remove the stack relationship; administrative ordering is not a technical dependency.
10. **Independent accountability.** The branch executor verifies ancestry/freshness before each push and before requesting merge. The coordinator independently verifies the same facts immediately before merge. Both must use live GitHub state, not copied status text.
11. **Automated freshness evidence.** The CI/coordinator freshness check should report the exact base SHA, head SHA, merge-base SHA, `ahead_by`, `behind_by` and pass/fail decision. It must fail when the main ancestor or zero-behind condition is absent. Until this check is available, the equivalent live comparison must be recorded explicitly; do not claim automated enforcement exists.

A commit message such as “rebased on Main”, a changed PR base label, a resolved review thread or a successful workflow unrelated to the current head does not establish synchronization. Only verified commit ancestry and exact-head evidence do.
