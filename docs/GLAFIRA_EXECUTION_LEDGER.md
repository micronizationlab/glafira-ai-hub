# GLAFIRA execution ledger

This is the append-only execution journal required by `docs/GLAFIRA_EXECUTION_CONTROL.md`. It records reservations, code changes, builds, merges and evidence. The numbered acceptance plan remains in `docs/GLAFIRA_150_STEP_COMPLETION_PLAN.md`.

## Baseline checkpoint — 2026-11-24

- Repository: `micronizationlab/glafira-ai-hub`
- Main SHA observed before this governance change: `f2b5e4b087d4f2357e0354ec0cc56c228c0ed1ec`
- Control issue: #548
- Governance branch: `governance/program-150-single-source-of-truth`
- Prior plan file blob: `af9319fe6b0aa221fb33175407e40272aa16eb06`
- Prior plan header referenced `b34c831c024b9db6157f3dea7fdfa9d9b650d337`; this mismatch is an explicit reconciliation task.
- The plan contains 200 numbered entries: 1–150 are the original program; 151–200 are extensions. The last literal checkbox audit found 27 checked in 1–150 and 27/200 overall. This is historical until revalidated against current main; no automatic completion claims.
- PR #410: closed, not merged; frozen source-only. Never reopen or push to it.

## Work-item registry

| Work Item ID | Step | Owner | Scope | Status | Evidence / next action |
|---|---|---|---|---|---|
| GLAFIRA-CODEX-W01 | `1.7.1.1.1.1.1` | GLAFIRA | Project-wide immediate repair-on-discovery Codex; all eleven workstreams and all write-enabled helpers | MERGED | Append-only transition event recorded below: PR #761 merge commit `c40cc0033e65b3df74f53e846e331e685c59d05f`; PR #783 Main SHA `eed7a9c4aeee721ed6ff04e35ed2f94813a87eef` is a separate accountability amendment; `docs/GLAFIRA_CODEX.md` |
| GLAFIRA-GOV-WBS-W01 | `1.7.1.2.1.1.1` | GLAFIRA | Required strict-Main WBS reservation uniqueness PR check, parser and regression fixtures; no legacy Program 150 mapping | RESERVED | Issue #736; refreshed reservation PR; implementation paths reserved below; implementation blocked until reservation merges and exact Main is reread |
| GLAFIRA-GOV-W01 | Governance | GLAFIRA | Establish this control, update helper instructions and reconcile plan baseline | IN_PROGRESS | Branch `governance/program-150-single-source-of-truth`; PR to be opened after doc consistency check |
| GLAFIRA-S016-W01 | 16 | GLAFIRA | Core failure-injection matrix | BLOCKED | First refresh exact current-main tests/PRs; do not duplicate already merged failure-injection coverage |
| GLAFIRA-S017-W01 | 17 | GLAFIRA | Provider outcome classification and no blind replay | BLOCKED | Inspect current AiProviderClient/outbox and existing merged PRs before editing |
| GLAFIRA-S018-W01 | 18 | GLAFIRA | Durable result outbox + explicit ACK | BLOCKED | Compare Core, Desktop Bridge and Agent outboxes; one canonical contract per authority |
| GLAFIRA-S020-W01 | 20 | GLAFIRA | Persistent owner grants and approval binding | BLOCKED | Inspect current grants, owner session and approval stores |
| GLAFIRA-S024-W01 | 24 | GLAFIRA | Encrypted memory schema v13, Keystore crypto, project-deletion intent and portable snapshot compatibility in the existing Core database | BLOCKED (`blocked_from=RESERVED`) | PR #793 is blocked by exclusive ownership of `GlafiraTaskStore.kt` under GLAFIRA-S093-W01 `.1`; no source edits or activation until that leaf is DONE and an owner-approved path amendment is merged |
| GLAFIRA-S024-W02 | 24 | GLAFIRA | Implement the existing typed MemoryRepository contract over the shared Core database | BLOCKED (`blocked_from=PROPOSED`) | Append-only transition: PROPOSED → BLOCKED because predecessor W01 is not DONE; resume only to PROPOSED after blocker resolution, then follow normal reservation gates. Do not dispatch or edit W02 paths before W01 acceptance |
| GLAFIRA-S028-W01 | 28 | GLAFIRA | Preserve TaskPlan instrumentation acceptance | BLOCKED | Inventory existing instrumented tests before adding any |
| GLAFIRA-S044-W01 | 44 | Owner + GLAFIRA | Private-LAN real-device pairing acceptance | OWNER_ACCEPTANCE | Requires actual owner devices; emulator is not equivalent |

## Active CI checkpoint — refresh before any retry

| PR / Work | Commit / Run | Last observed state | Rule |
|---|---|---|---|
| #41 Core encrypted memory | run `44347885661`, job `138442612684` | IN_PROGRESS | Wait and inspect logs; do not rerun while active |
| #98 HR | run `44647645046` | SUCCESS exact-head summary | Keep separate; green CI does not itself authorize merge |
| #510 iOS | run `45223882538`, job `138442753777` | QUEUED | Wait; do not enqueue duplicate |
| #511 iOS | run `45224291831`, job `138442773196` | QUEUED | Wait; dependency follows #510 |
| #512 iOS | run `45224734271`, job `138442773243` | QUEUED | Wait; dependency follows #511 |

These states are a checkpoint only. Always refresh from GitHub before acting.

## PR inventory snapshot

- #41: Core encrypted SQLite memory/Trace; Draft, mergeable false; run pending.
- #545: provider-context policy kernel; Draft; policy implementation is not yet proven wired into production provider dispatch.
- #547: Android GitHub read intents; Draft; verify parser/factory allowlist, owner approval, Dry Run, audit and result delivery.
- #500 and #520: divergent Bridge/Desktop histories; reconcile unique commits before any integration.
- #510 → #511 → #512: ordered iOS dependency chain; native checks queued at checkpoint.
- #183: non-issuing device economics calculator; separate from wallet/issuance.
- #470: token business documentation; not implementation authorization.
- #98: HR project; separate from Core foundation.

## Build registry rules

Record each build as `repository|commit SHA|workflow|job/lane|configuration`. Reuse an existing run for the same identity. No parallel release/build jobs. A retry must cite the failed run, log diagnosis and reason. If source changes, use the new SHA and record it as a new build identity. Record artifact digest/checksum where applicable.

## Append-only execution events

### 2026-11-24 — GLAFIRA-GOV-W01
- Confirmed main SHA `f2b5e4b087d4f2357e0354ec0cc56c228c0ed1ec`.
- Confirmed stale plan baseline `b34c831c024b9db6157f3dea7fdfa9d9b650d337`.
- Confirmed plan has 200 numbered checklist entries; 27 checked at last literal audit. The original 150 denominator remains separate from extension items 151–200.
- Created control issue #548 and governance branch from the observed main SHA.
- No application source code, runtime behavior, APK or installer changed in this governance task.

### 2026-11-25 — GLAFIRA-S016-W02
- Scope: one bounded Core recovery regression for the uncertain external-write/result-commit boundary; no production behavior changed.
- Integrated PR #550 (squash merge) as main commit `1aa7a1adab9296c1845d3fcc9268d5a886e59e9e`; source PR head `c749880303232ca7f48f0c6e9cf237fd246ea2b6`.
- Exact-head validation: CI run `45398172987` success; Project Dispatcher run `45399931427` success. Managed emulator report: 131 tests, 0 failures, 0 errors, 0 skipped; the injected result-commit failure test passed.
- Verified behavior: after simulated external write and failed encrypted result persistence, Core moves the task to WAITING_FOR_OWNER; reopening the database does not requeue or replay the operation.
- This is one Step 16 acceptance slice only. It does not complete Step 16, does not implement Step 18 durable outbox/ACK, and does not claim post-merge validation. No further build was started because no workflow run was returned for the merge SHA.
- Next: continue with a separate bounded Core work item; do not repeat this failure-injection case. Preserve #550 as merged evidence.
### 2026-11-25 — GLAFIRA-S017-W02
- Scope: clean-Main adapter slice preserving typed provider dispatch outcomes through local distributed-task and planner adapters.
- Integrated PR #572 as Main commit `f0ecbccddd3f79de53c30ff4d3b96504dff88c62`; exact PR head `6bec35084fb544cc6db8634c962b2954936194e9`.
- Exact-head CI run `45534865139`: Android JVM, shared contracts, Debug APK and managed emulator passed; Windows Agent/Desktop, iOS and workflow lint were skipped by change-aware routing. Project Dispatcher run `45534865152` passed.
- Provider `NOT_SENT`, `REJECTED` and `UNKNOWN` outcomes, error category and Retry-After now survive the two task adapters. No automatic retry or fallback was introduced.
- This is one Step 17 adapter slice only. Provider coordinator checkpoints, durable reconciliation and full Step 17 acceptance remain open. Older PR #552 remains unmerged and is not the continuation branch.
### 2026-11-25 — GLAFIRA-S018-W01
- Scope: Core durable outbox schema foundation; no event sender, receiver inbox, retry worker or cross-Core replay is enabled.
- Draft implementation PR #575 on `core/step18-outbox-schema-v12-current-main`; exact latest code commit `ece7f198e6bc3325e6f32473fc9c03f298067993`.
- Schema v12 stores source/recipient/project, monotonic source sequence, correlation/causation, owner generation/state version, idempotency key, payload digest/ciphertext, source key epoch, protocol version and exact ACK binding fields.
- Project deletion removes project-scoped outbox rows in the existing transaction; portable Core snapshots exclude the outbox as non-portable authority.
- Added fresh-database schema assertions and a v11→v12 migration test that simulates a v11 database by removing the new table and lowering `user_version` while preserving the existing Core tables.
- Exact-head CI for commit `ece7f198e6bc3325e6f32473fc9c03f298067993`: Project Dispatcher run `45536961095` succeeded; shared-contract conformance succeeded; Android JVM run `45536961073` was still running at this checkpoint. Android emulator acceptance and APK packaging were not reported for this latest head yet.
- Merge gate: wait for all applicable exact-head jobs, review the migration and portability tests, then integrate only if the head remains unchanged. No completion or merge is claimed here.

### 2026-11-25 — GLAFIRA-GOV-W02
- Audited open workstream PR ancestry against Main `f6aa2ce498cf5a05c7bd8d03eaff271cbdb6435d`.
- Trusted-peer chain #563→#564→#565, backup #559/#567, Bridge #560, CI #555, Android selector #568, provider policy #545, GitHub read #547, Token #183 and Core-1B #41 are still open; several are based on older Main SHAs and remain draft/stacked. Do not treat `mergeable=true` as proof of current-head CI or safe integration.
- #568 exact-head run `45506983690` failed Android emulator acceptance; failure remains the project-selector accessibility clickability assertion. Do not merge until the semantics node exposes and proves the click action and the full emulator suite passes.
- #550 and #572 are confirmed merged as `1aa7a1adab9296c1845d3fcc9268d5a886e59e9e` and `f0ecbccddd3f79de53c30ff4d3b96504dff88c62`, respectively. #410 remains frozen and untouched.
- Work rule: before each integration, compare the exact head with current Main, run applicable checks on that exact SHA, review the actual diff and record the resulting Main SHA plus the validation evidence. A passing Dispatcher alone is not a merge gate.
### 2026-11-25 — GLAFIRA-GOV-W03
- Main before this checkpoint: 119094c3368c2fb9cc8db7c5ef33b8462b5672fd.
- Integrated PR #578 (trusted-peer identity types and no-backup SQLite registry) as squash commit 52e4c8a608961da6fbeda0784b434bb3f39cd2d9. Exact-head CI run 45538629550 passed Android JVM, shared contracts, Debug APK and managed emulator. Project Dispatcher run 45538629555 failed only in the report-building job with a GitHub GraphQL service error; this was not a source-code test failure.
- Trusted-peer scope remains schema-only: no biometric enrollment, owner-confirmed out-of-band fingerprint ceremony, rotation/revocation operations or cross-Core dispatch are implemented.
- Closed stale PR #552 after comparing all four changed source/test files against Main: each file's blob SHA was identical to Main following PR #572. No unique code was discarded; broader Step 17 acceptance remains open.
- PR #577 Outbox schema: exact head 092a9990ef10e78b1b0f623debebe0c469e7ace9 passed JVM, APK and shared contracts but failed four existing migration assertions because tests still expected user_version 11 after schema v12. Corrective test-only commit d31868629780782d4fd11b5b616108814779b106 updates the four assertions to v12 without removing coverage. Exact-head CI 45540706220 is running; Dispatcher 45540706272 passed. PR remains unmerged pending emulator and clean-current-Main validation.
- PR #568 project selector: exact head 7f9c69e5ee19d267d99d7ac65e62f24fe254ff18 failed the real UiAutomator assertion 'Project selector is not clickable'. Corrective commit 9152a5999cfd054aa36cf6bce5acfe241c99e9a7 adds an explicit Compose semantics onClick action while retaining touch handling. Exact-head CI 45540786290 is running; Dispatcher 45540786287 passed. PR remains stacked on oversized/stale #558 and is not eligible for merge; port only the minimal selector slice to a clean Main branch after acceptance passes.
- Eleven-workstream checkpoint: (1) Identity — trusted-peer schema now in Main; owner confirmation/enrollment still open. (2) Core Runtime — continue runtime-owner and lifecycle hardening. (3) SQLite Storage — outbox v12 schema awaiting exact-head emulator validation. (4) Task Queue — typed provider outcomes adapter slice merged in #572; durable provider reconciliation remains open. (5) Dispatcher — exact-head routing works on current slices; stale CI fallback PRs #555/#556 still require reconciliation. (6) Outbox/ACK — schema only; atomic enqueue, sender, receiver inbox and signature/ACK verification remain unimplemented. (7) Recovery — #550 failure-injection slice merged; broader recovery matrix remains open. (8) Backup/Restore — #559 production-identity test and #567 key-loss/maintenance-gate issues remain blockers. (9) Memory — #41 remains open; prior CI failure requires a fresh clean-Main review. (10) Trace/Audit — #545 policy kernel tests pass but production provider-dispatch enforcement is not proven. (11) Reviewer/Owner Approval/Dry Run/API Gateway — #547 read-only GitHub path still lacks end-to-end proof that unapproved or expired approvals cannot dispatch.
- #410 remains frozen and untouched. No pending PR is counted as complete merely because its Dispatcher or partial CI lanes passed.

### 2026-11-25 — GLAFIRA-GOV-W04 (live 11-direction reconciliation)
- Main baseline: `bd70fb3f4a413f5bf7b3088f361600aa7a73f44c`. This is a status/evidence checkpoint only; no Program 150 item is marked DONE by this entry. PR #578 trusted-peer schema is already merged in Main as `52e4c8a608961da6fbeda0784b434bb3f39cd2d9`; exact-head CI `45538629550` passed Android JVM, shared contracts, Debug APK and emulator. Follow-up Project Dispatcher `45540543711` succeeded; earlier GraphQL-only dispatcher failure `45538629555` is not treated as a code failure.
- 1 Identity: trusted-peer registry/schema is in Main; owner-visible fingerprint ceremony, biometric-gated enrollment, session-to-peer/key-epoch binding and operational revoke/rotate remain open in stale stacked #564/#565. #564 CI `45457700420` passed, but its base is the superseded schema branch; its earlier dispatcher was cancelled. #565 CI/dispatcher `45457711073`/`45457711072` passed on its own stacked head; neither PR is merge-ready.
- 2 Core Runtime: continue Core lifecycle/owner-generation and safe external-effect fencing. Do not infer completion from schema PRs; no new runtime implementation merged in this checkpoint.
- 3 SQLite Storage: Outbox v12 PR #577 head `d31868629780782d4fd11b5b616108814779b106` adds the durable sequence-watermark table and schema migration; JVM, shared contracts and APK passed in CI `45540706220`; emulator job `138958984534` remained IN_PROGRESS at capture. Dispatcher `45540706272` passed. The PR is based on pre-#578 Main and has 203 changed lines (196 additions + 7 deletions), above the normal 200-line ceiling; port to current Main and split/reduce before merge. No Outbox schema merge yet.
- 4 Task Queue: PR #572 adapter slice is already in Main (commit `f0ecbccddd3f79de53c30ff4d3b96504dff88c62`); typed provider outcomes are preserved, but durable provider reconciliation and end-to-end idempotency remain open. #552 was closed as duplicate after its source files matched Main.
- 5 Dispatcher: #555 exact-head CI `45461891873` failed only at the summary because iOS was cancelled and normalized as `abandoned`; Android JVM, APK, emulator, contracts, workflow lint, Windows Agent and Desktop jobs passed. Do not rerun until the cancellation/reporting cause is addressed; no duplicate build was launched.
- 6 Outbox/ACK: only schema groundwork exists in #577. Atomic idempotent enqueue/sequence allocation, sender, receiver inbox, signature verification, durable ACK/retry and restart recovery are not implemented. No cross-Core delivery is enabled.
- 7 Recovery: #550 failure-injection slice is in Main as `1aa7a1adab9296c1845d3fcc9268d5a886e59e9e`; broader crash/recovery matrix remains open. #41's latest recorded Android build run `44347885661` failed because emulator `emulator-5554` was not found and boot timed out; this is an environment failure, not evidence of a source regression. #41 is also stale and oversized (11 files, 1,467 additions), so it must be decomposed/reconciled, not merged as-is.
- 8 Backup/Restore: #559 and #567 exact-head CI/Dispatcher both passed (`45446494649`/`45446494484`; `45470963928`/`45470964043`), but review blockers remain: #559 must test the actual production Core identity accessor/Keystore loss path; #567 must fail closed when rollback key is missing and coordinate staging cleanup under the maintenance gate. Both branches are based on old Main; no merge authorized.
- 9 Memory: encrypted SQLite memory/Trace PR #41 remains open; prior CI failure was emulator boot timeout, but size/base and required production integration/security review still block it. No step completion claimed.
- 10 Trace/Audit: provider policy PR #545 exact-head CI/Dispatcher `45288245566`/`45288245554` passed, but the policy function is not yet proven on the production provider-dispatch path; require a restricted canary dispatch test proving no sensitive context reaches outbound requests or logs. GitHub read PR #547 CI/Dispatcher `45288911815`/`45288911775` passed, but owner approval/Dry Run expiry/revocation gating is not yet proven end-to-end.
- 11 Reviewer/Owner Approval/Dry Run/API Gateway + helper intake: inspect every helper PR before new implementation; reuse the evidence above and do not duplicate existing comments. PR #560 CI/Dispatcher `45446833956`/`45446833768` passed, but receiver-side durable idempotency for a repeated logical operation under a new RequestId remains unproven. Android selector #568 head `9152a5999cfd054aa36cf6bce5acfe241c99e9a7` passed JVM/contracts/APK in run `45540786290`; emulator job `138959207931` remained IN_PROGRESS. Parent #558 has 505 additions/84 deletions and its prior emulator run `45461014026` failed exactly: `Project selector is not clickable`; keep the parent out of Main and port only the minimal selector slice after the child emulator passes. Token #183 is calculator-only, 286 additions (above policy) and based on stale Main; no issuance/billing.
- CI and branch policy: no skipped/cancelled lane is counted as a pass. PR #580 was superseded by the live Main ledger checkpoint and must not be merged as a duplicate; use this entry as the current append-only status snapshot. #410 remains frozen and untouched.
- Next actions: wait for #577/#568 emulator jobs and inspect their logs; then port Outbox schema to fresh Main and keep the diff within policy; retarget trusted-peer enrollment only after adding an actual owner-visible fingerprint confirmation/session-binding contract; continue backup and Bridge blockers without reopening old branches. Keep Core/Backup/Bridge ahead of Token and specialist-agent implementation.


### 2026-11-25 — GLAFIRA-GOV-W05 (11-workstream live checkpoint)
- Verified current Main SHA `f3d947ef5bde088d32931c7a614e6258121a9e88` by comparing it with the PR #583 base; refs are identical at checkpoint creation.
- Core Outbox PR #583 is draft, 5 files, 192 additions / 7 deletions, head `915c74400e02405d5b18e9fc025dd1f09daef18e`. Exact-head CI run `45541927538`: Android JVM, shared contracts, Debug APK and managed emulator succeeded; iOS, Windows Desktop, Windows Agent and workflow lint were skipped by change-aware routing. Project Dispatcher `45541927597` succeeded. Skipped platform lanes are not passes and are not required for this Android-only schema slice unless dependency review identifies otherwise.
- Review blocker: migration test `versionElevenDatabaseMigratesOutboxWithoutLosingExistingCoreTables` drops `core_outbox` but leaves `core_outbox_sequences` before setting user_version=11. This does not test creation of the sequence table on v11→v12. Owner recorded the intended correction in PR comment `7152249586`; do not edit the same files concurrently. Require corrected exact-head CI and a fresh diff review before merge.
- PR #567 Backup: draft, 214 changed lines; security review blocker remains: decrypt path must fail on a missing Keystore alias without creating a replacement key. No merge.
- PR #560 Bridge: draft; client logical-operation identity only. Receiver-side durable idempotency/ACK remains unproven. No merge.
- PR #568 Android selector: draft and stacked on oversized #558; exact-head emulator acceptance must prove clickability and stale parent must be decomposed/ported cleanly. No merge.
- PR #545 provider context policy: draft; policy kernel exists, but production provider-dispatch enforcement is not proven. No merge.
- PR #569 helper repair-cycle documentation: draft; documentation alone is not evidence that helpers executed the autonomous defect-repair loop. Verify on a real bounded defect before counting helper integration.
- 11-stream disposition: (1) Core—Outbox migration test correction is the immediate owner-held action; (2) Backup—missing-key fail-closed correction; (3) Bridge—receiver-side idempotency and ACK; (4) Desktop—inspect current Hub/lease branch overlap before reserving files; (5) Android—selector acceptance and project-picker regression; (6) iOS—no iOS lane was required for this schema-only PR and no new iOS acceptance evidence recorded; (7) CI/security—exact-head jobs inspected; skipped lanes remain skipped; (8) Windows Agent—no new implementation/acceptance evidence; (9) Token—calculator/research only, no issuance; (10) Multi-model—provider policy kernel is not yet wired through all production dispatch paths; (11) Helper intake—review existing helper output before assigning overlapping implementation.
- No Program 150 step marked DONE. No PR merged in this checkpoint. #410 remains frozen and untouched. Next action: wait for owner’s PR #583 test correction, validate the new exact head, then merge only after required review and all applicable checks; record resulting Main SHA and post-merge validation in a follow-up ledger entry.


### 2026-11-25 — GLAFIRA-GOV-W06 (duplicate and stale-branch reconciliation)
- Reconfirmed Main remains `f3d947ef5bde088d32931c7a614e6258121a9e88`; latest repository commit search returned this as newest commit. PR #584 remains open Draft, one ledger file, head `fe7f495e9ddf81b9fc6aadd399de5802e6621c38`; no exact-head workflow runs, no reviews, and no merge. Do not report it as integrated.
- Found duplicate Outbox schema PR #581 on older base `bd70fb3f4a413f5bf7b3088f361600aa7a73f44c`. Compared all five implementation files against #583: four blobs identical; migration test differed only in formatting/blank lines and retained the same defect (drops `core_outbox` but not `core_outbox_sequences`). Main was one commit ahead of #581 base. Closed #581 as superseded with no unique implementation discarded; #583 remains the sole candidate.
- #583 remains on current base `f3d947ef5bde088d32931c7a614e6258121a9e88`, head `915c74400e02405d5b18e9fc025dd1f09daef18e`; exact-head CI `45541927538` and Dispatcher `45541927597` passed their reported lanes, but migration-test defect remains. Owner's stated correction has not appeared in the fetched head; do not merge.
- Fresh ancestry audit: #567 Backup is 12 commits behind Main and diverged (9 commits ahead); #560 Bridge is 12 behind (4 ahead); #545 provider policy is 18 behind (2 ahead); #569 helper cycle is 12 behind (4 ahead). These branches require clean-Main port/reconciliation before merge; do not merge stale ancestry or treat old CI as current evidence.
- Eleven workstreams: Core—#583 only candidate, blocked on corrected migration test; Backup—#567 missing-key strict lookup and scope limit remain open; Bridge—#560 client logical ID only, receiver idempotency/ACK absent; Desktop—rebase/overlap audit required before any branch integration; Android—#568 is stacked on oversized #558 and corrected head lacks acceptance proof; iOS—no fresh acceptance evidence; CI/security—#583 exact-head lanes inspected and skipped lanes remain non-passes; Windows Agent—no fresh implementation/acceptance evidence; Token—calculator/research only, no issuance; Multi-model—#545 policy primitives are not production dispatch enforcement; Helpers—#569 documentation is not a demonstrated repair run and is stale-base.
- No source PR merged in this checkpoint; no Program 150 step marked DONE. PR #410 remains frozen. Next: owner correction to #583, then exact-head validation; separately clean-port Backup strict missing-key behavior only after current Main/file ownership is reconciled. PR #584 itself remains unmerged pending its own review and validation.


### 2026-11-25 — GLAFIRA-ANDROID-W07 (project selector failure diagnosis and clean-Main extraction)
- Owner reprioritized Android project switching as the immediate top task. Diagnostic policy clarified: do not stop the whole validation matrix at the first independent failure; finish all safe independent jobs, collect full logs/JUnit/artifacts, then create a consolidated repair list. Abort only the unsafe/invalidated stage and continue independent checks. A test failure must never be converted to a pass or hidden by skipped assertions.
- PR #568 exact head `9622a75039eddf15248748096ac062adcef5fc62`; CI run `45541922674`, Dispatcher `45541922663`. Android JVM, shared contracts, Debug APK passed; managed emulator failed; iOS/Desktop/Agent/workflow lint skipped. Full emulator suite completed **133 tests: 132 passed, 1 failed, 0 skipped**. Previous clickability assertion passed; next failure is `Built-in VodorodAktiv project is missing from the picker` in `MainActivitySmokeTest.chatWorkspaceExposesProjectAgentModuleAndActionSelectors` line 77. Artifact `14990320760` (`android-emulator-diagnostics-45541922674`) contains JUnit XML/HTML and logcat. Dispatcher failure was a GitHub GraphQL API error (`C040:21496F:1F153D2:61DAE13:6B06595F`) during PR-list query, not an Android compile/test failure.
- Root-cause direction: #568 is stacked on oversized #558 and tests a mixed parent feature set. To isolate the requested user-facing behavior, created clean-Main branch `fix/android-project-selector-clean-main-20261125` from Main `f3d947ef5bde088d32931c7a614e6258121a9e88`. PR #585 adds only the chat project selector, refreshes projects from durable storage when opened, and adds a focused emulator test switching to VodorodAktiv and Token. Exact head `539a2d1497ba5eff861a919bf74a956bb4613114`; two files, 114 additions, zero deletions. At ledger update time no exact-head workflow runs had appeared; no pass or merge claimed.
- Added diagnostic/split comments to #568 and #558. #558 remains unmerged; do not merge its 505-line aggregate. #568 remains Draft until #585's clean-Main acceptance result is known. Remaining #558 scope to split into independent project-store/canonical-name (only if still needed after Main audit), agent/module selectors, chat actions/settings, and independent BackupSettings smoke-test slices. No changes to Program 150 completion count.
- Other workstreams retain prior blockers from GLAFIRA-GOV-W06; no unrelated merges attempted in this focused Android cycle. #410 remains frozen.


### 2026-11-25 — GLAFIRA-ANDROID-W08 / GLAFIRA-CI-W09 (home selector and failure-continuation repair)
- Clarified the immediate Android defect from owner report: the main ContactList project dropdown rendered non-selected project labels with `Bg` (near-white) on a light popup, explaining the visible blank rows with red delete crosses. The prior #568 failure is separately recorded: exact head `9622a75039eddf15248748096ac062adcef5fc62`, run `45541922674`, full emulator suite 133 tests, 132 passed / 1 failed / 0 skipped; selector clickability passed, then the ChatScreen picker did not expose VodorodAktiv. Artifact `14990320760` preserves full XML/HTML/logcat.
- Reworked clean-Main PR #585 to target the existing **home-screen** selector: dark foreground for unselected project labels, merged accessibility description/click action, refresh durable project list when opening. Added focused emulator test to open home selector, verify VodorodAktiv and Token labels, and switch both active projects. Current head `a7782fec492576b448fd4af84aa8443e682fb7e2`, two files, 83 additions / 2 deletions, clean Main base `f3d947ef5bde088d32931c7a614e6258121a9e88`. Dispatcher `45544448246` SUCCESS; CI `45544448016`: JVM SUCCESS, shared contracts SUCCESS, APK and managed emulator IN_PROGRESS at checkpoint; other platforms skipped by change-aware selection. No acceptance or merge claimed yet.
- Inspected `.github/workflows/android.yml`: APK and emulator jobs previously depended on `android-tests.result == 'success'`; JVM/emulator JUnit verification steps used `if: success()`. Thus JVM failure could skip independent APK/emulator diagnostics and post-failure JUnit verification. Created clean-Main PR #586 to remove the JVM-success dependency from independent APK/emulator jobs, run JUnit verification with `if: always()`, preserve aggregate failure in exact-head summary, and add host regression tests for this orchestration policy. Head `4beaef9343547db42b5e407ab628fee45cd342c7`, two files, 62 additions / 6 deletions. Dispatcher `45544795334` SUCCESS; exact-head CI `45544795617` was running all selected jobs including Android JVM, Android emulator, APK, workflow lint, iOS, Windows Agent and Desktop at checkpoint; no results claimed yet.
- Failure handling policy: instrumentation test runner should execute the full suite and report all independent test failures; artifacts must upload with `always()`. Independent platform jobs must continue after a different job fails; final summary must remain failed if any required job fails. A test failure is not a reason to skip independent diagnostics. Abort only the unsafe/invalidated stage and record why.
- #558 remains an oversized aggregate and #568 remains stacked/failed; neither is mergeable evidence for the home selector. Keep them unmerged until their unique remaining features are decomposed or explicitly superseded. #585 is the clean Main implementation candidate. No Program 150 step marked DONE; no source changes merged in this cycle. Other workstreams retain W06 blockers; continue Core/Backup/Bridge/Desktop after the prioritized selector and CI repair are validated. #410 remains frozen.


### 2026-11-25 — GLAFIRA-GOV-W06 (11-workstream execution and merge checkpoint)
- Main before this checkpoint: `6b2992d57ce7b3b179fef36d01824bf0a749ad20`, created by squash-merging CI continuation PR #587. #587 exact-head run `45545605485` passed all selected jobs: Android JVM, Android emulator (132 tests, 0 failed/0 skipped), APK, workflow lint, iOS, Windows Agent, Windows Desktop, shared contracts, and exact-head summary. Main post-merge run `45546532800` is separately in progress at this checkpoint: all jobs except managed Android emulator have completed successfully; do not call post-merge run complete until emulator and summary finish.
- Workstream 1 Core: identified and fixed the v11→v12 migration test gap in the Outbox schema slice. The test now drops both `core_outbox` and `core_outbox_sequences` before setting `user_version=11`. Clean-current-Main PR #590, head `4a20fb16c8c81831d5c35f780ede6755a3e9685a`, 5 files / 193 additions / 7 deletions. Android JVM, shared contracts, APK passed; managed emulator still in progress (run `45546554698`). Old #583/#588 superseded and closed. No merge yet.
- Workstream 2 Backup & Recovery: isolated the missing-Keystore-key security defect from oversized #567 into bounded PR #591, head `d0731ea3efb05bf20922ecad7063e561175fee9b`, 2 files / 167 additions. Decrypt now requires the existing alias and throws `ROLLBACK_KEY_MISSING`; test asserts alias is not recreated and no plaintext destination survives. JVM and managed emulator still in progress (run `45546742952`). Remaining separate gates: coordinator cleanup race outside maintenance gate, atomic ciphertext publication, process-death/disk-full, WAL/SHM, legacy journal compatibility.
- Workstream 3 Bridge: #560 remains unmerged. Its Desktop client slice carries stable logical operation ID across new signed transport envelopes, but receiver-side durable claim/ACK integration is not proven. Search shows `GlafiraBridgeReplayGuard` is declared but no production usage reference was found; do not equate client identity with end-to-end idempotency.
- Workstream 4 Windows Desktop/Hub: post-merge run `45546532800` Windows Desktop tests/build completed successfully. Full Desktop transport/lifecycle/two-PC acceptance remains open.
- Workstream 5 Android: home-screen selector root cause was low-contrast `Bg` foreground plus inaccessible semantics node. The corrected prior head passed 133/133 emulator tests (0 failed, 0 errors, 0 skipped) in run `45545447335`. Clean-current-Main PR #589, head `066f16d6f26598f0a748cee82d1aa863a7485e3`, 2 files / 92 additions / 2 deletions; JVM/contracts/APK passed, exact-head emulator still running (run `45546429599`). Old #585 superseded and closed. #558/#568 remain unmerged; chat picker is a distinct control from the home selector.
- Workstream 6 iOS: #587 exact-head iOS Swift package tests passed; post-merge Main run `45546532800` iOS tests/build passed. Native peer/device acceptance remains separate.
- Workstream 7 CI/CD/security: #587 merged as `6b2992d57ce7b3b179fef36d01824bf0a749ad20`. APK and emulator jobs no longer depend on JVM success; JUnit report verification runs with `if: always()`; exact-head summary preserves failures. Post-merge run is still waiting for managed emulator completion.
- Workstream 8 Windows Agent: #587 exact-head and post-merge Main Windows Agent tests/build passed. Two-PC/fleet acceptance remains open.
- Workstream 9 Token/economics: no issuance/payment implementation; retain calculator/docs-only scope pending owner approval.
- Workstream 10 Multi-model/provider policy: extracted the isolated fail-closed provider context policy kernel and tests into clean-Main PR #592 (2 files / 198 additions). This kernel is not yet wired into production provider dispatch; no outbound-canary proof and no completion claim.
- Workstream 11 Helper intake/integration: #569 remains documentation-only and does not prove a helper completed a bounded autonomous defect-repair cycle. Require an actual isolated defect, helper patch, exact-head validation and review before claiming success.
- CI continuation principle: independent selected jobs continue after another job fails; JUnit validation and artifact upload must run after failure; a failed required job keeps the aggregate failed. Skipped is never success. Full emulator logs/JUnit/artifacts are retained before writing the repair list.
- Superseded PRs #583, #585, #588 were closed after clean-current-Main ports #590 and #589 were opened. PR #586 remains superseded by merged #587. #567 remains blocked for non-key lifecycle issues; #560, #545 and #569 remain open/draft pending their stated acceptance. #410 remains frozen and untouched.
- No numbered 150-step item is marked DONE in this checkpoint. All merge claims are tied to actual merge SHA; outstanding PRs above are not merged.

## Reconciled live checkpoint — 2026-11-25 05:06 UTC

This section supersedes earlier *current-state* statements above where they conflict with this checkpoint. Earlier entries remain unchanged as historical evidence.

- Verified current `main`: `a800d3553a51f4ef89763a67cedd1fbfb5f40081`.
- Verified PR #595 is merged (2026-11-25T04:38:51Z), merge commit equals current Main `a800d3553a51f4ef89763a67cedd1fbfb5f40081`. Outbox schema v12 and v11→v12 migration coverage are therefore in Main. This is schema groundwork only; no sender, receiver inbox, durable ACK/retry worker or cross-Core delivery is claimed.
- PR #594 is closed unmerged as superseded by clean-current-Main PR #601. Its change was re-ported, not discarded.
- PR #600 (CI exact-head report and required-check context names): head `b2f4b410db0110feed40f1a99423c581827b1a59`, base current Main. Latest observed CI run `45550520308`: Android JVM, APK, iOS, Windows Desktop, Windows Agent, workflow lint and shared contracts succeeded; managed Android emulator acceptance remained IN_PROGRESS. Exact-head summary is downstream of all lanes and had not yet completed. Do not merge until emulator and exact-head summary complete successfully.
- PR #601 (Android home project selector): clean base current Main `a800d3553a51f4ef89763a67cedd1fbfb5f40081`, head `55557e6b93871cda25f1d2d5e40ae9649b383cc3`, exactly two files changed. CI run `45550825942`: Android JVM, APK and managed-emulator lanes were IN_PROGRESS at last capture; unrelated iOS/Windows/workflow lanes were skipped by change-aware routing. It still needs fresh validation against the corrected required-check names after #600 is integrated. No merge claimed.
- Older-base PRs #596 (Backup), #597 (provider-context security), #598 (canonical project IDs) and #599 (Bridge logical operation identity) still target superseded base `72d063046faeb31778500d2fb595211608cf9587`; each remains open and blocked. Re-port one bounded change at a time onto current Main, compare actual diffs, and rerun exact-head CI; do not change base metadata alone and call it a rebase.
- The active ruleset `Protect main` requires these exact status contexts: `Android JVM tests`, `Shared contracts`, `SharedAndroid emulator acceptance contracts`, `Android debug APK contracts`, `Windows Desktop`, `Windows Agent`, `iOS`, `Workflow lint`, and `Exact-head CI summary`. A skipped or missing required context is not a pass. Repository auto-merge is disabled. No ruleset bypass was used.

### Eleven workstream status at this checkpoint

1. **Core / owner lifecycle:** continue runtime owner-generation fencing and safe external-effect boundaries; schema work alone is not runtime completion.
2. **Backup & recovery:** #596 is a small missing-rollback-key fail-closed slice, but its base is stale and exact-head validation/review is still required.
3. **Android project/workspace selector:** clean-current-Main PR #601 adds accessible selector semantics, refresh-on-open and emulator switching coverage for Personal, VodorodAktiv and Token. Not merged or yet validated at this checkpoint.
4. **Bridge:** #599 client logical-operation identity is only a client-side slice; durable server Inbox, authenticated receive, ACK and restart recovery remain open.
5. **Windows Desktop Hub:** CI lane passed on #600; no claim of full Core integration or end-to-end device handoff.
6. **Windows Agent:** CI lane passed on #600; background execution, durable handoff and restart recovery still need integration acceptance.
7. **iOS:** CI lane passed on #600; maintain shared contract compatibility, but keep below Core/Desktop priority.
8. **CI/CD:** #600 aligns seven job display names to the ruleset contexts and corrects the PR summary SHA to `pull_request.head.sha`; emulator and exact-head summary remain the merge gate.
9. **Provider security/context:** #597 adds a fail-closed policy kernel but production provider-dispatch wiring is not yet proven; stale base prevents integration.
10. **Token/GCU:** keep design and safety constraints recorded; no implementation priority ahead of Core, Bridge and Desktop.
11. **Helpers/agents:** validate useful real project work only after foundation; no agent work is allowed to displace Core/Backup/Bridge/Desktop.

### Journal discipline
- This checkpoint records observed repository evidence, not planned work as completed.
- A CI run is recorded against its exact commit SHA; cancelled, skipped, pending or missing required lanes are never reported as green.
- A PR is recorded as integrated only after GitHub reports `merged=true` and the resulting Main SHA is re-read.
- Next priority: complete #600's emulator and exact-head summary; then integrate it if every required context is successful. Next, validate #601 on the corrected ruleset contexts. In parallel, prepare a focused Core Outbox enqueue/sequence slice only after reviewing the current transaction and identity APIs.

## Follow-up reconciliation — 2026-11-25 05:08 UTC

- PR #600 was merged by squash after all nine exact required status contexts passed. Exact PR head: `b2f4b410db0110feed40f1a99423c581827b1a59`. Exact-head summary job `138992202050` in CI run `45550520308` succeeded and printed that same SHA with all nine component outcomes `success`. Merge commit / new Main: `5bfe84924981748dc3ee04874bd33621372523cb`.
- PR #601 is closed unmerged and superseded by #603. Its exact-head CI exposed a real compile error in both Android JVM and APK lanes: missing import `androidx.compose.ui.semantics.role` at `MainActivity.kt:393`. This was diagnosed from job logs, corrected, and re-ported on post-#600 Main. Do not count the earlier failed run as passing.
- PR #603 is the current Android selector candidate: clean base `5bfe84924981748dc3ee04874bd33621372523cb`, head `708b1026fc936fae40b79f1b1a46688e6fa84c2e`, with fresh exact-head CI runs `45551263461` and `45551263391` in progress at capture. Await all applicable Android JVM/APK/emulator/shared-contract/exact-head-summary contexts before merge.
- PR #602's docs-only branch diverged after #600 merged. This follow-up copies the append-only ledger update onto the new Main baseline; #602 is superseded by this clean-current-Main documentation PR.
- Main post-merge workflow run was still in progress at capture; the successful PR #600 exact-head validation remains the evidence for that merge. Recheck post-merge checks separately; do not conflate them with PR-head checks.

### Next queue after this checkpoint
1. Complete #603 CI, fix any compiler or emulator failures from logs, then merge only when required contexts are green.
2. Integrate this ledger reconciliation so the append-only journal remains synchronized.
3. Port #596 Backup and #597 provider policy individually onto current Main, then #599 Bridge and #598 project identity; each gets exact-head validation and its own bounded diff.
4. Resume Core Outbox with a reviewed atomic enqueue/sequence-allocation slice. Do not add a sender or cross-Core transport before identity binding, encryption, peer trust, signature verification, inbox idempotency, ACK binding and restart recovery have tests.

## Live checkpoint after selector and Core security-gate merges — 2026-11-25 05:14 UTC

- Current Main observed: `0727c8e2eebab9ece50067bd158635eb116c55ec`.
- PR #603 (home project selector) merged by squash as `0727c8e2eebab9ece50067bd158635eb116c55ec`. Exact PR head `708b1026fc936fae40b79f1b1a46688e6fa84c2e`. CI run `45551263461`: Android JVM, Debug APK, Shared contracts, managed emulator and exact-head summary all succeeded. Emulator JUnit: 135 test cases, 0 failures, 0 errors, 0 skipped. The new smoke test exercises opening the selector and switching Personal, VodorodAktiv and Token.
- PR #609 merged as `15c9a04f599e9763295f2843b892e3356eb50335`. The Dual-Core contract now explicitly separates signing identity from recipient payload encryption. Existing Android/Windows Core keys are signing keys; trusted-peer pins are signing-key metadata; local Android task AES is not a cross-Core encryption key. A separate owner-approved key-agreement key and authenticated envelope-encryption protocol are required before any remote payload delivery. No transport was enabled.
- PR #605 is the clean-current-Main port of #596's rollback snapshot cipher and missing-key fail-closed tests. Head `59cbd5233e0c067dacfe9df5280b9f9985c134f1`; Android JVM, APK and shared contracts succeeded; emulator acceptance was still IN_PROGRESS at capture. The slice is a primitive only; production Backup/Restore wiring remains open.
- PR #606 is the clean-current-Main port of #598's canonical built-in project ID repair. Head `a30e83b5132766c00d935a7ff023a66c9cec75d7`; Android JVM, APK and shared contracts succeeded; emulator acceptance was still IN_PROGRESS. The helper still needs to be wired into the actual project-create UI after selector integration; do not claim duplicate prevention in the UI until that is done.
- PR #607 is the clean-current-Main port of #597's fail-closed provider-context policy kernel. Head `65c174b2b09759f8b4520564f87dfb9b4d60db15`; Android JVM, APK and shared contracts succeeded; emulator acceptance was still IN_PROGRESS. It remains a pure kernel until production provider dispatch and durable owner grants/Trace are wired.
- PR #608 is the clean-current-Main port of #599's Bridge logical-operation identity. Head `b8c667a12d09f2818e08b2479aa443e6efed7733`; Android JVM, APK and shared contracts succeeded; emulator acceptance remained IN_PROGRESS at capture. It adds caller-controlled stable logical IDs, not automatic retries or server-side durable Inbox/ACK.
- Post-merge Main CI for #603, run `45552011537`, was still IN_PROGRESS at capture (Android JVM/APK/emulator); PR-head validation for #603 is complete and remains separately recorded above.
- PR #600 and #604 are merged as recorded in the prior checkpoint. PR #601 and #602 are closed as superseded. PR #594 is closed as superseded by #601/#603.
- Older PRs #596–#599 remain open until their clean-current-Main replacements (#605–#608) pass full applicable validation and are integrated. Do not merge stale-base duplicates.

### Eleven workstreams — live status

1. **Core identity/runtime:** Android/Windows signing identity exists, but no separate cross-Core payload-encryption key agreement is enrolled. Owner-generation and safe-effect fencing remain mandatory.
2. **Backup & recovery:** #605 has JVM/APK/shared-contract success; emulator and production backup/restore wiring remain open.
3. **Android project/workspaces:** selector UI merged in #603 with 135/135 emulator tests passing. Canonical project-ID repair is under #606; UI wiring is not yet complete.
4. **Bridge:** #608 client logical-operation identity under CI; server Inbox, durable receipt, authenticated ACK and restart recovery remain unimplemented.
5. **Windows Desktop:** #600's Windows Desktop CI lane passed; end-to-end Core/Bridge handoff remains open.
6. **Windows Agent:** #600's Windows Agent CI lane passed; production task-handler and durable Core reconciliation remain separate gates.
7. **iOS:** #600's iOS lane passed; shared contracts remain the compatibility gate.
8. **CI/CD:** #600 merged and aligns required check contexts; exact PR-head SHA summary is now validated.
9. **Provider security:** #607 policy kernel under CI; production dispatch enforcement and durable grants remain open.
10. **Token/GCU:** retained as a lower-priority design track; no implementation work ahead of Core/Backup/Bridge/Desktop.
11. **Helpers/agents:** retained below foundation work; use only after core platform and execution safety gates.

### Next execution order
1. Finish exact-head emulator and summary checks for #605–#608; inspect complete logs/JUnit before deciding.
2. Wire #606's `createOrSelectProject` into the production project-creation callback after checking it against #603's merged UI.
3. Integrate #605 into the actual rollback/restore path only after confirming maintenance-gate and staging-cleanup behavior.
4. Integrate #607 through the real provider dispatch path with durable owner grants and Trace-before-dispatch.
5. Implement Core Outbox in the correct order: separate peer key agreement and envelope encryption; atomic enqueue/sequence; receiver Inbox idempotency; signature/ACK verification; retry/recovery. No cross-Core send before these gates pass.
6. Reconcile stale PRs #596–#599 only after replacements are validated; close each duplicate with an explicit superseding link.

## Integration checkpoint — 2026-11-25 05:21 UTC

This checkpoint supersedes prior live-state descriptions above where they conflict; prior entries remain as historical snapshots.

- Current Main observed: `4ab42bd587719276f563fcc33d5b39b9a225b402`.
- PR #605 merged as `c9a27fc0bf9c0d9d98ebdc3caa2bafb3919682e7`. Exact-head Android JVM/APK/shared contracts/emulator and summary passed. Emulator JUnit: 136 test cases, 0 failures, 0 errors, 0 skipped. It adds an installation-local AES-GCM rollback snapshot primitive and missing-key fail-closed behavior; production Backup/Restore wiring is still not claimed.
- PR #607 merged as `ffd729f8febf3f299da2e6e09b5e622154f7a662`. Exact-head Android JVM/APK/shared contracts/emulator and summary passed. Emulator JUnit: 134 test cases, 0 failures, 0 errors, 0 skipped. It adds a pure provider-context policy kernel; production dispatch enforcement and durable grants/Trace remain open.
- PR #608 merged as `c44e73335e53e4dc0d8161fd5f9fd159364248db`. Exact-head Android JVM/APK/shared contracts/emulator and summary passed. Emulator JUnit: 134 test cases, 0 failures, 0 errors, 0 skipped. Android JVM reports included 54 `desktop-bridge` test cases and 257 app test cases (311 total, 0 failures/errors/skips). It adds client logical-operation identity only; no automatic retry or server Inbox/ACK is claimed.
- PR #606 merged as `4ab42bd587719276f563fcc33d5b39b9a225b402`. Exact-head Android JVM/APK/shared contracts/emulator and summary passed. Emulator JUnit: 139 test cases, 0 failures, 0 errors, 0 skipped. It repairs built-in project labels without changing stable IDs, prevents duplicate creation by canonical name, and wires the production project-create callback through `createOrSelectProject`.
- PR #596, #597, #598 and #599 are closed as superseded by merged #605, #607, #606 and #608 respectively. PR #594/#601/#602 are also closed as superseded. Do not reopen stale-base duplicates.
- PR #600 CI fix, #603 selector UI, #604/#610 ledger updates and #609 Core key-separation contract are merged as recorded in prior entries.
- The repository's post-merge push CI after #606 must still be checked independently; exact-head PR CI above is the evidence for the respective merges.

### Eleven workstreams — updated state

1. **Core / Outbox:** schema v12 is in Main; the signing-vs-encryption prerequisite is documented. No cross-Core payload sender/receiver is enabled. Next: separate owner-approved key-agreement identity and authenticated envelope encryption, then atomic enqueue/sequence, Inbox idempotency, signature/ACK verification and crash recovery.
2. **Backup & Recovery:** local rollback snapshot cipher now fails closed if its key is missing and removes partial decrypted output. Next: wire it into the actual restore staging/maintenance-gate path and test crash recovery; primitive alone is not full Backup completion.
3. **Android projects:** selector UI is merged and tested; canonical ID/name repair and duplicate prevention are merged and wired into project creation.
4. **Bridge:** client logical operation ID is merged and tested. Next: durable server Inbox keyed by sender+operation, authenticated receipt, idempotent append, signed ACK bound to event and owner generation, and restart recovery.
5. **Windows Desktop:** #600 Windows Desktop CI lane passed. End-to-end shared Core/Bridge handoff remains unverified.
6. **Windows Agent:** #600 Windows Agent CI lane passed. Production task execution, durable reconciliation and restart recovery remain open.
7. **iOS:** #600 iOS CI lane passed. Keep shared contracts aligned; no iOS-first expansion.
8. **CI/CD:** #600 corrected required status-context names and exact PR-head SHA summary; #600 merged after all nine required contexts passed. #603/#605/#606/#607/#608 exact-head summaries also verified their own PR head SHA.
9. **Provider security:** pure fail-closed context policy kernel merged. Next: durable owner grant storage, owner authentication/revocation, classification of actual context sources, Trace-before-dispatch, and enforcement in the real `AiProviderClient` send path.
10. **Token/GCU:** remain parked below Core/Backup/Bridge/Desktop.
11. **Helpers/agents:** remain below foundation work; no role expansion until safe task dispatch and recovery are implemented.

### Open integration risks (not marked DONE)
- Current Android/Windows installation identities expose signing keys; they do not provide a separate recipient encryption key. The Android task AES key is local-only. Cross-Core payload delivery must remain disabled until key agreement/envelope encryption is implemented.
- Outbox schema has no receiver Inbox implementation or runtime ACK verifier. A database row marked ACKNOWLEDGED must not be treated as cryptographic proof until sender/recipient identity, key epoch, event digest, owner generation and signature are verified in code.
- Provider policy is a pure kernel, not yet a dispatch guard. Never pass project/private context to providers based on a test-only grant or hardcoded approval.
- Backup cipher is a primitive; ensure actual rollback/restore path uses it and does not regenerate missing keys.

### Next work order
1. Verify the post-merge CI run for Main `4ab42bd587719276f563fcc33d5b39b9a225b402` to completion and retain its logs/artifacts.
2. Wire and test rollback cipher in production Backup/Restore.
3. Implement receiver Inbox + ACK verifier and distinct peer key agreement before Outbox sender/retry.
4. Wire provider-context policy into actual dispatch with durable owner grants and Trace.
5. Keep Windows Desktop/Agent/iOS on shared contracts and avoid expanding Token/agents until the foundation is reliable.


## Integration checkpoint — 2026-11-25 05:42 UTC (post-#612)

This entry supersedes earlier live-state descriptions above where they conflict. Earlier entries remain historical records and are not retroactively rewritten.

- Main before this checkpoint: `4396a7719dbe07e48f14db0c8ce6eb5d264309f8`.
- PR #612 merged by squash as `4396a7719dbe07e48f14db0c8ce6eb5d264309f8`. Scope: encrypt the local Core rollback journal with an installation-local Android Keystore AES-GCM key; validate the decrypted snapshot before replacing live database files; preserve legacy V2 recovery; fail closed on missing key/tampering and clean temporary plaintext.
- Exact PR-head CI run `45554381081` completed SUCCESS on head `42c9937f87ff86b9fc81beb90f5c96c731672884`. Android JVM: 316 tests, 0 failures, 0 errors, 0 skipped. Managed Android emulator: 143 tests, 0 failures, 0 errors, 0 skipped; JUnit verifier found one report with 143 test cases. Shared contracts and Debug APK passed. Windows Desktop, Windows Agent, iOS and workflow lint were skipped by change-aware routing, not tested.
- Closed PR #567 as superseded by #612 after diff comparison; the missing-key fail-closed and rollback-journal encryption scope is represented by #612. Do not reopen #567.
- Post-merge Main CI run `45555332895` for `4396a7719dbe07e48f14db0c8ce6eb5d264309f8` was IN_PROGRESS at this checkpoint. Shared contracts passed; Android JVM, managed emulator and Debug APK were still running. This is post-merge validation and must be checked separately; PR-head CI success is not a substitute for it.
- Current Outbox status: schema v12 only. There is still no atomic runtime enqueue/sequence allocator, sender, receiver Inbox, authenticated ACK verifier, retry worker or cross-Core delivery. Keep remote delivery disabled. Signing identity and payload-encryption key agreement remain separate prerequisites.
- Backup status: #612 supplies an encrypted rollback-journal primitive. Do not claim full production Backup/Restore acceptance until the actual restore staging path, maintenance gate, missing-key behavior and crash recovery are validated end-to-end.
- Android project selector: #603/#606 remain merged; #568 is a separate accessibility/workspace change stacked on large stale #558. #558 is not eligible for bulk merge; split and port only independently validated slices to current Main.
- Bridge #608 logical operation identity is merged; durable receiver Inbox/ACK/restart recovery remain open. Windows Desktop and Agent require their own applicable CI and end-to-end handoff validation. iOS remains lower priority than Core/Desktop. Token/GCU and helper expansion remain parked.
- The earlier live checkpoint in this file is stale on merge SHAs and open-PR status; use this entry plus live GitHub state for the next action. Do not mark plan steps DONE from PR existence or partial CI.
- Next execution: finish post-merge run `45555332895`; then implement one bounded Core Outbox primitive (atomic sequence allocation + idempotent local enqueue) with transaction/rollback tests, while preserving the no-remote-send gate. In parallel, split #558 and review the stale dependent PRs against current Main.

## Integration checkpoint — 2026-11-25 06:02 UTC (Outbox, clean-restore identity, Bridge CLI and chat selector)

This checkpoint supersedes earlier live-state descriptions above where they conflict. Earlier entries remain historical records.

- **Current Main observed:** `488235923b26794fabf1bc257ea889c7a1b59b44`.
- **PR #614 merged:** `a081d5391313c570be8ba396601a5259dd5600da`. Adds local transactional Outbox append with per-Core monotonic sequence allocation, exact idempotent replay validation (including signed-envelope and metadata equality), and rollback of sequence allocation on insert failure. Exact-head run `45555949176` completed SUCCESS: Android JVM 316 tests, managed emulator 145 tests (JUnit 1 report / 145 cases / 0 failures / 0 errors / 0 skipped), Shared contracts and Debug APK passed. Windows Desktop, Windows Agent, iOS and workflow lint were skipped by change routing. This is a local persistence primitive only: no sender, receiver Inbox, cryptographic peer key agreement, authenticated ACK verifier, retry worker or cross-Core send was enabled.
- **PR #615 merged:** `488235923b26794fabf1bc257ea889c7a1b59b44`. Adds an emulator regression test for portable restore onto a clean installation after deleting source noBackup identity metadata and the source Android Keystore signing key; verifies a fresh Core ID/public key and a new key epoch. Exact-head run `45556188150` completed SUCCESS: Android JVM 316 tests, managed emulator 144 tests (JUnit 1 report / 144 cases / 0 failures / 0 errors / 0 skipped), Shared contracts and Debug APK passed. Windows Desktop, Windows Agent, iOS and workflow lint were skipped. This is regression coverage, not physical-device restore acceptance.
- Post-merge CI for intermediate Main SHA `a081d5391313c570be8ba396601a5259dd5600da`, run `45557104799`, was cancelled after the subsequent Main update; its cancelled lanes and failed exact-head summary are not passes. The latest post-merge Main run at capture is `45557146141` for SHA `488235923b26794fabf1bc257ea889c7a1b59b44`: Shared contracts, Android JVM and Debug APK passed; managed emulator remained IN_PROGRESS. Other platform lanes were skipped. Complete the emulator and exact-head summary before reporting post-merge CI as passed.
- **Bridge PR #560** was closed as superseded after source comparison confirmed its shared HTTP client and enrollment facade files are already identical in current Main. Its only remaining CLI/test delta was ported to current-Main PR **#616**, head `711cf64d8f2daf3899b715a60605b89ae76d1ea7`, exact-head run `45557241418` IN_PROGRESS at capture. This adds explicit `--operation-id` parsing to the Desktop CLI and tests; receiver Inbox, authenticated ACK and end-to-end exactly-once delivery remain unimplemented.
- **Android PR #617** is a current-Main extraction from oversized #558, head `4db717bf93e77c379f6c2d0c326401411f3d0ec5`, exact-head run `45557622742` IN_PROGRESS at capture. It adds project switching in the chat header, accessible Compose click semantics, add/delete confirmation and project+agent draft keying; the existing home screen remains the launch screen. It includes the narrow click-semantics correction from #568; #568 was closed as superseded. It does not include agent/module selectors, chat action menu or direct-launch-to-chat changes. Oversized #558 remains open for further extraction; its DataManager and project-migration test files were verified identical to current Main and are not to be reimplemented.
- **Eleven workstreams — refreshed:** (1) Core Outbox: atomic local append is in Main; no peer delivery. Next protocol gate remains separately enrolled key-agreement keys and reviewed authenticated envelope encryption before any sender. (2) Backup: clean-install identity regeneration test is in Main; physical-device and interrupted-restore acceptance remain open. (3) Android: home selector and canonical project IDs are in Main; chat selector is #617 pending CI. (4) Bridge: stable logical client identity is in Main; CLI argument UX is #616 pending CI; durable receiver Inbox/ACK/restart recovery remain open. (5) Windows Desktop: no end-to-end Core/Bridge handoff claimed. (6) Windows Agent: no new acceptance; bounded diagnostics handler only. (7) iOS: no new validation; lower priority. (8) CI/CD: exact-head PR runs for #614/#615 passed; post-merge latest Main emulator is still pending. (9) Security: signing and payload-encryption keys remain distinct; no remote delivery. (10) Token/GCU: parked. (11) Helper intake: #560/#568 duplicates closed with replacement links; #558 still requires bounded extraction.
- **Next execution:** finish `45557146141`, `45557241418` and #617's exact-head run; merge eligible PRs only after all applicable required lanes and exact-head summaries pass; verify new Main SHA and its post-merge CI. Then extract the remaining agent/module/action-menu slice from #558 without changing the existing home-first launch behavior.
- No numbered 150-step acceptance item is marked DONE by these implementation slices alone.


### 2026-11-25 — GLAFIRA-GOV-W04
- Ported the mandatory autonomous defect-repair cycle to current Main without copying the stale ledger snapshot from #569; the existing GOV-W02 audit record was already present in Main.
- Added `docs/engineering/AUTONOMOUS_REPAIR_CYCLE.md` and a concise mandatory reference in `.github/copilot-instructions.md`.
- Rule: evidence → ownership/deduplication → in-scope correction → regression test → log inspection → repeat until pass or concrete blocker → evidence-based handoff.
- This is an operating instruction only; it grants no additional write, approval, merge, secret or external-side-effect permissions and does not alter the eleven workstreams or Program 150 completion count.
- Branch `governance/autonomous-repair-cycle-current-main-20261125`, based on Main `fd3dd39f5d6bbe0c4de4aa03d5fbea5060365371`; exact-head docs validation and Dispatcher are required before merge.


## Integration checkpoint — 2026-11-25 06:18 UTC (Bridge CLI, trusted peers, Android selector, dispatcher)

This checkpoint updates the live integration state after the previous Outbox/restore checkpoint.

- **Current Main observed:** `685ebfa7b60cc906275bec528fc34b984ba8133e`.
- **PR #616 merged:** `fd3dd39f5d6bbe0c4de4aa03d5fbea5060365371`. Desktop Bridge CLI now requires a stable explicit `--operation-id` for `CONVERSATION_APPEND`, supports both split and equals flag forms, and does not automatically retry uncertain writes. Exact-head CI run `45557241418` completed SUCCESS across applicable Android JVM, emulator, Shared contracts and Debug APK checks; Windows Desktop/Agent and iOS were skipped by change routing. This is the sender-side logical operation ID only; it does not prove receiver Inbox/ACK or exactly-once end-to-end behavior.
- **PR #619 merged:** `685ebfa7b60cc906275bec528fc34b984ba8133e`. Adds owner-gated trusted-peer signing-key enrollment, exact fingerprint matching, P-256 key validation, one active key per peer, monotonic key epochs, revocation and exact active-key lookup in noBackup storage. Exact-head CI run `45558047467` completed SUCCESS: JVM 316 tests; emulator 146 tests, 0 failures/errors/skips; Shared contracts and Debug APK passed. Windows Desktop/Agent and iOS skipped. This stores signing trust only; it does not create a payload-encryption key or enable peer transport.
- **PR #621 merged:** `f40bb2f723a1f5281248d3530d05d3775f5fe9d5`. Added `docs/engineering/AUTONOMOUS_REPAIR_CYCLE.md`, mandatory Copilot helper instructions and GOV-W04 ledger entry. Exact-head Dispatcher and docs-only CI completed SUCCESS; platform build lanes were correctly skipped. Stale #569 was closed as superseded.
- **Trusted-peer acceptance tests:** stacked #620 completed SUCCESS on the #619 dependency head: 316 JVM tests and 153 emulator tests, 0 failures/errors/skips. Because squash-merge of #619 changed ancestry, the tests were copied to clean current-Main test-only PR **#623** (head `906ff4180fe6eb6ba4d62320cc551eba2b6f1cfb`). Its exact-head run `45559238671` has JVM, Shared contracts and Debug APK passed; managed emulator is still IN_PROGRESS. #620 is closed as superseded by #623. Old #564/#565 are closed as superseded by #619/#623.
- **Android chat project selector:** #617 remains open, current head `0c5be1232ba477ce4363ad013eeb51e76ddf4d24`. Its first exact-head run `45557816635` completed with 147 test cases and one failure: `StaleObjectException` at `MainActivitySmokeTest.kt:53` while clicking the chat project selector. The source compiled and the rest of the suite completed; this was a test accessibility-node race, not an app compilation failure. Added an eight-attempt fresh-node click helper and explicitly retained the chat back arrow; new exact-head run `45558797691` has JVM 316, Shared contracts and Debug APK passed; emulator is still IN_PROGRESS. #568 is closed as superseded by #617. Oversized #558 remains Draft; #617 is only the project-selector slice, while agent selector and module/action-menu remain to be extracted separately.
- **Dispatcher reliability:** stale #555 was closed and its unique workflow patch ported to current-Main PR **#622**, head `1992dcd2d034346a4c3cc0b206870c0590788be3`. The exact-head run `45559149158` has Workflow lint, Android JVM, Debug APK, Shared contracts, iOS, Windows Desktop and Windows Agent successful; Windows Desktop reports 200 tests passed and app build succeeded (with existing CA1416 analyzer warnings in platform-specific tests); Windows Agent reports 116 tests passed and build succeeded with 0 warnings. Managed emulator remains IN_PROGRESS, so exact-head summary and merge are pending. PR #622 is the cross-platform dispatcher fallback validation; it is not merged.
- **Post-merge Main validation:** run `45558854191` for Main SHA `685ebfa7b60cc906275bec528fc34b984ba8133e` has JVM 316, Shared contracts and Debug APK successful; managed emulator remains IN_PROGRESS. Do not report post-merge CI as fully passed until the emulator and exact-head summary finish.
- **Eleven workstreams — refreshed:** (1) Core local Outbox append (#614) and trusted signing-peer registry (#619) are in Main; Inbox/ACK, authenticated envelope and key agreement remain absent. (2) Backup rollback encryption (#612) and clean-install identity regeneration test (#615) are in Main; interrupted/physical-device restore acceptance remains open. (3) Android home selector and canonical identities are in Main; chat project selector #617 awaits emulator. (4) Bridge stable CLI operation ID #616 is in Main; receiver Inbox/ACK remains open. (5) Windows Desktop lane passed 200 tests/build in #622's current source, but no end-to-end Core handoff is claimed. (6) Windows Agent lane passed 116 tests/build in #622's current source, but no end-to-end task acceptance is claimed. (7) iOS compile lane passed in #622; feature parity remains deferred. (8) Dispatcher exact-head fallback #622 is awaiting emulator and exact-head summary. (9) Signing trust is now stored; peer payload encryption/key agreement is still a security gate. (10) Token/GCU remains parked. (11) Helper repair-cycle policy #621 is in Main; duplicate stale PRs #555/#560/#564/#565/#568/#569/#620 were closed with current-Main replacements.
- **Next execution:** finish exact-head runs `45558797691`, `45559238671`, `45559149158` and post-merge Main run `45558854191`; inspect JUnit/Windows/iOS logs, fix any source/test failure, merge #617/#623/#622 only after their applicable gates pass, and verify the resulting Main SHA plus post-merge CI. Then extract the remaining agent selector and module/action-menu pieces from #558.
- No Program 150 item is marked DONE by these integration slices alone.


### Addendum — 2026-11-25 06:19 UTC
- **PR #617 merged:** `058fc1bb0f442a24af7316393783598b6141d84e`. Current-head run `45558797691` completed SUCCESS: Android JVM 316 tests, managed emulator 147 tests (0 failures/errors/skips), Shared contracts and Debug APK passed. Windows Desktop/Agent/iOS/workflow lint skipped by Android-only change routing. The earlier StaleObjectException was resolved with fresh accessibility-node retries; the back arrow was preserved and tested.
- **Post-merge Main run:** `45559713041` for Main SHA `058fc1bb0f442a24af7316393783598b6141d84e` is IN_PROGRESS at capture; Android JVM, Debug APK and Shared contracts passed; managed emulator remains in progress. Do not mark post-merge CI complete yet.
- **PR #622:** exact-head run `45559149158` has Workflow lint, Android JVM, Debug APK, Shared contracts, Windows Desktop, Windows Agent and iOS all successful; Windows Desktop reports 200/200 tests and app build success (existing CA1416 warnings in platform-specific tests), Windows Agent reports 116/116 tests and build success. Managed emulator is still IN_PROGRESS; exact-head summary and merge remain pending.
- **PR #623:** clean-current-Main test-only trusted-peer acceptance PR; exact-head run `45559238671` has Android JVM, Shared contracts and Debug APK successful; managed emulator remains IN_PROGRESS. The earlier stacked #620 run passed 153 emulator cases, but #623 must complete its own exact-head emulator and summary.
- The previous #624 checkpoint head `2a7b4eeca2a8b30117b439262f3f3408d18d2261` passed Dispatcher and exact-head documentation validation. This addendum changes the ledger head, so the updated PR #624 must complete fresh exact-head validation before merge.


## Integration checkpoint — 2026-11-25 06:26 UTC (dispatcher and trusted-peer tests merged)

- **Current Main observed:** `8a3e9ec375e5ae50dc6970798963906ae94ec553`.
- **PR #622 merged:** `660cc765c328d21ad82cef26eb00a6beec7c9b86`. Exact-head run `45559149158` completed SUCCESS across all lanes: Android JVM 317, managed emulator 146 (0 failures/errors/skips), Debug APK, Shared contracts, Workflow lint, iOS, Windows Desktop and Windows Agent. Windows Desktop: 200/200 tests and build succeeded; existing CA1416 platform analyzer warnings in Windows-specific test call sites. Windows Agent: 116/116 tests and build succeeded with 0 warnings. This PR restores exact-head Actions/REST fallback in the dispatcher and is now in Main.
- **PR #623 merged:** `8a3e9ec375e5ae50dc6970798963906ae94ec553`. Adds only the current-Main trusted-peer instrumentation file. Exact-head run `45559238671` completed SUCCESS: JVM 316, emulator 153 (0 failures/errors/skips), Shared contracts, Debug APK and exact-head summary. The earlier stacked #620 run also passed 153 emulator cases but was closed after copying the tests to the clean-main #623 branch.
- **Post-merge run after #622:** `45560054972` for SHA `660cc765c328d21ad82cef26eb00a6beec7c9b86` completed all non-emulator lanes successfully: Android JVM 317, Debug APK, Shared contracts, Workflow lint, iOS, Windows Desktop and Windows Agent. Its emulator lane was cancelled when #623 advanced Main; its exact-head summary consequently failed. Do not call this a fully successful post-merge run.
- **Latest post-merge run:** `45560473700` for Main SHA `8a3e9ec375e5ae50dc6970798963906ae94ec553` is IN_PROGRESS at capture. Shared contracts and Debug APK passed; Android JVM and managed emulator remain IN_PROGRESS. Windows Desktop, Windows Agent, iOS and workflow lint are skipped by test-only change routing. Wait for the exact-head summary before reporting final Main validation.
- **Current split parent #558:** remains Draft and must not merge. #617's chat project selector is now in Main. Remaining independent slices are the agent selector and module/chat-actions menu. The home-first launch behavior is preserved; no direct-launch-to-chat change is authorized.
- **Stale PR reconciliation:** #555 closed in favor of #622; #560 in favor of #616; #568 in favor of #617; #569 in favor of #621; #564 in favor of #619; #565 and #620 in favor of #623. #556/#559 were closed after their unique content was already in Main or ported to clean replacements. #558 remains the tracking parent.
- **Eleven workstreams — refreshed:** (1) Core local Outbox append (#614), trusted signing-peer registry (#619) and trusted-peer tests (#623) are in Main; separate ECDH key agreement, authenticated encrypted envelope, durable Inbox/ACK and sender/receiver workers remain open. (2) Backup rollback encryption (#612) and clean-install identity regeneration acceptance (#615) are in Main; interrupted/physical-device restore acceptance remains open. (3) Android home selector, canonical project identity and chat project selector (#603/#606/#617) are in Main; agent/module/action-menu slices remain. (4) Bridge stable CLI operation ID (#616) is in Main; receiver Inbox/ACK remains open. (5) Windows Desktop lane passed 200 tests/build in #622; no end-to-end Core handoff claimed. (6) Windows Agent lane passed 116 tests/build in #622; no end-to-end task acceptance claimed. (7) iOS build lane passed in #622; feature parity remains deferred. (8) Dispatcher fallback (#622) is in Main; current post-merge Android CI remains in progress. (9) Signing trust is in Main; separate payload key agreement remains a hard security gate. (10) Token/GCU remains parked. (11) Helper repair-cycle governance (#621) and append-only execution evidence (#624) are in Main.
- **Next execution:** finish `45560473700` and inspect JUnit reports; if successful, continue with the next Core security gate (separate key-agreement identity lifecycle) before any Inbox transport. Then split the remaining #558 agent selector and module/action menu into bounded PRs, each with its own acceptance test and merge.
- No Program 150 acceptance item is marked DONE solely from these merged slices.


## Post-merge validation addendum — 2026-11-25 06:34 UTC

- **Main SHA:** `8a3e9ec375e5ae50dc6970798963906ae94ec553`.
- **Latest Main run:** `45560473700` completed SUCCESS on that exact SHA. Android JVM: **317 test cases**, 0 failures/errors/skips. Managed emulator: **154 test cases**, 0 failures/errors/skips. Debug APK and Shared contracts passed; Exact-head CI summary passed. Windows Desktop, Windows Agent, iOS and Workflow lint were skipped by the change-aware selector for this Android-only test change; they are not counted as passes.
- **Emulator configuration audit:** current `.github/workflows/android.yml` already uses KVM, API 35 `google_apis`, Pixel 2 x86_64, 2 GB RAM, a 900-second emulator boot timeout, disabled snapshots/animations and a JUnit verifier that rejects empty or skipped test reports. The earlier `Timeout waiting for emulator to boot` log belongs to an older workflow run/revision; it is not evidence that the current Main configuration still fails. An explicit `adb wait-for-device` / `sys.boot_completed` probe is not currently present. Add it only with a bounded timeout and after confirming it improves the current runner rather than duplicating the emulator action's own boot wait. Do not switch to `aosp_atd` without checking Google APIs dependencies in the instrumentation suite.
- **Acceptance boundary:** this confirms managed-emulator execution only. It does not satisfy physical-device acceptance on the owner's Android phone or a real Android↔Windows task handoff.
- **Next P0 gate:** resolve the transport/security design for separately authenticated Core-to-Core task delivery. Main already contains the local Outbox append, trusted signing-peer registry and tests; no Inbox/ACK sender/receiver path is enabled. Keep payload delivery disabled until the receiver identity, encryption channel, durable Inbox receipt and exact ACK are implemented and tested.

## Work item reservation — 2026-11-25 07:20 UTC

- **Work Item:** `BRIDGE-VAULT-01`; parent Program 150 Step 68; Streams 3 (Bridge) and 7 (CI/CD/security).
- **Base:** `a5369a8ef6e1a4ee4a2c088f805cf749e92b9cc2`; branch `security/desktop-vault-scoped-use-20261125`.
- **Deliverable:** synchronous `loadAndUseVault` for one-shot Bridge operations; clear owned credential/passphrase buffers on success and exception; migrate `postFromVault`; add lifecycle tests.
- **Allowed paths:** `DesktopBridgeCredentialVault.kt`, `DesktopBridgeEnrollmentFlow.kt`, `DesktopBridgeCredentialVaultTest.kt`, this ledger.
- **Explicit exclusion:** the long-running CLI task worker keeps its existing shutdown-bound secret lifetime because its executor must retain credentials until all in-flight handlers stop. It is not safe to force a callback-finally wipe while that worker is still active; this exception is documented and remains a separate scoped-lease follow-up.
- **Acceptance:** Desktop Bridge JVM tests pass on exact PR head; success/failure callbacks wipe credentials and consumed passphrase; no change to vault file format or pairing protocol.
- **Status:** RESERVED; implementation not yet accepted.

## Work item execution update — 2026-11-25 07:18 UTC

- First exact-head run `45566241596` completed. `desktop-bridge:test` executed 58 tests; two new scoped-callback tests failed because the test fixtures used different import and use passphrases. This is a test-fixture mismatch; production vault validation was not weakened. Shared contracts and Android debug APK contracts passed; emulator acceptance completed successfully. Exact-head summary correctly failed because Android JVM tests failed.
- Corrected both fixtures to use the same passphrase. Next step is one exact-head CI run on the corrected commit; no merge until JVM tests and exact-head summary pass.


## Integration checkpoint — 2026-11-25 07:53 UTC (Vault scoped-use and hierarchical WBS governance)

- **Main SHA at checkpoint:** `a1f9cc40b209616f4a3ef5a90d721d2226579090`.
- **PR #626 merged:** `0f8c4358c53bf74451d5e406a482be58421cfdc4`. `DesktopBridgeCredentialVault.loadAndUseVault` is now in Main for one-shot credential operations; `postFromVault` uses the scoped API. Exact-head CI run `45567161531` completed SUCCESS: Android JVM, emulator, Shared contracts, Debug APK and exact-head summary passed. Windows Desktop, Windows Agent, iOS and Workflow lint were skipped by change routing. Dispatcher run `45567161506` completed SUCCESS. Long-running worker credentials remain alive until worker shutdown; do not wipe them at a callback boundary while in-flight handlers still need them.
- **PR #628 merged:** `a1f9cc40b209616f4a3ef5a90d721d2226579090`. Added mandatory hierarchical dotted-decimal WBS standard, root `AGENTS.md`, and execution-control enforcement. Exact-head change-aware CI `45571539129` completed SUCCESS; Android JVM, emulator, Shared contracts, Windows Desktop/Agent, iOS, Workflow lint and Debug APK lanes were skipped because this was a documentation-only change. Dispatcher reconciliation `45571539130` completed SUCCESS. No platform test pass is claimed from skipped lanes.
- **New mandatory hierarchy:** `1 GLAFIRA`; `1.1`–`1.11` permanent subprojects corresponding to the eleven workstreams; `1.1.1` chapters; deeper dotted-decimal levels down to executable steps. Existing Program 150 step IDs remain historical acceptance references and must be mapped to WBS IDs, not renumbered. Every participant must reserve one leaf step, obey predecessors, own exclusive files and report evidence before starting the next dependent step.
- **Auditor follow-up:** issue [#629](https://github.com/micronizationlab/glafira-ai-hub/issues/629) records 31 evidence-based questions and requires a KEEP/SIMPLIFY/ADOPT/REWRITE/REMOVE/NEEDS-MORE-EVIDENCE decision matrix. No architecture reset is authorized by the audit request itself.
- **Post-merge CI limitation:** the available commit-workflow lookup exposes PR-triggered runs only; it returned no post-merge run for merge SHA `a1f9cc40b209616f4a3ef5a90d721d2226579090`. Therefore PR exact-head CI and dispatcher success are recorded, but post-merge Main CI is not claimed as passed.
- **Next eligible work:** reconcile the live Program-150 ledger and map active P1/P2/P3 acceptance steps to hierarchical WBS IDs; then continue Core Inbox/ACK and secure peer key agreement in dependency order. Keep payload delivery disabled until authenticated encryption, durable Inbox receipt and exact ACK are implemented and tested.
- **No Program-150 acceptance item is marked DONE solely because PR #626 or #628 merged.**


## Integration checkpoint — 2026-11-25 07:56 UTC (ledger merge and active Core PR triage)

- **Main SHA at checkpoint:** `b7abe6f4bc3cf11e62f07f98c6c4f2038865d642`.
- **PR #630 merged:** `b7abe6f4bc3cf11e62f07f98c6c4f2038865d642`. Exact-head documentation CI `45571727989` and Dispatcher reconciliation `45571727975` both completed SUCCESS. All platform lanes were intentionally skipped by change-aware routing; no platform pass is claimed.
- **PR #627 ownership-transfer receiver:** exact-head CI `45570418926` and Dispatcher `45570419011` completed SUCCESS. It remains Draft and is not merge-ready: +915/-2 across 7 files exceeds the 200-line PR ceiling. Coordinator review comment `7156389124` requests dependency-ordered extraction and additional concurrency/rollback/key-revocation tests. No ownership-transfer acceptance is marked DONE.
- **PR #41 Core-1B memory/Trace:** remains open and must not be merged as a whole. Coordinator review requires reusing the canonical TaskStore/TraceStore database rather than creating a parallel `glafira_core.db` and second Trace authority; the original aggregate also exceeds the PR size ceiling.
- **PR #558 Android workspace selector:** remains Draft/oversized parent; already merged chat project-selector slice is in Main. Extract only remaining unique agent-selector and module/action-menu work as separate small PRs.
- **Audit follow-up issue #629:** created with 31 evidence-based questions, mandatory source/commit/test proof and a KEEP/SIMPLIFY/ADOPT/REWRITE/REMOVE/NEEDS-MORE-EVIDENCE matrix. It authorizes assessment only, not automatic architecture changes.
- **Current next Core gate:** the normative Dual-Core contract states that signing trust does not provide payload encryption. Separate key agreement, authenticated envelope encryption, durable receiver Inbox, exact ACK and sender/receiver workers are still required. Keep cross-Core payload delivery disabled until these are implemented and accepted.
- **Post-merge CI visibility:** the connected workflow lookup returns PR-triggered runs only. No post-merge run was returned for the ledger merge SHA at capture time; this is not recorded as a pass.


## Work item execution checkpoint — 2026-11-25 08:10 UTC

- **WBS:** 1.1 Core / 1.1.1 ownership and peer trust / 1.1.1.1 Android receiver apply; supporting streams 1.5 Android, 1.7 CI/CD & Security, 1.11 Integration. Parent issue #366 remains open.
- **Work item:** `CORE-OWNERSHIP-02`; replacement branch `core/android-ownership-transfer-transaction-main-20261125` is based on current Main `5baf5d617d454c1f283cef82ff9a2cfd701df254`.
- **Implementation:** trusted-peer registry wiring in the application-scoped runtime; synchronized active-peer trust lease; P-256/P1363 signature, fingerprint/epoch, recipient, validity, payload, idempotency, effect-risk, approval, generation and state-version validation; queued/no-live-lease requirement; one-use owner session; atomic owner CAS, approval/live-run-grant/expired-lease invalidation, durable replay receipt and redacted Trace append in canonical TaskStore DB.
- **Tests:** apply/duplicate/restart; invalid signature; wrong recipient; expiry; revoked peer; nonce replay; stale generation; live/expired lease; grant and approval invalidation; rollback; concurrent delivery. Prior exact-head run `45570418926` passed Android JVM (320), emulator (161), shared contracts and Debug APK; Dispatcher `45570419011` passed. Windows Desktop, Windows Agent, iOS and Workflow lint were skipped.
- **Reconciliation:** the original PR #627 could not merge because its base was three commits behind current Main and GitHub reported merge conflicts. The replacement branch copies the six runtime/test files onto current Main; newer WBS and ledger entries are preserved. The owner explicitly waived the 200-line size preference for this PR only; correctness and CI gates remain mandatory.
- **Status:** awaiting exact-head CI after reconciliation. No merge or acceptance is claimed. Payload delivery remains disabled; authenticated encryption, durable Inbox/ACK, sender and full Android↔Windows E2E remain separate gates. Physical-device acceptance remains outstanding.

## Core ownership-transfer backup compatibility correction — 2026-11-25 09:22 UTC

- **Work item:** CORE-OWNERSHIP-02 / issue #366; cross-stream blocker #644; backup acceptance #25.
- **Finding:** the new device-local table `core_ownership_transfer_receipts` was absent from `GlafiraPortableCoreSnapshot.NON_PORTABLE`, causing the unknown `core_%` table guard to reject backup export after transfer-store initialization.
- **Correction:** commit `b6f153dceb80b2c6e4f6f8487a3afbbdcdc2d228` adds the table to the explicit NON_PORTABLE list. This preserves the anti-replay receipt locally and excludes it from portable snapshots; the unknown-table guard remains strict.
- **Regression test:** commit `1be9b8da94c0f372d4998a7756190308723b24d8` adds a managed instrumentation scenario: create archive with receipt table initialized, apply transfer, restore the earlier archive, and assert the device-local receipt survives. Commit `67f7f28fbe2cd8312b0510b6fb7da7b39e2da9f1` corrects the passphrase buffer clear literal.
- **Branch reconciliation:** the three commits were fast-forwarded from `core/android-ownership-transfer-transaction-main-20261125` onto the actual PR head branch `core/android-ownership-transfer-transaction-20261125` using expected old head `08edface22f5f8013b8cb1ca5c6dec5d367a6166`; update_ref succeeded without force. The PR diff now includes the snapshot allowlist and regression test.
- **Validation:** the previous CI/Dispatcher success on `08edface...` does not validate these changes. No new exact-head run has yet been returned for `67f7f28...`; do not claim a pass. #644 remains open until current-head CI and review pass.
- **Safety:** cross-Core payload delivery remains disabled; no physical-device acceptance is claimed.

## Backup restore regression correction and exact-head failure — 2026-11-25

- **Run:** PR #627 exact-head CI #45583369599 on head 54e9f21efbb589eb011bb6d0a4fa86ce5d5efbd0. Android JVM, Debug APK and Shared contracts passed; managed emulator completed 162 tests with 1 failure, 0 errors, 0 skipped. Exact-head summary failed. Artifact #15008301072 contains diagnostics.
- **Failure:** new test initially expected the device-local transfer receipt to survive restore. Source inspection proved the restore contract intentionally deletes all NON_PORTABLE tables, including ownership rows, leases, approvals, outbox and receipts, and marks restored nonterminal tasks WAITING_FOR_OWNER. The test expectation was wrong; this is not an emulator timeout.
- **Correct invariant:** after restore, the receipt and ownership row are absent, the task is WAITING_FOR_OWNER, and replay of the old signed transfer is rejected as TASK_NOT_FOUND. This proves the restore owner-reset boundary prevents transfer replay until fresh owner authority is established.
- **Correction:** commit `16c591abb4ab4e37aebc7c9862d7eed2ca2110d9` replaces the incorrect receipt-survival assertion with the complete owner-reset/replay-rejection test. Issue #644 now records this correct acceptance condition.
- **Validation:** new exact-head CI must run against the updated branch. Do not report PR #627 as green until emulator, JVM, APK, shared contracts and exact-head summary pass. Prior run failure remains recorded.

## Core PR branch reconciliation onto current Main — 2026-11-25

- Main advanced by the owner-approved documentation ADR commit `ea2647ff99512702f6f584171d8e6159b6ac14b1` while PR #627 was in flight. The original PR branch was therefore one commit behind and not mergeable.
- Created `core/android-ownership-transfer-mainline-current-20261125` from current Main and copied the exact eight changed files from PR #627, including the latest corrected backup restore test and all prior implementation. Compare against Main shows 8 changed files; no additional or removed code paths.
- The replacement branch is ready to move the canonical PR #627 head with an expected-old-SHA lease. This is a branch-history reconciliation only; it preserves the file contents and is not a direct Main code push. Fresh exact-head CI is mandatory after the ref update.


## MaintenanceGate contention test — 2026-11-25 (integrated after Core ownership receiver)

- **Work item:** GLAFIRA-S016-W01 / WBS 1.1.4; tracker #638, sprint #634; PR #648.
- **Change:** host-JVM regression test holds an execution lease, enters exclusive maintenance, verifies 100 waiters remain suspended, then releases maintenance and verifies all 100 resume; optional ThreadMXBean CPU measurement is reflection-only and safely unavailable on unsupported VMs.
- **Exact-head evidence before reconciliation:** CI #45599259011 passed Android JVM (321 tests, 0 failures/errors/skips), Android Debug APK and Shared contracts; emulator/iOS/Windows/workflow lint were skipped by change-aware routing. Dispatcher #45599259055 passed.
- **Integration note:** PR branch conflicted after Core receiver PR #627 merged. The branch is reconciled onto Main with the concurrency test preserved and this ledger entry appended to the current Main ledger. Fresh exact-head CI is required for the reconciled head.
- **Scope:** test-only; no production MaintenanceGate behavior changed. Host-JVM evidence does not imply emulator or physical-device acceptance.


### 2026-11-25 — GLAFIRA-CORE-W07 / Backup lifecycle + stale-claim regression
- Main baseline: `ca394963b9e57cf7763d252a465052cea32dc089` (PR #653 merged after exact-head CI run `45604243733` completed SUCCESS, including Android JVM, APK, Shared Contracts, managed-emulator instrumentation and exact-head summary; Security Scan `45604243608` and Dispatcher `45604243592` also SUCCESS). PR #653 closes the production lifecycle gap where the installation-local rollback AES key survived successful journal cleanup. Post-merge Main CI is not yet confirmed.
- P1 Core / issue #381: fresh Main audit confirms owner-aware claim tokens and owned transition/result persistence already exist, with instrumentation for generation changes and same-generation stale claims. The remaining gap in the current regression was asserting that rejected stale writes leave task history and ownership state_version unchanged. New focused test PR adds those assertions after a retry/reclaim race and also asserts no result row is written. Exact-head CI is pending; this is additional evidence toward Program step 16, not completion of step 16.
- Program 150 denominator remains unchanged: 27/150 (18.0%); expanded 200-item ledger 27/200 (13.5%). Do not increment either count for PR #653 or this test-only slice. Step 16 remains OPEN until the full claim → handler → progress → result → ACK → restart and failure-injection matrix is demonstrated.
- 11-stream cycle: (1) Core stale-claim non-mutation regression; (2) Backup #653 integrated; (3) Bridge receiver Inbox/ACK still open; (4) Desktop Core/Hub integration remains open; (5) Android managed-emulator acceptance for #653 passed, physical device remains separate; (6) iOS remains separate and is not implied by Android-only CI; (7) Security Scan and Dispatcher passed on #653 exact head; (8) Agent durable Core reconciliation remains open; (9) Token calculator only; (10) Multi-AI provider dispatch enforcement remains open; (11) helper/PR intake reconciled against current Main. No agent priority expansion.


## 11-stream execution checkpoint — cycle 1/3 — 2026-11-25

- **Main at checkpoint start:** `cf5877d1ddc58d4e29cd4f8503f8a03bdb8e7cf4`.
- **PR #657 merged:** `272e904af43ce9f0780216bb1abbffbe2a087c26`. Added `.amazonq/rules/glafira-project.md` with scoped-task, Kotlin/Gradle compatibility, Core-first priority, branch/PR, security, testing and owner-review rules. Exact-head checks: CodeRabbit, Security Scan and Dispatcher SUCCESS; platform-specific build/test jobs were intentionally SKIPPED because the change was documentation-only. No Android/device acceptance is implied.
- **PR #654 merged:** `79a6846c004b58ba5289f5dca0df6d12c915236f`. Added the stale-claim regression asserting that rejected stale writes leave task state RUNNING, ownership state_version and history unchanged, and do not create a result row. Exact-head CI run `45609651987`: Android JVM, Debug APK contracts, Shared contracts, managed-emulator acceptance, secrets scan and exact-head summary SUCCESS; iOS, Windows Desktop/Agent and workflow lint SKIPPED by change-aware routing. CodeRabbit marked its earlier actionable finding addressed in commit `64d26f6`; latest review produced no further actionable comments. PR #654 was merged after the exact-head checks.
- **PR #653 Backup lifecycle fix:** confirmed merged at 11:42 UTC. Its earlier exact-head Android JVM/APK/Shared Contracts/managed-emulator, Security Scan and Dispatcher evidence is recorded above; post-merge Main validation must be checked independently.
- **Post-merge Main validation:** Main CI run `45612114786` and Dispatcher `45612154239` were still IN_PROGRESS at checkpoint capture. Do not mark post-merge validation complete until their final conclusions are retrieved.
- **Amazon Q onboarding:** issue [#656](https://github.com/micronizationlab/glafira-ai-hub/issues/656) was corrected from the malformed `/q hewlp` placeholder into a read-only first-pass repository assessment. The `/q dev` request permits exactly one Markdown report under `docs/agents/`; application code, Gradle, workflows, dependencies, security settings and `main` are explicitly out of scope. No Amazon Q output or PR has been observed yet.
- **11-stream status:** (1) Core — stale-claim non-mutation test merged; full claim→handler→progress→result→ACK→restart/failure-injection matrix remains OPEN. (2) Backup & Recovery — PR #653 lifecycle correction merged; verify post-merge Main and retain restore/recovery matrix as OPEN. (3) Bridge — durable receiver Inbox, authenticated payload encryption and exact ACK remain OPEN; payload delivery stays disabled. (4) Windows Desktop — Core/Hub integration and end-to-end acceptance remain OPEN. (5) Android — exact-head JVM/APK/emulator evidence exists for PR #654; physical-device acceptance remains OPEN. (6) iOS — separate build and acceptance remain OPEN; no Android result is attributed to iOS. (7) CI/CD & Security — PR #654 and #657 exact-head scans/dispatcher passed; post-merge Main runs remain pending at capture. (8) Agent framework — durable Core integration and helper onboarding remain OPEN; Amazon Q is assessment-only until a separate owner instruction. (9) Token — calculator/economics only; remains deferred and cannot displace P1–P3. (10) Multi-AI — provider dispatch enforcement and quota/degraded-mode acceptance remain OPEN. (11) Integration/governance — Amazon Q rules merged; CodeRabbit remains reviewer; all helper PRs remain subject to exact-head CI and owner-controlled merge.
- **Program 150:** keep the denominator and completion count unchanged at 27/150 (18.0%); expanded ledger 27/200 (13.5%). Neither PR #654 nor documentation-only PR #657 closes an end-to-end acceptance item. Step 16 remains OPEN.
- **Next cycle:** continue P1 Core and P2 Backup/Recovery implementation and tests; check post-merge Main CI; inspect active PRs for small independently verifiable slices. No auto-merge, no broad refactor, no expansion of agent-role scope.


## WBS registration correction — Backup rollback plaintext-canary regression — 2026-11-25

- **WBS leaf:** `1.2.1.1.1` — Verify plaintext metadata cannot escape into rollback-journal artifacts.
- **Hierarchy:** `1.2` Backup and Recovery → `1.2.1` Local rollback-journal confidentiality and integrity → `1.2.1.1` Snapshot-at-rest regression verification → `1.2.1.1.1` Canary scan of journal/cache artifacts.
- **Legacy Program 150 mapping:** steps 25 / 136 / 158 are related acceptance references only; this leaf does not complete any of them.
- **Tracker / implementation:** issue #566; test PR #661, branch `test/backup-journal-plaintext-canary-20261125`, head `174ec4cb5d2051ddd72aaede17add6a8e6c9028b`. The test seeds and reads back `core_tasks.last_error` and `core_task_history.reason`, runs the real `prepareRollback()` path, scans journal/cache files for the canary, and asserts no decrypted recovery temp remains.
- **Governance correction:** the PR was opened before this leaf was registered. This entry records the discovered omission transparently; it is not represented as a pre-implementation reservation. All subsequent work must reserve its WBS leaf before editing.
- **Status:** `IN_REVIEW`; exact-head Android JVM, APK and Shared Contracts passed; managed-emulator instrumentation is still running at registration time. Security Scan and Project Dispatcher passed. No merge or Program 150 completion is claimed.
- **Acceptance boundary:** process-death recovery, ENOSPC, missing-key, tamper/truncation, WAL/SHM cleanup and fail-closed Core blocking remain outside this leaf and must be tracked as separate sequential leaves before implementation.


## 11-stream execution checkpoint — cycle 2 — 2026-11-25

- **Main baseline:** `d52c1a46e345346dfbc0150b260b540561ec723f`. Owner WBS registration PR #662 is merged as Main commit `d52c1a46e345346dfbc0150b260b540561ec723f`; its docs-only change-aware CI and Project Dispatcher both completed SUCCESS. Platform lanes were SKIPPED by routing, not passed.
- **P2 Backup / PR #661 merged:** merge commit `c2e980612bc0dc5f6856340c704adf2892498715`. Exact-head run `45613626092` completed SUCCESS for Android JVM, Debug APK, Shared Contracts, managed-emulator instrumentation and exact-head summary; Security Scan `45613626174` and Dispatcher `45613626105` SUCCESS. This completes only issue #566 acceptance item 1: a verified canary in `core_tasks.last_error` and `core_task_history.reason` is absent from all scanned rollback-journal/cache files after the real `prepareRollback()` path, with no decrypted recovery temp left behind.
- **Post-merge distinction:** Main push CI run `45614983384` for #661 merge commit was CANCELLED after the subsequent owner WBS-registration push superseded it. This does not negate the successful exact-head emulator test, but post-merge Main Android validation remains unconfirmed. PR #653 Main run `45606972495` and PR #654 Main run `45612114786` were also cancelled/unconfirmed as previously recorded. Do not count cancellation as pass or product test failure.
- **WBS governance correction:** owner PR #662 registered leaf `1.2.1.1.1` after implementation PR #661 had already been opened. The registration is transparent and useful for traceability, but it was not a pre-edit reservation. Its original `IN_REVIEW` label is superseded by the merged evidence above: leaf acceptance is now **PASS for the bounded canary scope only**. Future work must reserve its WBS leaf before code changes.
- **Issue #566 remains OPEN:** acceptance item 1 is complete. Process-death at durable boundaries; coordinator-level fail-closed behavior for missing key, wrong passphrase, tamper/truncation; ENOSPC/interrupted writes; WAL/SHM and cleanup-failure canary scans; and proof Core remains blocked while last known-good state remains recoverable are still open. Do not close #566 or mark provider/clean-device restore issues complete.
- **PR #660:** closed unmerged because owner PR #662 changed the same ledger file and made the branch non-mergeable. Its validation correction is carried forward in this checkpoint; no force update or conflict bypass was used.
- **11 workstreams:** (1) Core — #654 stale-claim non-mutation regression merged; complete claim→handler→progress→result→ACK→restart/failure matrix remains OPEN. (2) Backup & Recovery — #653 lifecycle fix and #661 canary test merged; #566 recovery/failure matrix remains OPEN. (3) Bridge — durable authenticated Inbox, exact ACK, replay/idempotency and owner handoff remain OPEN; delivery stays disabled until accepted. (4) Windows Desktop — Core/Hub integration and two-machine end-to-end acceptance remain OPEN. (5) Android — exact-head emulator evidence passed for #654 and #661; post-merge Main CI and physical-device acceptance remain separate/unconfirmed. (6) iOS — separate build/device acceptance remains OPEN; no Android result is attributed to iOS. (7) CI/CD & Security — #661 exact-head Security Scan and Dispatcher passed; post-merge Main Android runs have cancellations and are not passes. (8) Windows Agent — no new implementation; lower priority than Core/Backup/Bridge/Desktop. (9) Token — calculator/economics only; no issuance, wallet or payments. (10) Multi-AI/providers — routing, quota enforcement and data-sharing boundaries remain OPEN. (11) Integration/governance — owner WBS registration #662 merged; CodeRabbit and GLAFIRA review remain required, with exact-head checks and owner-controlled merge.
- **Program 150:** unchanged at 27/150 (18.0%); expanded ledger 27/200 (13.5%). The bounded canary test does not complete legacy steps 25 / 136 / 158. Step 16 remains OPEN.
- **Next P2 slice:** add process-death recovery tests at durable journal/marker/restore boundaries, starting with the smallest deterministic boundary and a WBS reservation before editing. Continue P1 Core acceptance in parallel; do not widen agent scope.


## WBS reservation — Core Outbox transaction-aware append primitive — 2026-11-25

- **WBS leaf:** `1.1.2.1.1` — Add a caller-transaction-aware Core Outbox append primitive with rollback/idempotency tests.
- **Hierarchy:** `1.1` Core and owner authority → `1.1.2` Durable Core result delivery → `1.1.2.1` Local Outbox transaction boundary → `1.1.2.1.1` Transaction-aware append primitive and atomicity tests.
- **Tracker:** issue #266 (P0 step 18).
- **Branch:** `core/outbox-transaction-aware-append-20261125`; base Main SHA `dc430a7392973c79ee27b07cf9fe184d31340ff1`.
- **Executor:** GLAFIRA coordinator via the authorized GitHub integration. **Independent reviewer:** CodeRabbit review plus exact-head CI; final merge remains owner-controlled.
- **Exclusive file reservation:** `app/src/main/java/com/micronizationlab/glafira/GlafiraCoreOutboxStore.kt` and `app/src/androidTest/java/com/micronizationlab/glafira/GlafiraCoreOutboxStoreInstrumentedTest.kt`. No parallel implementation may edit these files until PR #665 is merged or closed.
- **Scope:** add a transaction-aware internal append path that can participate in a caller-owned SQLite transaction, while retaining the existing standalone append API. Add instrumentation proving caller rollback removes both Outbox row and sequence allocation; preserve idempotency and payload-conflict semantics.
- **Out of scope:** do not wire production task-result delivery, create a sender/retry worker, accept arbitrary recipient authority, enable Bridge delivery, or claim exact ACK. Those remain blocked on trusted recipient/Core authority in #366.
- **Dependencies:** existing schema v12 and current Outbox store/tests on Main; no change to recipient-trust requirements.
- **Acceptance:** exact-head Android JVM, Debug APK, Shared Contracts and managed-emulator tests; CodeRabbit, Security Scan, Dispatcher and GLAFIRA review; owner-controlled merge and post-merge validation.
- **Status:** `RESERVED` before implementation. No Program 150 step is marked complete by this reservation.



## WBS reservation — Backup recovery re-entry from persisted rollback journal — 2026-11-25

- **WBS parent:** `1.2.1.2` — Interrupted restore recovery and restart re-entry.
- **WBS leaf:** `1.2.1.2.1` — Verify V3 rollback recovery re-entry after coordinator reconstruction.
- **Hierarchy:** `1.2` Backup and Recovery → `1.2.1` Local rollback-journal confidentiality and integrity → `1.2.1.2` Interrupted restore recovery and restart re-entry → `1.2.1.2.1` Re-enter recovery from a persisted V3 journal using a newly constructed coordinator.
- **Tracker:** issue #566. Legacy Program 150 steps 25 / 136 / 158 remain related acceptance references only; this leaf completes none of them.
- **Predecessor:** `1.2.1.1.1` bounded rollback-journal plaintext-canary acceptance result is PASS; its WBS lifecycle status is DONE, supported by successful post-merge Main validation below. This leaf may start only after this reservation is merged; do not alter predecessor source/test ownership.
- **Executor:** GLAFIRA coordinator. **Independent reviewer:** CodeRabbit plus GLAFIRA exact-head review; owner controls merge.
- **Branch / base:** `backup/recovery-reentry-wbs-20261125`, based on Main `5be41d316791a4ac89cf4be24d043e7a2ea04dbe`.
- **Exclusive file reservation:** `app/src/androidTest/java/com/micronizationlab/glafira/GlafiraCoreBackupCoordinatorInstrumentedTest.kt`. Test-only slice; no production source file is authorized unless a separately registered finding requires it.
- **Objective:** create a durable V3 rollback journal with `prepareRollback()`, reconstruct a new `GlafiraCoreBackupCoordinator` instance, and invoke the existing recovery entry point. Prove the known-good snapshot is restored, the pending marker/journal and installation-local rollback key are cleared, and no decrypted recovery temp remains.
- **Important limitation:** this is deterministic restart/re-entry coverage using a newly constructed coordinator in the same instrumentation process. It is not represented as an OS process-kill test. Actual process-death injection at every durable boundary remains a separate acceptance item.
- **Out of scope:** no archive-format/schema change, no production recovery algorithm change, no missing-key/tamper/ENOSPC claims, no provider or clean-device restore claim, and no Program 150 completion.
- **Acceptance:** exact-head Android JVM, Debug APK, Shared Contracts and managed-emulator instrumentation; verify the test actually executed with a non-empty JUnit report; Security Scan, Project Dispatcher, CodeRabbit and GLAFIRA review; merge and post-merge Main validation. Preserve current fail-closed behavior.
- **Implementation sequence:** (1) seed known-good task state; (2) prepare V3 rollback journal; (3) mutate live state after marker durability; (4) construct a fresh coordinator and call recovery; (5) assert original state restored and journal/key/temp cleanup; (6) run the complete applicable suite and inspect logs.
- **Status:** `RESERVED` before implementation. No source or test changes are authorized until this reservation is merged to Main.


## Append-only WBS status correction — 2026-11-25

- **Corrected predecessor status:** WBS leaf `1.2.1.1.1` is **DONE**. The earlier `PASS` wording in the reservation records the bounded canary test result; it did not express the final WBS lifecycle status.
- **Implementation / registration:** PR #661 merged as `c2e980612bc0dc5f6856340c704adf2892498715`; WBS registration PR #662 merged as `d52c1a46e345346dfbc0150b260b540561ec723f`.
- **Exact-head evidence:** PR #661 run `45613626092` completed successfully with 164 emulator JUnit cases, 0 failures, 0 errors and 0 skipped; the JUnit report was verified.
- **Post-merge evidence:** Main run `45614983384`, attempt 4, completed successfully on the merge SHA. Android JVM (321 tests), Debug APK, Shared Contracts, managed emulator (164 tests; 0 failures, 0 errors, 0 skipped) and exact-head summary passed. Earlier cancelled attempts are superseded by this successful attempt.
- **Review / integration:** CodeRabbit review and GLAFIRA source review were recorded; owner merged the implementation and WBS registration. The bounded leaf acceptance is therefore complete.
- **Boundary:** DONE applies only to the rollback-journal plaintext-canary leaf. It does not close issue #566 or claim OS process-death, ENOSPC, missing-key/tamper, provider round-trip or clean-device restore acceptance.
- **Sequencing:** leaf `1.2.1.2.1` remains a separate reservation and may proceed only after its own WBS reservation PR is merged.


## WBS reservation — GLAFIRA DESIGN shared visual foundation — 2026-11-25

- **Work Item / WBS / parent / Program mapping:** `GLAFIRA-DESIGN-W01` / `1.11.1.1.1` / parent `1.11.1.1 — Shared design foundation` / umbrella #672 / tracker #679 / owner-approved cross-step design initiative; no legacy Program 150 step is claimed.
- **Executor / reviewer:** GLAFIRA coordinator / owner review by Валерий Корчагин; implementation teams consume only after owner acceptance.
- **Branch / base:** `design/shared-tokens-foundation-20261125`, Main `155b5dd117b97579983d3aa9df6a9e8a69c30e1e`.
- **Exclusive path:** `docs/design/DESIGN_TOKENS.md` only; no overlap with platform UX files #674–#678 or Multi-AI file #680.
- **Predecessors / dependencies:** none for the semantic token proposal; platform-specific final visual specifications depend on owner review of this foundation. Information architecture/wireframes may proceed with tokens marked pending.
- **Drafting / revision procedure:** (1) inventory cross-platform semantic roles and existing GLAFIRA status meanings; (2) define proposed light/dark tokens and native mappings; (3) calculate text and non-text contrast for each proposed pairing; (4) specify component, focus, disabled, touch and motion behavior; (5) map approval-waiting vs unknown-outcome reconciliation and recovery-required states; (6) incorporate independent review findings and record owner changes. Keep all values provisional until approval.
- **Manual acceptance evidence:** (1) review semantic-token mapping for Android/iOS/Windows Desktop/Agent; (2) record light/dark text contrast and ≥3:1 non-text boundary calculations; (3) verify active/offline/waiting/quota/error and recoveryRequired state mappings; (4) record visible text/icon plus accessible label for each critical state; (5) distinguish Needs owner approval from Reconciliation required and prohibit generic retry for unknown outcomes; (6) verify Android 48dp, iOS 44pt and Windows 40px touch targets, keyboard focus, screen-reader labels and reduced motion; (7) capture owner approve/request-changes decision. Record a checklist/table in the PR; CI is separate and cannot prove visual acceptance.
- **Changed-file inventory for PR #681:** `docs/design/DESIGN_TOKENS.md`; `docs/GLAFIRA_EXECUTION_LEDGER.md`.
- **Status:** IN_REVIEW on design PR #681, current design-file head `5523dceb4a371521b219f7e2765afa71785a1a8c`; exact-head docs CI, Security Scan and Dispatcher are pending/being rechecked. This design deliverable does not complete any implementation or platform acceptance step.


## WBS reservation — cross-platform design implementation handoff — 2026-11-25

- **Work Item / WBS / parent / Program mapping:** `GLAFIRA-S1115-W01` / `1.11.1.1.5` / parent `1.11.1.1 — Shared design foundation` / issue #686 / umbrella #672. Owner-approved cross-step design work order from the owner's 2026-11-25 direction to advance the shared tokens and ICQ-style GLAFIRA identity. No numbered legacy Program 150 step directly maps to this handoff; no Program 150 step is claimed complete.
- **Executor / reviewer:** GLAFIRA coordinator; owner review by Валерий Корчагин; platform contributors may start only after the predecessor and reservation gates below are satisfied.
- **Reservation branch / base:** `wbs/design-handoff-20261125`, Main `007575058fc4f8b458785e99c1a228973e2e3d17`.
- **Exclusive implementation paths:** `docs/design/PLATFORM_IMPLEMENTATION_HANDOFF.md`, `docs/design/ICON_ASSET_SPEC.md` only. Shared token baseline remains owned by WBS `1.11.1.1.1`; platform token adapters and designer issue-template work remain separate leaves.
- **This reservation PR changed-file inventory:** `docs/GLAFIRA_EXECUTION_LEDGER.md` only. This is distinct from the two exclusive implementation paths above.
- **Sibling sequence:** `1.11.1.1.1` shared token proposal PR #681 — merged, but WBS status IN_REVIEW and not DONE; `1.11.1.1.2` Android Compose token adapter PR #688 — open Draft; `1.11.1.1.3` designer asset handoff PR #689 — open Draft; `1.11.1.1.4` iOS/Windows token references PR #690 — open Draft; `1.11.1.1.5` this cross-platform implementation handoff. This records the existing sibling allocation and does not mark any sibling DONE.
- **Predecessor gate / lifecycle:** PR #681 is merged, but its token WBS leaf remains IN_REVIEW; owner acceptance and WBS DONE are not recorded. Therefore this handoff is **BLOCKED**. No replacement implementation branch or edits to either exclusive path are authorized until (a) this reservation PR #704 is merged to Main and (b) predecessor WBS `1.11.1.1.1` is accepted and recorded DONE. The premature draft implementation PR #705 is closed unmerged and is not an accepted implementation.
- **Numbered implementation procedure (blocked until predecessor acceptance):**
  1. Confirm WBS `1.11.1.1.1` is accepted DONE and record the owner's token-palette approval; do not infer approval from this reservation or start palette-dependent implementation earlier.
  2. Inventory the exact Android Compose, iOS SwiftUI and Windows WPF source/resource paths on the then-current Main commit; record source references and verify that each target exists before editing.
  3. Draft `PLATFORM_IMPLEMENTATION_HANDOFF.md` with per-platform component locations, semantic-token adapters, keyboard/touch requirements, migration order and platform-specific test evidence.
  4. Draft `ICON_ASSET_SPEC.md` with six SVG masters, Android VectorDrawable, iOS PDF/SwiftUI Path and WPF DrawingImage/Geometry output mappings; no runtime SVG renderer.
  5. Add and verify the critical-state mapping table below for all three platforms, including accessible labels and actual component contrast pairs in light and dark appearances.
  6. Attach preview/source-to-output evidence, run the exact-head Docs CI/security/dispatcher gates, complete independent review, resolve all findings, then request owner acceptance.
- **Cross-platform critical-state mapping (same semantics on Compose, SwiftUI and WPF):**

  | Semantic state | Canonical icon | Accessible label | Required behavior |
  |---|---|---|---|
  | `OWNER_APPROVAL_PENDING` | `ic_status_neutral.svg` | Waiting for owner | Approval wait is not an error or recovery condition. |
  | `WAITING_FOR_NETWORK` | `ic_status_info.svg` | Waiting for connection | Distinct from owner approval and recovery. |
  | `CORE_EXECUTION_OUTCOME_UNKNOWN` / `DESKTOP_EXECUTION_OUTCOME_UNKNOWN` | `ic_status_recovery.svg` | Reconciliation required | Distinct from ordinary error and waiting; never offer generic retry. |
  | `FAILED` | `ic_status_danger.svg` | Failed | Ordinary terminal failure only; never substitute for unknown outcome. |
  | `SUCCEEDED` | `ic_status_success.svg` | Completed | Preserve success semantics. |
  | `WARNING` | `ic_status_warning.svg` | Warning | Preserve warning semantics. |
  | `INFO` | `ic_status_info.svg` | Information | Preserve informational semantics. |

  Android uses VectorDrawable plus Compose content descriptions; iOS uses vector PDF/SwiftUI Path plus `accessibilityLabel`; WPF uses DrawingImage/Geometry plus `AutomationProperties.Name`. Tint is semantic and dynamic; palette values remain pending owner approval. Each platform must explicitly reject mapping recovery-required to ordinary error or waiting.
- **Docs-only CI evidence on prior reservation head `50175151b35487eb0a5e0b6b3fba512efc850ee0`:** workflow `45672046203` — `Detect changed components` job `139409630347` SUCCESS and `Exact-head CI summary` job `139409733214` SUCCESS; platform compile/test jobs were routed SKIPPED because the PR changes only the ledger. Security workflow `45672046166` — `Verified secrets scan` job `139409629893` SUCCESS. Dispatcher workflow `45672046512` — `Reconcile all active GLAFIRA workstreams` job `139409674749` SUCCESS. Job-step summaries were inspected; this evidence is for the prior head only. The new head created by this ledger edit must rerun these checks; publish final exact-head IDs in PR #704's body without another ledger edit.
- **Markdown review is separate from CI:** Proofline/CodeRabbit/Sourcery findings, link/heading checks and owner acceptance must be recorded independently; a green Docs CI result is not a Markdown-review pass.
- **Objective:** document verified Android Compose, iOS SwiftUI and Windows WPF implementation locations, safe migration sequence, accessibility acceptance, native icon delivery paths, and recovery/reconciliation semantics.
- **Guardrails:** documentation only; no runtime, Core, Backup, Bridge, permission, cryptography, schema or task-state changes. Windows Agent remains a worker service; no separate UI is invented. SVG masters are converted to native platform resources without adding an unapproved renderer dependency.
- **Acceptance:** source paths verified; native delivery outputs specified; pending owner approval, unknown execution outcome and recovery-required remain distinct; recovery has visible text, a dedicated icon and accessible label; no generic retry for unknown outcomes; exact-head Docs CI, Security Scan and Dispatcher for both reservation and implementation PRs; independent review; owner-controlled merge; post-merge Main validation. The handoff PR's CI/review is separate from token WBS owner acceptance.
- **Prior-head evidence for reservation PR #704:** Docs CI `45666232389`, Security Scan `45666234770` and Project Dispatcher `45666232905` all passed on earlier reservation commit `e357c3043b707573f0dd636145938993d60bd352` only. They do not validate the revised reservation. The revised head must independently pass Docs CI, Security Scan and Project Dispatcher; publish those exact run IDs in PR #704 after completion rather than writing them back into this file and invalidating the head again.
- **Status:** BLOCKED pending predecessor WBS `1.11.1.1.1` DONE and owner acceptance. No implementation completion or Program 150 step completion is claimed.

- **Dispatcher status:** the earlier Project Dispatcher run `45668351532` was CANCELLED; it is not a pass and cannot be treated as validation. A new exact-head Dispatcher success is required before this reservation PR can merge.


## WBS reservation — Core owner cancellation before dispatch — 2026-11-25

- **Work Item / WBS / parent / Program:** `GLAFIRA-S093-W01` / task `1.1.3.1.1 — Owner cancellation of unclaimed tasks` / parent section `1.1.3.1 — Task queue lifecycle` / issue #669 / Program Step 93 (partial task-queue UI cancellation); predecessors: none; dependencies: none.
- **Tracker / executor / reviewer:** issue #669 / GLAFIRA coordinator / independent CodeRabbit and Proofline review; final merge remains owner-controlled.
- **Reservation branch / base:** `wbs/glafira-s093-w01-core-owner-cancel-reservation-20261125`, Main `007575058fc4f8b458785e99c1a228973e2e3d17`. This reservation commit precedes all fresh implementation branches.
- **Canonical descendants / dependencies:** subtask `1.1.3.1.1.1 — Implement the safe owner cancellation path`; executable leaves: `.1` storage/state primitive; `.2` owner-authenticated API/UI (predecessor `.1` DONE); `.3` policy/instrumentation acceptance (predecessors `.1` and `.2` DONE); `.4` restore/cancellation serialization acceptance (predecessors `.1` and `.2` DONE; stacked on `.3` only for same-file test sequencing).
- **Exact repository-relative file ownership:** `.1`: `app/src/main/java/com/micronizationlab/glafira/GlafiraTask.kt`, `app/src/main/java/com/micronizationlab/glafira/GlafiraTaskStore.kt`, `app/src/test/java/com/micronizationlab/glafira/GlafiraTaskPolicyTest.kt`; `.2`: `app/src/main/java/com/micronizationlab/glafira/GlafiraCoreOwnerApprovalStore.kt`, `app/src/main/java/com/micronizationlab/glafira/GlafiraCoreRuntimeOwner.kt`, `app/src/main/java/com/micronizationlab/glafira/TaskQueueScreen.kt`; `.3` and `.4`: `app/src/androidTest/java/com/micronizationlab/glafira/GlafiraTaskCancellationInstrumentedTest.kt`, sequential same-executor ownership only. Parent reservation PR #696 changes only `docs/GLAFIRA_EXECUTION_LEDGER.md` and `docs/GLAFIRA_HIERARCHICAL_WBS_STANDARD.md`.
- **Planned leaf procedures and accountable roles (no source work authorized yet):**
  - `.1` Storage/state primitive — executor `micronizationlab`; independent reviewers CodeRabbit + Proofline; owner acceptance by the project owner. Procedure: (1) load task and ownership in one write transaction; (2) compare captured owner-Core ID, generation and state version; (3) enforce the never-claimed state allowlist and attempt-count guard; (4) append owner-attributed cancellation history and close actionable artifacts without recording a review rejection; (5) propagate dependency failure only within the same project/owner scope, in bounded SQL batches; (6) preserve unknown external-write outcomes and expire read-only retries normally.
  - `.2` Owner API/Android queue UX — executor `micronizationlab`; independent reviewers CodeRabbit + Proofline; owner acceptance by the project owner. Procedure: (1) capture the task ownership record before the biometric prompt; (2) show project/task-specific confirmation; (3) consume a fresh one-use biometric session; (4) pass captured owner-Core ID/generation/state version to the storage transaction; (5) serialize with restore/maintenance and reject stale tokens; (6) refresh the queue and show distinct cancelled/stale/blocked results without blocking the UI.
  - `.3` Policy/instrumentation acceptance — executor `micronizationlab`; independent reviewers CodeRabbit + Proofline; owner acceptance by the project owner. Procedure: (1) create owner-bound and wrong/unbound-Core fixtures; (2) test every allowed waiting state and each disallowed state independently; (3) test attempt-count and stale-generation/state-version rejection; (4) test same-project fan-out, cross-project isolation and large bounded graphs; (5) test unknown outcomes, read-only persistence retry expiry, exact-deadline and literal-prefix behavior; (6) test claim/cancel race and approval/audit preservation; (7) run exact-head JVM and managed-emulator lanes.
  - `.4` Restore/cancellation serialization acceptance — executor `micronizationlab`; same instrumentation-file ownership as `.3`, sequential only; independent reviewers CodeRabbit + Proofline; owner acceptance by the project owner. Procedure: (1) create a test-owned restore journal generation marker and persistent owner marker; (2) prepare a pending restore while holding the maintenance gate; (3) simulate a stale cancellation precheck while the marker exists; (4) prove cancellation fails and task state is unchanged; (5) verify recovery and file restoration; (6) delete the journal before deleting its key and preserve the key on any cleanup failure; (7) run exact-head instrumentation and post-merge Main validation.
- **Leaf reservation gate:** this PR reserves the parent WBS hierarchy and exact path ownership only. No child implementation branch is authorized yet. After this PR merges, a follow-on leaf-reservation PR must assign each leaf's unique branch name, exact base SHA, executor, reviewer, numbered procedure, predecessor, CI lanes and independent acceptance evidence; that follow-on reservation must merge to Main before any fresh source edit.
- **Superseded pre-reservation staging branches:** PRs #697, #698, #699 and #700 were created before parent reservation #696 merged. They are not eligible for merge and must be CLOSED UNMERGED. Their commits may be consulted as source-only drafts but must not be merged or reused as the fresh delivery branches. Fresh leaf branches will be created only after the follow-on leaf-reservation PR merges.
- **Base and CI evidence:** parent reservation branch `wbs/glafira-s093-w01-core-owner-cancel-reservation-20261125` is now based on Main `28958bce01881a36f85d74e1d2e26831630757ee` (includes merged design reservation #704). Earlier PR #696 head `b88897de976e1335854666245192f32ddd92135e` had Docs CI `45666656524` SUCCESS, Security Scan `45666656487` SUCCESS and Dispatcher `45666656420` CANCELLED; these do not validate the rebased parent reservation. The latest parent-reservation head must independently pass Docs CI, Security Scan and Dispatcher; publish final exact run IDs in PR #696's body after completion, without another ledger edit. All checks on staging PRs #697–#700 are historical and do not authorize merging those branches.
- **Waiting-state policy:** `QUEUED`, `WAITING_FOR_NETWORK` and `WAITING_FOR_OWNER` are eligible only when `attemptCount == 0` and no unresolved execution-outcome marker exists. Any task with `attemptCount > 0`, `RETRY_SCHEDULED`, or `CORE_EXECUTION_OUTCOME_UNKNOWN` / `DESKTOP_EXECUTION_OUTCOME_UNKNOWN` / `EXECUTION_OUTCOME_UNCERTAIN` / any `CORE_RESULT_PERSIST_FAILED:` suffix is not owner-cancellable. The state allowlist and attempt-count check require separate negative tests.
- **Cross-cutting acceptance for all slices:** verify transactional rejection of writes for a task not owned by the acting Core and for stale owner-generation fencing; verify the same checks for every affected descendant, including same-project descendants owned by another Core. These are separate from biometric authentication and must have explicit positive/negative tests.
- These entries reconcile the live branch graph; they do not retroactively claim descendant reservations preceded the already-created branches. No slice is accepted or DONE.
- **Superseded work:** PRs #671 and #682 are CLOSED UNMERGED; their commits are not merge-ready and MUST NOT be merged or revived. Use only the fresh, separately scoped descendants listed above.
- **Objective / procedure:** (1) permit cancellation only for never-claimed tasks in explicitly allowed states; (2) bind task/project identity in the same transaction; (3) preserve unresolved external outcomes and owner approval history; (4) propagate failure only to descendants in the same project; (5) serialize restore guard and cancellation; (6) require a fresh one-use owner session; (7) expose a confirmation-gated, non-blocking queue action; (8) verify state history, dependency, approval, Dry Run, wrong-project and claim-race behavior.
- **Acceptance:** positive/negative policy tests; Android instrumentation tests for history, dependency propagation, project isolation, approval audit, previous-claim rejection and unknown-outcome preservation; pending-restore rejection and restore-vs-cancellation serialization test; exact-head Android JVM, Debug APK, Shared Contracts and managed-emulator CI; designated GLAFIRA integrator full-diff review; independent review; owner approval; post-merge Main validation. No running-task interruption or claim that a previous attempt never happened.
- **Safety boundary:** no external-effect interruption, schema migration, owner-authority weakening, secret exposure or change to Core/Desktop execution authority. RETRY_SCHEDULED after any prior claim is not owner-cancellable. Unknown outcomes remain in reconciliation.
- **Status:** PARENT WBS RESERVATION ONLY; implementation is BLOCKED until this PR merges and the follow-on leaf-reservation PR merges. PRs #671 and #682 are CLOSED UNMERGED, historical/source-only, and MUST NOT be merged or revived. Parent reservation PR #696 → follow-on leaf-reservation PR → fresh implementation PRs for `.1` → `.2` → `.3` and `.4` (with `.4` independently accepted). Staging PRs #697–#700 are CLOSED UNMERGED and must not be merged or reused. No Program 150 completion is claimed.

- **Exact-head validation on prior reservation commit `352f1d46753660db0e2a65385f375fa60e48e08f`:** Docs CI `45673413573` SUCCESS; Security Scan `45673413587` SUCCESS; Project Dispatcher `45673413671` CANCELLED. Cancellation is not a pass. The next head must independently pass all three; publish final run IDs in PR #696's body after completion without another ledger edit.

### 2026-11-25 — GLAFIRA-GOV-W05 (three-pass escalation rule)
- Recorded the owner-directed rule in docs/GLAFIRA_EXECUTION_CONTROL.md: after three consecutive coordinator passes without substantive, verifiable progress, transfer the task to GLAFIRA/another qualified executor and reassign the non-responsive helper a distinct GLAFIRA DESIGN package.
- A substantive response requires a code/document change, resolving review response, inspectable completed check, or evidence-backed blocker; reactions, promises and unchanged heads do not count.
- Transfer preserves branch/PR history and exact WBS/dependency/file ownership; no overlapping edits, no skipped acceptance gates, and no automatic merge.
- The rule distinguishes non-response from genuine owner-only, permission, dependency or infrastructure blockers. Design fallback remains separate and never substitutes for implementation acceptance.
- This is the initial owner-directed handoff checkpoint. Follow-up work begins with #703 and then the remaining P1/P2 blockers.

## WBS reservation — Java Format workflow no-source guard — 2026-11-26

- **Work Item / WBS / parent:** `GLAFIRA-CI-W01` / `1.7.1.1.1` — make the Google Java Format check safely handle repositories or PRs with no Java source files / parent `1.7.1.1 — Static-analysis workflow reliability`.
- **Issue / Program mapping:** issue #724; no legacy Program 150 step is claimed.
- **Executor / reviewer:** GLAFIRA coordinator; independent CodeRabbit/Proofline review; owner-controlled merge.
- **Reservation branch / base:** `wbs/ci-java-format-no-source-guard-20261126`, Main `35aa416f39133b05bb82d72fd8007da98aeae643`.
- **Exclusive implementation path after reservation merge:** `.github/workflows/java-format-check.yml` only. Reservation PR changes this ledger only.
- **Observed defect:** exact-head Google Java Format jobs on PR #720 (run `45713518190`, job `139553681319`) and PR #721 (run `45719572374`, job `139574202565`) failed because the action passed the literal glob `**/*.java` to google-java-format when no Java files existed: `could not read file: **/*.java`. This is a workflow input/empty-match defect, not a source-formatting failure.
- **Acceptance:** enumerate Java files deterministically before invoking the formatter; when none exist, report an explicit successful no-op with count 0; when files exist, format-check every discovered Java file and fail on formatting differences; do not mask formatter errors or skip actual Java sources. Add workflow-level regression coverage for zero and non-zero matches if the repository's workflow test harness supports it. Exact-head Docs/Workflow CI, Security Scan and Dispatcher must pass; inspect logs; post-merge Main verification required.
- **Out of scope:** Kotlin formatting, changing Java style rules, changing Jules authentication or treating its failure as a pass, modifying application source, weakening required checks, or changing security permissions.
- **Status:** RESERVED; implementation is blocked until this reservation PR merges.


## 2026-11-26 — Canonical WBS governance reservation reconciliation

This append-only entry supersedes contradictory reservation metadata in the earlier PR #701 and PR #721 branch snapshots; it does not rewrite historical entries or claim either PR merged.

### GLAFIRA-S000-W01 — coordinator fallback and reservation governance

- **WBS / tracker:** executable leaf `1.11.2.1.1.1.1`; issue #685; owner-approved cross-step governance task, no legacy Program 150 step claimed. `S000` is the documented identity token for owner-approved cross-step work (including governance or design fallback) without a single legacy Program 150 step.
- **Reservation branch / exact base SHA:** `governance/wbs-review-reconciliation-20261126` / `cf1017ddf4799b3ab1a2ce00491e09ebc72b0ae5`.
- **Governance correction:** the current Main ledger did not contain an active reservation for the earlier #687 work when this reconciliation started. The edits in this PR therefore correct a documented process-order deviation; they do not claim that reservation preceded the historical edits. No new helper dispatch is authorized by this correction.
- **Executor / independent reviewer / owner:** GLAFIRA coordinator / independent reviewer not involved in authorship / project owner.
- **Allowed files:** `docs/GLAFIRA_EXECUTION_CONTROL.md`, `docs/GLAFIRA_EXECUTION_LEDGER.md`, `docs/GLAFIRA_HIERARCHICAL_WBS_STANDARD.md`, `docs/GLAFIRA_150_STEP_COMPLETION_PLAN.md`, `docs/engineering/PR_SIZE_AND_MERGE_POLICY.md`.
- **Predecessor:** PR #673 is merged; no additional predecessor is asserted. The historical PR #687 reservation is superseded by this reconciled record; its five-file scope is transferred here, and the old branch/PR must not be merged.
- **Canonical ledger ref and concurrency:** protected `main` is the only reservation ledger ref. This record becomes active only after its reservation PR merges against the exact current main SHA. All owner and coordinator reservations use the same ref and compare-and-set parent. One reservation merge at a time; re-read main and scan for duplicate Work Item/WBS/executor/file ownership after each merge.
- **Handoff acceptance:** every delivery state is durable. `DISPATCHED_AWAITING_ACK` is not releasable on timeout alone; revoke the old assignment capability and commit a higher fencing generation before replacement dispatch. Preserve the old status/history and reject stale-generation writes. A lost ACK never creates a second live assignment.
- **PR-size acceptance:** written approval before implementation for 201–300 lines; independent file-count exception for 6–10 files and <=200 lines, also approved before implementation; >300 lines or >10 files split.
- **Status:** IN_REVIEW — this reservation applies only to the single governance correction PR #738. It is not a batch activation for W02 or W03. After merge, mark DONE only after exact post-merge checks; no separate helper assignment is activated.

### W02 and W03 reservation activation — separate PR gates

- WBS registrations for `GLAFIRA-S000-W02` (PR #721) and `GLAFIRA-S000-W03` (Windows Hub UX) are present in the WBS standard, but **no active ledger reservation is created by PR #738** for either item.
- W02 requires its own reservation PR after #738, with its own exact Main SHA, branch, allowed files, reviewer, acceptance and status; no dispatch before that PR merges.
- W03 is registered as a fallback but is currently NOT ACTIVE / NOT ASSIGNED. Source lane #123 is OPEN and its next Core↔Hub implementation slice is READY AFTER the governance/WBS reservation gate, not blocked or idle. Do not create a W03 reservation PR, implementation branch or draft until a later coordinator pass records a concrete #123 blocker and proves no equal/higher-priority ready work remains. At that time, use a separate exact-Main-SHA reservation PR with source-lane status/evidence, token-pending marker, branch and exclusive deliverable.
- These are planned follow-ups, not active assignments. This keeps each reservation activation in a separate Main update with a fresh duplicate-ownership scan.

### Infrastructure caveat — current Main reservation serialization (verified 2026-11-26)

GitHub ruleset `Protect main` (ID `27810315`) was inspected. It is active and enforces non-fast-forward protection plus required status contexts, but `strict_required_status_checks_policy` is false, no merge queue is configured, and privileged repository roles have bypass permission. The separate branch-protection endpoint was not readable by the installed integration (403), so no additional protection is claimed. Consequently, single-flight reservation merges and exact-SHA rechecks are currently a coordinator/owner procedure, not a repository-enforced mutex. If a privileged bypass or concurrent merge advances Main, dispatch stops until the ledger is re-read and reconciled. The enforcement follow-up is tracked in issue #744 and remains BLOCKED/unreserved until a WBS leaf and exact-base reservation are approved. It must add a durable non-dropping reservation/merge/build queue or equivalent CAS mechanism; do not represent documentation as runtime enforcement.


## 2026-11-26 — Proposed superseding reservation: Core owner cancellation (Program Step 93)

- **Work Item / WBS:** `GLAFIRA-S093-W01`; parent task `1.1.3.1.1`; registered subtask `1.1.3.1.1.1 — Implement the safe owner cancellation path`; issue #669; legacy Program Step 93 remains PARTIAL/OPEN.
- **Reservation branch / exact base SHA:** `wbs/reserve-core-cancellation-v2-20261126` / `f938fcb93fda6d00a03167eee1f2413e40af9ae9` (live Main after PR #738 merge).
- **Executor / independent reviewer / owner:** GLAFIRA coordinator / independent reviewer / project owner.
- **Allowed files for this parent reservation PR only:** `docs/GLAFIRA_HIERARCHICAL_WBS_STANDARD.md` and this append-only ledger. Child implementation paths are reserved separately and cannot be edited until each leaf pin amendment merges.
- **Mandatory merge predecessor:** PR #738 is merged. This reservation branch has been recreated from the exact resulting Main SHA `f938fcb93fda6d00a03167eee1f2413e40af9ae9`; duplicate ownership was re-read before the refresh. This parent reservation must merge separately before any child implementation leaf is pinned or started.
- **Historical reservation correction:** merged parent reservation PR #696 recorded `.3` and `.4` as sequential owners of the same instrumentation file. That file-ownership rule is superseded when this correction merges. Preserve PR #696 as history, but do not use its same-file sequencing to authorize future work. The new authoritative split is `.3` -> `GlafiraTaskCancellationInstrumentedTest.kt`; `.4` -> `GlafiraTaskRestoreCancellationInstrumentedTest.kt`.
- **Prior ledger status:** the historical PR #696 entry currently at Main ledger lines 609–613 is explicitly marked **SUPERSEDED BY PR #752 ON MERGE**. It remains immutable history only and cannot authorize a new branch, file reservation or child assignment. After #752 merges, this new parent reservation and WBS Section 10 are the only authoritative current mapping.
- **Objective:** establish safe owner cancellation only for genuinely unclaimed tasks, with owner-Core/generation fencing, project/dependency isolation, no duplicate history, and serialization with restore.
- **Exclusions:** no cancellation of running/attempted/unknown-outcome work; no test-only cleanup workaround; no change to running-task lease policy; no runtime implementation in this reservation PR.
- **Numbered child-leaf sequence:** (1) `.1` storage/state and descendant fencing; (2) `.2` owner API/Android UX after `.1`; (3) `.3` independent policy/instrumentation acceptance after `.1/.2`; (4) `.4` independent restore/cancellation serialization after `.1/.2` plus production PR #703. `.3` and `.4` are siblings, not stacked.
- **Acceptance tests:** `.1` proves the exact three-state allowlist only at attemptCount=0 and no unresolved marker; rejects any prior attempt, RETRY_SCHEDULED, unknown outcome and persistence failure regardless of marker; proves owner-Core/generation for target and every affected descendant, bounded same-project propagation and unrelated artifact preservation. `.2` captures task/project/ownerCoreId/ownerGeneration/stateVersion before confirmation, requires fresh short-lived one-use biometric proof bound to that tuple, rejects any changed field and shows distinct outcomes. `.3` covers read-only expiry, deadline edges, independent attempt guard, project/dependency isolation, approval audit, claim/cancel races and repeated-cancel idempotence. `.4` exercises actual maintenance-gate contention, full restore, unrelated temp preservation and rollback-key retention on journal-delete failure.
- **External predecessor:** PR #703 is CLOSED UNMERGED; `.4` is BLOCKED until production ownership-aware recovery-temp cleanup is merged. This does not block `.1`, `.2` or `.3`.
- **Pin policy:** after the parent reservation merges, separate exact-Main-SHA leaf-pin amendments must merge before branch creation: `.1` after parent reservation; `.2` after `.1`; `.3` after `.2`; `.4` after `.2` plus #703. Main advances require a pin-refresh amendment. No branch before pin merge.
- **Exact validation fields:** Docs CI, Security Scan, Project Dispatcher, independent CodeRabbit/Proofline findings and owner approval must be recorded for the reservation PR; each child implementation leaf must record exact-head JVM/emulator run IDs, named JUnit XML cases, logs, independent review, merge SHA and post-merge verification.
- **Next eligible WBS ID:** none pre-authorized; after each leaf is DONE, re-scan dependencies and register the next eligible leaf.
- **Status:** PROPOSED / NOT ACTIVE — refreshed from live Main after PR #738 merged. This parent reservation becomes active only when this focused PR merges; no implementation leaf is started or authorized before then. Program Step 93 remains OPEN.

- WBS registration for GLAFIRA-CODEX-W01: `1.7.1.1.1.1.1` added to the canonical hierarchical WBS standard on PR #761. This makes the Codex governance change traceable.


## 2026-11-27 — GLAFIRA-S093-W01 current parent and next-leaf status correction

- **Authoritative parent reservation:** PR #752 is MERGED to Main as `f1ed37a72c9aa33ad0da3672fb8d8bb615d2d27d`. The earlier PR #696 entry and its superseded status remain immutable history only; they do not mark #752 inactive and do not authorize recreating the parent reservation.
- **Canonical lifecycle:** parent #752 is active. The next eligible leaf is `1.1.3.1.1.1.1` (`.1` storage/state primitive). Before implementation, make one canonical leaf-reservation update recording exact current Main SHA, Work Item, executor, reviewer, exclusive paths, dependencies, acceptance and tests; merge it to Main, then create one implementation PR from the resulting Main SHA. No separate leaf-pin or pin-refresh PR is required.
- **Dependency order:** `.2` waits for `.1` DONE; `.3` waits for `.1` and `.2` DONE; `.4` waits for `.1` and `.2` DONE plus production PR #703 merged and recorded DONE. `.3` and `.4` are siblings; `.4` does not wait for `.3`.
- **Status:** `.1` NEXT ELIGIBLE / NOT STARTED; `.2`, `.3` and `.4` BLOCKED_DEPENDENCY as specified above. Program Step 93 remains OPEN; no completion is claimed by this correction.

## 2026-11-27 — WBS reservation details: Multi-AI selector UX and Token/GCU owner experience

This section is the canonical execution-ledger reservation for the two design leaves registered in the hierarchical WBS standard above. It is a design-only fallback; it does not authorize provider runtime or Token/GCU execution.

### Owner direction 10 — Multi-AI selector UX
- **Work Item / leaf / parent / tracker:** `GLAFIRA-S000-W06` / `1.10.1.1.1.1.1` / `1.10.1.1.1.1` / issue #680, umbrella #672.
- **Exclusive artifact path:** `docs/design/MULTI_AI_SELECTOR_UX.md` only.
- **Accountability / executor / reviewer:** GLAFIRA is the accountable coordinator and designated executor when dispatched; this package is not actively executing while `QUEUED_PRIORITY`. Dispatch only after the global priority gate opens and record the active start and exact Main SHA. Independent CodeRabbit/Proofline review; owner gives final design acceptance. Amazon Q is optional secondary review only, not the assigned executor.
- **Predecessors:** none. Independent of #679 visual tokens and Token/GCU. Any unapproved visual tokens are marked PENDING; information architecture and flows proceed on documented assumptions.
- **Reservation base SHA:** `a70d7bdfb8ede2dc565901a29b448d2ebc6cc960` (Main at original reservation branch creation); after reservation merge, create the artifact implementation branch from the exact then-current Main SHA and record the reservation merge SHA.
- **Numbered procedure:** (1) inventory provider/model choices and define default-vs-task override; (2) specify connection, quota, rate-limit, auth-expired, degraded and unknown-outcome states; (3) define owner-grant and data-classification gates, including default-deny for vault/credentials; (4) specify free/paid tier, price provenance and pre-dispatch cost confirmation; (5) define explicit fallback and no-silent-retry behavior; (6) specify keyboard, screen-reader, small-screen and reduced-motion requirements; (7) map each state to positive/negative/unknown-outcome acceptance cases; (8) submit artifact for independent review and owner design approval.
- **Acceptance:** standalone `docs/design/MULTI_AI_SELECTOR_UX.md`; every state has entry/exit and recovery behavior; no provider dispatch without current owner grant and permitted data class; paid requests require pre-dispatch disclosure; unknown outcomes are reconciled, not blindly retried; no silent cross-provider fallback; accessibility checklist complete; exact-head Docs CI, Security Scan, Project Dispatcher and independent review pass. Shared-token-dependent visual details remain PENDING until #679 is accepted.

### Owner direction 11 / WBS 1.9 — Token/GCU owner experience
- **Work Item / leaf / parent / tracker:** `GLAFIRA-S000-W07` / `1.9.1.1.1.1.1` / `1.9.1.1.1.1` / issue #767, umbrella #672.
- **Exclusive artifact path:** `docs/design/TOKEN_GCU_UX.md` only.
- **Accountability / executor / reviewer:** GLAFIRA is the accountable coordinator and designated executor when dispatched; this package is not actively executing while `QUEUED_PRIORITY`. Dispatch only after the global priority gate opens and record the active start and exact Main SHA. Independent CodeRabbit/Proofline review; owner gives final design/economic-policy acceptance. Amazon Q is optional secondary review only, not the assigned executor.
- **Predecessors:** none. Independent of #679, #680, Core, Bridge and Desktop; do not create a stacked PR or wait for another design artifact.
- **Reservation base SHA:** `a70d7bdfb8ede2dc565901a29b448d2ebc6cc960` (Main at original reservation branch creation); after reservation merge, create the artifact implementation branch from the exact then-current Main SHA and record the reservation merge SHA.
- **Numbered procedure:** (1) distinguish measured GCU, eligible GCU, accepted GCU and settled GLF; (2) specify per-device consent, resource caps, pause and revoke; (3) define reward lifecycle states and provenance; (4) design wallet views without enabling ledger writes or transfers; (5) specify cost/energy assumptions and prohibit guaranteed-return claims; (6) define outage, dispute, reversal and unknown-settlement handling; (7) specify privacy, retention and accessibility; (8) submit artifact for independent review and owner design approval.
- **Acceptance:** standalone `docs/design/TOKEN_GCU_UX.md`; default contribution OFF; every resource cap is owner-visible and enforceable in the design; estimates are never balances; GCU and GLF are never conflated; transfers remain disabled pending separate owner authorization; unknown settlement is reconciled by transaction ID before retry; all lifecycle/error/accessibility states documented; exact-head Docs CI, Security Scan, Project Dispatcher and independent review pass. No issuance, payment, wallet mutation or compute execution is authorized.

### Shared execution gates
- Both leaves are independent siblings; neither is a predecessor of the other. Each has one exclusive artifact path and one focused implementation PR. GLAFIRA is the accountable coordinator and designated executor, but neither leaf is actively executing while `QUEUED_PRIORITY`; clear the active assignment and release its path after verified `DONE` or authorized terminal `CANCELLED`/`SUPERSEDED`, retaining immutable history.
- At every cycle start, scan all eleven lanes. These P4 design leaves remain `QUEUED_PRIORITY` while dependency-ready P1 Core, P2 Backup & Recovery, P3 Bridge/Desktop or required CI/security acceptance/review/merge/post-merge work is ready. A design leaf may start only when no equal/higher-priority ready work remains or the owner explicitly grants a priority exception. No such exception is recorded here.
- This PR records the canonical WBS leaves and execution-ledger reservations. After the reservation merges to Main, re-read Main and create each independent implementation branch from that exact current SHA. The implementation PR records its base SHA, reservation merge SHA, owner direction, WBS leaf, executor, reviewer, exclusive path, dependencies and acceptance. No separate pin-amendment PR is required; refresh only the affected implementation branch if Main changes incompatibly before merge.
- The reservation PR itself does not count as design artifact completion. No bot label, assignment, review or promise counts as execution evidence. Both leaves remain OPEN until artifact, independent review, owner acceptance and post-merge verification are complete. A verified `DONE` or authorized terminal `CANCELLED`/`SUPERSEDED` clears the active assignment and releases the exclusive path; retain the immutable WBS/ledger history and replacement link.


## WBS reservation — strict-Main WBS reservation uniqueness — 2026-11-27

- **Work Item / WBS / parent / tracker:** `GLAFIRA-GOV-WBS-W01` / `1.7.1.2.1.1.1` / parent `1.7.1.2.1.1` — implement the required `GLAFIRA WBS Reservation Uniqueness` pull-request check / issue #736. No legacy Program 150 step is claimed.
- **Identity grammar:** standard executable task IDs use `GLAFIRA-S<step>-W<sequence>`; governance tasks may use the explicit `GLAFIRA-GOV-<domain>-W<sequence>` namespace. The exact registered ID `GLAFIRA-GOV-WBS-W01` is valid. A Work Item ID identifies a registered parent task, not an individual child reservation; multiple executable leaves may reference it only when each is a child of that same parent. Cross-parent reuse is invalid.
- **Owner authorization:** the owner chose to keep the repository under the personal account and rejected organization transfer and native Merge Queue. Prior live audit observed strict up-to-date disabled and privileged bypass available in `Protect main`; re-read ruleset and actual merge-actor bypass before acceptance. Do not claim the ruleset enforces serialization unless freshly verified.
- **Executor / reviewer:** GLAFIRA coordinator / independent CodeRabbit and Proofline; final merge remains subject to owner approval and protected Main.
- **Reservation branch / base:** `wbs/reserve-strict-main-wbs-uniqueness-refresh-20261127`, Main `eed7a9c4aeee721ed6ff04e35ed2f94813a87eef`.
- **Reservation-only paths (owner-directed scope amendments):** `docs/GLAFIRA_HIERARCHICAL_WBS_STANDARD.md`, `docs/GLAFIRA_EXECUTION_LEDGER.md`, `docs/GLAFIRA_EXECUTION_CONTROL.md` and `docs/GLAFIRA_CODEX.md`. Execution Control was added to reconcile parent Work Item ID semantics; Codex was added to record the owner-directed universal finding-trace/closeout rules. All four are documentation-only scope amendments; no validator implementation source is included in this reservation PR.
- **Exclusive implementation paths after reservation merges:** `.github/workflows/wbs-reservation-uniqueness.yml`; `.github/scripts/validate_wbs_reservations.py`; `.github/scripts/tests/test_validate_wbs_reservations.py`. Confirm these paths remain unreserved and unused on fresh Main before creating the implementation branch.
- **Ledger representation:** the top-level Work-item registry is an index, not a second reservation occurrence. For each registry row, the parser must join to **all** detailed reservation records matching both Work Item ID and registered parent, including multiple sibling leaves, and include each matching detailed record exactly once. A missing or ambiguous parent/detail join fails closed. Distinct detailed reservations reusing a WBS leaf ID remain invalid across active and terminal history, subject only to the explicitly incidented duplicate-Main recovery exception defined in the hierarchical standard.
- **Immutable identity and append-only event model:** reservation identity, canonical WBS leaf, registered parent, tracker, original authorization and reserved paths are immutable. Lifecycle and executor changes are not silent edits: append a uniquely identified event with reservation key, sequence, from/to values, actor, timestamp, reason and evidence. The current status/executor fields are projections of the event chain; a projection may change only when its matching event is appended in the same candidate. No event may rewrite or delete prior events. The validator compares both immutable fields and the append-only event suffix against exact protected Main.
- **WBS status projection:** `QUEUED_PRIORITY` is stored as a dispatch-status overlay on canonical lifecycle `READY` or `RESERVED`, with named executor and next dispatch point; it is not `IN_PROGRESS`. `BLOCKED_DEPENDENCY` projects to canonical `BLOCKED` with `blocked_from` preserving the exact prior lifecycle state, `blocker_type=DEPENDENCY`, predecessor WBS IDs, evidence and next unblock action. When the dependency clears, append the resolution event and resume only to the saved prior state. `CANCELLED` and `SUPERSEDED` map to authorized terminal lifecycle values; `DONE` requires verified acceptance. Store WBS execution status and lifecycle status separately so no WBS state is lost or inferred.
- **Lifecycle allowlist:** PROPOSED is inactive and may become READY only after scope/dependency review; READY may become RESERVED only after exact path ownership, base SHA and required authorization are recorded; RESERVED→IN_PROGRESS requires registered implementation branch and first authorized post-reservation deliverable commit; IN_PROGRESS→IN_REVIEW occurs only when the PR is marked Ready for review; IN_REVIEW→IN_PROGRESS is allowed for requested corrections; IN_REVIEW→MERGED requires that PR's exact merge commit SHA; MERGED→DONE requires acceptance and post-merge checks. Any nonterminal state may enter BLOCKED only with blocker identity/evidence and a `blocked_from` field preserving the exact prior state. BLOCKED may resume only to that recorded prior state after a timestamped blocker-resolution event and evidence. This explicitly permits `BLOCKED→MERGED` only when `blocked_from=MERGED`; when `blocked_from` is any other state, resuming to MERGED is forbidden. No BLOCKED record may jump directly to DONE. CANCELLED requires a reason, quiesced branch and revoked write-access evidence. SUPERSEDED requires all of those plus the replacement reservation ID. Missing/ambiguous evidence preserves the reservation as active.
- **Executor handoff:** accountable parent owner and reservation identity do not change. Current executor may change only by an append-only handoff event recording old executor, new executor, authorizing coordinator/owner, reason (including three-cycle non-response when applicable), timestamp, branch/commit handoff and proof that old write access is stopped before new access begins. Paths and WBS parent remain unchanged unless a separate reservation amendment is approved.
- **File ownership:** exclusive path overlap is rejected among currently active reservations (RESERVED, IN_PROGRESS, BLOCKED, IN_REVIEW or MERGED). A path is released only after verified DONE or authorized terminal CANCELLED/SUPERSEDED; terminal identity and WBS history remain immutable, but the released path may be reserved by a new Work Item/WBS leaf. There is NO sequential-sharing exception for GLAFIRA-S093-W01. WBS §10 is authoritative: leaf .3 exclusively owns `app/src/androidTest/java/com/micronizationlab/glafira/GlafiraTaskCancellationInstrumentedTest.kt`; leaf .4 exclusively owns `app/src/androidTest/java/com/micronizationlab/glafira/GlafiraTaskRestoreCancellationInstrumentedTest.kt`. They are separate sibling leaves and must not share, stack or sequentially extend the same file. The old PR #696 same-file history is superseded by PR #752 and is not authority for future work.
- **Comparison and triggers:** independently load exact protected-Main ledger and PR merge-candidate ledger; reject deletion, reassignment, path weakening, status downgrade, malformed/ambiguous identity, duplicate WBS leaf IDs across active and terminal history except a fully documented and owner-authorized duplicate-Main conflict incident, cross-parent Work Item reuse and overlapping paths among active reservations. Registry index rows are excluded from occurrence counting; each registry row joins to all matching detailed child reservations exactly once. Run on pull_request opened/synchronize/reopened/ready_for_review/edited. Additionally, when protected Main advances, a push-to-main reconciliation must enumerate open PRs and rerun/dispatch the validator for each current merge candidate; the result must bind exact base SHA and head SHA. A check whose base SHA no longer equals current Main is stale/UNKNOWN and fails closed; it cannot remain green by reuse.
- **Merge concurrency:** the repository has no native Merge Queue and privileged bypass exists. A live reread is NOT an atomic compare-and-set, mutex or protection against two simultaneous privileged merges. Coordinator policy is single-flight: permit one reservation merge at a time; after each merge, reread Main and rescan all reservations before allowing the next. If bypass, concurrent merge or unexpected Main advance occurs, stop all reservation dispatch/merges, enumerate affected PRs, compare their exact base/head and full candidate ledgers against new Main, resolve collisions and rerun validation before resuming. Never describe this procedure as repository-enforced atomic serialization.
- **Acceptance fixtures:** valid/invalid lifecycle transitions including PROPOSED/READY, BLOCKED resume, terminal disposition, executor transfer and append-only history; exact PR merge SHA; registry index joins every matching child exactly once and is not double-counted; duplicate WBS leaf rejected across active/terminal records except an owner-authorized, fully evidenced duplicate-Main conflict incident with deterministic terminal disposition and replacement leaf; same-parent Work Item reuse accepted and cross-parent reuse rejected; legacy active records without Work Item IDs protected; deletion/downgrade rejected; active path overlap rejected and re-reservation after verified DONE/authorized terminal disposition accepted; separate .3/.4 paths accepted and any overlapping paths rejected; stale base and Main-push revalidation; malformed/missing identity; exact base/head output; bypass/concurrent merge stop-and-reconcile. Workflow must fail closed on parser, dispatch or evidence errors.
- **Dependency / gate:** this reservation-only PR must merge before any implementation edit. Implementation branch must then be created from resulting Main SHA and exact base/exclusive paths recorded before source work. No implementation or Program 150 completion is claimed by this reservation.
- **Status:** RESERVED; implementation BLOCKED until this reservation merges and post-merge Main SHA is verified.
- **Dispatcher bootstrap limit:** known Project Dispatcher false-green remains separate defect #768. No waiver is currently authorized. Both this WBS reservation PR #784 and the replacement Dispatcher reservation PR #788 are blocked from merge while their exact-head Dispatcher jobs conclude success despite jq/parse/transport errors or report UNKNOWN/ACTIONS API UNAVAILABLE. On #784 head `3af4859be787bdf115ae163234bfbb891f3734e7`, run `45966360434` / job `140396062502` concluded success while logging `jq: Argument list too long` and UNKNOWN at 2026-11-27T08:32:16Z (the prior head `edc6edf...` reproduced it as well). On #788 head `95335e70616395ad2572786816ac95635f7ae41f`, run `45964610127` / job `140390198712` showed the same failure at 08:18:18Z; the latest reproduction on #787 head `0762c0bc91d500f5d20b1550c27f8aa968acbf69`, run `45966007470` / job `140394736176`, repeated it at 08:29:15Z. PR #788 remains Draft. Any exception requires a separate explicit owner decision and must be narrowly scoped to a reservation only; it never authorizes a pin or implementation waiver.

### PR #784 — one-to-one review repair register (21 findings)
| # | Review thread | Exact finding | Resolution in this revision / acceptance proof |
|---:|---|---|---|
| 1 | `PRRT_kwDOVx1ISc68qfvx` | Nonterminal vs terminal transition contradiction | Replaced single-terminal-only rule with explicit allowlist; add positive and negative lifecycle fixtures. |
| 2 | `PRRT_kwDOVx1ISc68qfv1` | `.3`/`.4` file exception contradicts exclusive ownership | Removed sharing exception; distinct paths in WBS §10 are authoritative; overlapping paths rejected. |
| 3 | `PRRT_kwDOVx1ISc68qhQb` | Concurrent merges described as serialized | Explicitly states reread is not CAS/mutex; one-at-a-time coordinator gate; any bypass/concurrent merge halts dispatch pending full reconciliation. |
| 4 | `PRRT_kwDOVx1ISc68qhQe` | BLOCKED loses prior state and can skip gates | Added `blocked_from`, blocker evidence and resume-only-to-prior-state rule with resolution evidence. |
| 5 | `PRRT_kwDOVx1ISc68qhQi` | Status progress conflicts with immutable history | Immutable identity plus append-only transition events; current status is a projection, not a rewritten historical record. |
| 6 | `PRRT_kwDOVx1ISc68qhQj` | Shared-file handoff lacks exact path and conflicts with section 10 | Removed exception entirely; `.3` and `.4` own separate named test files; no sequential reuse. |
| 7 | `PRRT_kwDOVx1ISc68qhQq` | Executor transfer rejected | Executor may change only through append-only handoff event with old/new executor, reason, authority, timestamp and evidence; immutable reservation identity/parent/paths remain. |
| 8 | `PRRT_kwDOVx1ISc68qhQt` | CANCELLED/SUPERSEDED lacks disposition | Require reason; require replacement reservation ID for SUPERSEDED; also require quiesced branch and revoked write access. |
| 9 | `PRRT_kwDOVx1ISc68qhQw` | Governance Work Item ID rejected by format | Explicitly accepts exact governance namespace `GLAFIRA-GOV-WBS-W01` plus standard `GLAFIRA-S<step>-W<sequence>` IDs. |
| 10 | `PRRT_kwDOVx1ISc68qhyZ` | Concurrent reservation bypass race | Same operational stop/reconcile control as #3; no false claim of atomicity; exact base/head and post-bypass full-ledger scan required. |
| 11 | `PRRT_kwDOVx1ISc68qhyd` | `.3`/`.4` ownership paths conflict | Removed same-file allowance; section 10 distinct files are canonical and both leaves must remain exclusive. |
| 12 | `PRRT_kwDOVx1ISc68qhyi` | BLOCKED cannot resume deterministically | `BLOCKED → blocked_from` only after blocker-resolution proof, including `BLOCKED(from MERGED) → MERGED`; direct jump to DONE remains forbidden. |
| 13 | `PRRT_kwDOVx1ISc68qhyk` | Valid status updates rejected as immutable edits | Status transitions are permitted only through append-only event chain; identity/parent/paths remain immutable. |
| 14 | `PRRT_kwDOVx1ISc68qhyn` | Governance Work Item ID format mismatch | Same explicit governance-ID grammar and exact registered ID validation as #9. |
| 15 | `PRRT_kwDOVx1ISc68qhyq` | Registry and detail record counted twice | Registry is an index; detailed reservation is the sole reservation occurrence. Parser must not double-count index rows. |
| 16 | `PRRT_kwDOVx1ISc68qhyt` | CODEX merged evidence points to wrong PR SHA | Registry now records PR #761 merge SHA `c40cc0033e65b3df74f53e846e331e685c59d05f`; PR #783 Main SHA is explicitly separate. |
| 17 | `PRRT_kwDOVx1ISc68qhyw` | Terminal history lacks explanation | Same required reason/replacement ID rule as #8. |
| 18 | `PRRT_kwDOVx1ISc68qhyy` | Same-parent Work Item ID reuse conflicts with uniqueness | Work Item ID identifies registered parent task; child leaf reservations may reference it only under that parent; cross-parent reuse rejected. |
| 19 | `PRRT_kwDOVx1ISc68qhy0` | PROPOSED/READY have no activation transitions | Defined as inactive lifecycle states with explicit PROPOSED→READY→RESERVED activation gates; no implementation before RESERVED. |
| 20 | `PRRT_kwDOVx1ISc68qhy2` | Stalled tasks cannot change executors | Same auditable executor-handoff event rule as #7. |
| 21 | `PRRT_kwDOVx1ISc68qhy6` | Main advances leave stale checks green | Require push-to-main reconciliation to rerun validator against every open PR candidate; emit exact base/head SHA; stale/missing check fails closed. |

**Disposition rule:** the table is the complete finding-to-fix map, not permission to mass-resolve. After this documentation revision is committed, re-fetch all 21 threads and resolve only those whose exact concern is visibly corrected in the diff. Keep any finding that depends on a third-file change or executable validator implementation open until that separate authorized work is completed.



## Append-only WBS status transition — GLAFIRA-CODEX-W01 — 2026-11-27

- **Reservation / WBS / tracker:** `GLAFIRA-CODEX-W01` / `1.7.1.1.1.1.1` / PR #761.
- **Transition:** `IN_REVIEW` → `MERGED`.
- **Event identity / sequence:** `GLAFIRA-CODEX-W01-EVENT-0002`; sequence `2` (after reservation event sequence `1`).
- **Actor / authority:** repository owner merge action; coordinator records the observed transition.
- **Timestamp / reason:** `2026-11-26T23:27:19Z` (GitHub PR #761 `merged_at`); reason: PR #761 merged the reserved Codex governance deliverable after owner-controlled review.
- **Merge evidence:** PR #761 merge commit `c40cc0033e65b3df74f53e846e331e685c59d05f` (GitHub PR #761 merge record).
- **Separate follow-up:** PR #783 produced Main SHA `eed7a9c4aeee721ed6ff04e35ed2f94813a87eef`; it is not the PR #761 merge SHA and does not replace this transition evidence.
- **Projection:** the registry's `MERGED` value is supported by this append-only event; the historical reservation identity and prior events remain unchanged.


### 2026-11-27 — owner-directed universal Codex trace rule (PR #784 scope amendment)
- Owner instruction: preserve a one-to-one trace for every finding: all findings → all corrections → all verification checks, and make the rule mandatory for every workstream in Codex.
- Updated `docs/GLAFIRA_CODEX.md` section 8 on branch `wbs/reserve-strict-main-wbs-uniqueness-refresh-20261127`; commit `f5b8d305b940f91789b78550b50b3a0c16436ebd`.
- Required fields per finding: stable finding ID and evidence; root cause; exact correction/files/commit/PR; exact verification procedure, run/job ID, tested SHA and outcome; explicit disposition. Grouped fixes/checks must still map to each individual finding; counts must reconcile at cycle closeout.
- This is a fourth, owner-authorized documentation path added to PR #784 scope. It changes process requirements only; it does not claim the WBS validator or Dispatcher defect #768 has been implemented.
- Verification status: documentation diff committed; exact-head CI and line-by-line review remain pending and must be recorded before marking this amendment verified.


### PR #784 — follow-up review register (5 findings at the recorded review snapshot)
The following findings were added by the review published against the subsequent PR head. They are deliberately not marked resolved. Each requires its own correction and exact verification evidence before disposition changes.

| Finding ID | Exact concern | Correction link | Required verification | Disposition |
|---|---|---|---|---|
| `PRRT_kwDOVx1ISc68rdyN` | `GLAFIRA-CODEX-W01` registry transition lacked append-only evidence. | Added the missing `IN_REVIEW` → `MERGED` event with exact PR #761 merge SHA `c40cc0033e65b3df74f53e846e331e685c59d05f`; registry projection remains MERGED. | Pending: exact diff review and docs/ledger CI on final PR head. | FIXED_PENDING_VERIFICATION |
| `PRRT_kwDOVx1ISc68rdyR` | Legacy IDs `GLAFIRA-GOV-W01` and `GLAFIRA-CI-W01` were not covered by the new grammar. | Standard now grandfathered these exact existing records as immutable aliases; new/relocated uses are forbidden. | Pending: add positive/negative parser fixtures for both exact IDs and run validator tests when implementation reservation is merged. | FIXED_PENDING_VERIFICATION |
| `PRRT_kwDOVx1ISc68rdyY` | BLOCKED could not resume to MERGED when `blocked_from=MERGED`. | Standard now explicitly permits evidence-backed resume to saved MERGED state, followed by ordinary MERGED→DONE gate. | Pending: add BLOCKED(from MERGED) → MERGED → DONE fixture and negative direct-jump fixture; run validator tests. | FIXED_PENDING_VERIFICATION |
| `PRRT_kwDOVx1ISc68rdyc` | No audit-safe recovery procedure existed for duplicate WBS leaves already merged to Main. | Standard now defines append-only conflict incident, BLOCKED disposition, branch quarantine, owner-authorized replacement reservation and preserved historical records. | Pending: fixture with two already-merged duplicates must prove append-only recovery, deterministic conflict disposition and fail-closed validation. | FIXED_PENDING_VERIFICATION |
| `PRRT_kwDOVx1ISc68rkvJ` | Codex trace rule contradicted NOT_REPRODUCED/WONT_FIX disposition requirements. | Codex section 8 now requires reproduction evidence + accountable decision for NOT_REPRODUCED, and technical analysis + owner decision for WONT_FIX; correction/check links remain mandatory for repair dispositions. | Pending: exact-head docs CI and review of the revised disposition rule. | FIXED_PENDING_VERIFICATION |

- Historical snapshot for the five-row register above: 26 review threads total; 21 earlier threads were resolved/outdated and five follow-up findings were pending at that snapshot. Those counts are historical and do not describe the later review publication.
- The later review snapshot on PR head `28aa51f8630b271fd0a26df4654412798bd47a51` contained 32 review threads: 25 resolved/outdated and 7 unresolved. The seven unresolved findings are individually mapped below. This pre-correction head is not the corrected head and is not eligible for merge.


### PR #784 — current unresolved review findings (7 threads at pre-correction head 28aa51f8630b271fd0a26df4654412798bd47a51)

| Review thread | Finding | Correction in this repair batch | Verification / disposition |
|---|---|---|---|
| `PRRT_kwDOVx1ISc68rdyY` | BLOCKED could not resume to saved MERGED state. | WBS lifecycle explicitly restores only to `blocked_from`, including MERGED, then preserves MERGED→DONE acceptance. | Pending exact-head Docs CI and review; FIXED_PENDING_VERIFICATION. |
| `PRRT_kwDOVx1ISc68rssP` | Codex mandatory fields contradicted NOT_REPRODUCED/WONT_FIX. | Codex fields 3/4 and one-to-one accounting now scope correction/check links to repair dispositions; non-repair dispositions use their evidence and owner decision. | Pending exact-head Docs CI and review; FIXED_PENDING_VERIFICATION. |
| `PRRT_kwDOVx1ISc68rssX` | Five register rows were reported as four. | Historical snapshot heading/count corrected to five findings and 26 threads; later snapshot separately recorded. | Pending exact-head Docs CI and review; FIXED_PENDING_VERIFICATION. |
| `PRRT_kwDOVx1ISc68rssZ` | Registry index join did not account for multiple detailed child reservations. | Standard now joins each index row to all detail records matching Work Item ID and registered parent exactly once; full-ledger overlap/duplicate checks remain mandatory. | Pending exact-head Docs CI and review; FIXED_PENDING_VERIFICATION. |
| `PRRT_kwDOVx1ISc68r0ZZ` | Registered `GLAFIRA-CODEX-W01` missing from grandfathered ID allowlist. | Added the exact existing Codex ID and WBS/PR identity to legacy allowlist and regression-fixture requirements. | Pending exact-head Docs CI and review; FIXED_PENDING_VERIFICATION. |
| `PRRT_kwDOVx1ISc68r0Zc` | Ledger forbade BLOCKED→MERGED when `blocked_from=MERGED`. | Ledger lifecycle and historical finding map now explicitly allow restoration only to saved MERGED state; DONE gate remains. | Pending exact-head Docs CI and review; FIXED_PENDING_VERIFICATION. |
| `PRRT_kwDOVx1ISc68r0Zg` | Current review snapshot understated pending findings. | Ledger now distinguishes the five-finding historical snapshot from the later 32-thread / 7-unresolved snapshot and records each current unresolved thread. | Pending exact-head Docs CI and review; FIXED_PENDING_VERIFICATION. |

- The seven thread IDs above are the exact unresolved set observed on the pre-correction head; grouped corrections do not collapse the individual finding records.
- Correction commits in this batch: WBS standard `82f71cde4d0b0b8d463f6fd638e890d1e8ed74ae`; Codex `6cbd3462eb54dcb5f1cac29386076306f64599be`; Execution Control `636a9ea11677d1a9e381c231d89e0963143a598f`; ledger correction is committed immediately after this register update.
- No finding is FIXED_AND_VERIFIED until the final exact PR head passes the applicable Docs CI and independent review. The executable validator fixtures remain a separately reserved implementation task and are not claimed complete by this documentation repair.

### Exact-head verification evidence — Backup replacement PR #787 — 2026-11-27
- PR #787 head `8ed9ce5f0423e34b9e9d82f416c81a94031d7738`, base `eed7a9c4aeee721ed6ff04e35ed2f94813a87eef`, one reserved instrumentation test file, Draft, no review threads at this snapshot.
- Workflow run `45955018303`: Android JVM job `140359546598` — 321 tests, 0 failures, 0 errors, 0 skipped; managed emulator job `140359546649` — 169 tests, 0 failures, 0 errors, 0 skipped; Android debug APK job `140359546654` — BUILD SUCCESSFUL; Shared contracts job `140359546728` — success. Java format, Project Dispatcher and Security Scan workflows also concluded success.
- Windows Desktop, Windows Agent, iOS and workflow lint were skipped by change-aware path selection; they are not passed. No physical Realme 8i acceptance is represented by the emulator run.
- PR #787 remains Draft pending independent review, exact-head evidence review and explicit decision on replacement readiness. Do not close old PR #769 until #787 is accepted.

### Dispatcher defect #768 — repeated false-green evidence — 2026-11-27
- PR #784 head `8bf34f38ac3f91390a7942b4d563ee810f22bdf0`, Dispatcher run `45957344426`, job `140366765046`: `/usr/bin/jq: Argument list too long` at `2026-11-27T07:16:44Z` while passing `$latest_prs` via `--argjson`; workflow reported success. This is a confirmed false-green reproduction, not a pass.
- Issue #768 updated with this run/job and the current implementation gate. Reservation PR #776 remains based on old Main `f1ed37a72c9aa33ad0da3672fb8d8bb615d2d27d`; current observed Main/base is `eed7a9c4aeee721ed6ff04e35ed2f94813a87eef`. Refresh reservation and validate before any implementation edit.



### PR #784 — latest independent review corrections (2026-11-27)
The following five findings were published against head `de2f0028be338b454b09025b0eae48fed7feff93`. Corrections below are now present in this branch; exact-head Docs CI and independent re-review remain pending.

| Finding ID | Exact concern | Correction | Required verification | Disposition |
|---|---|---|---|---|
| `PRRT_kwDOVx1ISc68so7h` | Registry join could omit sibling reservations. | Ledger and WBS now require every registry row to join to all detailed records matching Work Item ID and registered parent exactly once; missing/ambiguous joins fail closed. | Exact-head Docs CI and validator fixtures when implementation reservation is merged. | FIXED_PENDING_VERIFICATION |
| `PRRT_kwDOVx1ISc68so7n` | Ledger path-overlap criteria rejected reuse after release. | Ledger now limits collision checks to active reservations and permits re-reservation after verified DONE or authorized terminal disposition; WBS rule remains authoritative. | Exact-head Docs CI and active/terminal path fixtures. | FIXED_PENDING_VERIFICATION |
| `PRRT_kwDOVx1ISc68so7s` | Codex merge event lacked sequence, timestamp and reason. | Added event identity/sequence, exact GitHub merged_at `2026-11-26T23:27:19Z`, reason and existing merge SHA. | Exact diff review and exact-head Docs CI. | FIXED_PENDING_VERIFICATION |
| `PRRT_kwDOVx1ISc68so7t` | Duplicate-Main recovery left replacement paths held by a BLOCKED reservation. | WBS now requires owner-authorized terminal SUPERSEDED disposition for the later conflict, branch quiescence/write revocation, replacement ID, and releases paths only after the terminal event; the narrow incidented historical duplicate exception is explicit. | Exact-head Docs CI and positive/negative duplicate-Main recovery fixtures. | FIXED_PENDING_VERIFICATION |
| `PRRT_kwDOVx1ISc68so7x` | Codex closeout omitted separate NOT_REPRODUCED and WONT_FIX counts. | Codex now requires all five disposition counts to sum to total, with correction/verification metrics reported separately. | Exact-head Docs CI and count reconciliation review. | FIXED_PENDING_VERIFICATION |



### PR #784 — latest scope and exception clarifications (2026-11-27)
A subsequent independent review against head `edc6edf4692eda8de2e30db40c5faad24c3ce331` identified three further consistency gaps. Corrections are now recorded in the canonical documents; exact-head review remains pending.

| Finding ID | Concern | Correction | Verification | Disposition |
|---|---|---|---|---|
| `PRRT_kwDOVx1ISc68sxsM` | Reservation scope summary omitted the owner-approved Codex document. | Ledger reservation scope now enumerates all four authorized documentation paths, including `docs/GLAFIRA_CODEX.md`, and explains both scope amendments. | Exact diff review and latest-head Proofline/CodeRabbit review. | FIXED_PENDING_VERIFICATION |
| `PRRT_kwDOVx1ISc68sxsQ` | Merge gate named #788 without clarifying the gate for #784. | Ledger now explicitly blocks both #784 and #788 on their own exact-head Dispatcher false-green evidence, with run/job IDs and observed jq failure timestamps. | Exact diff review; fix Dispatcher and rerun exact-head checks before either merge. | FIXED_PENDING_VERIFICATION |
| `PRRT_kwDOVx1ISc68sxsT` | Blanket WBS uniqueness wording contradicted the narrow duplicate-Main recovery exception. | Identity rule and regression criteria now cross-reference only the exact owner-authorized incident pair with terminal SUPERSEDED event and replacement reservation; unrelated duplicates remain rejected. | Exact diff review and positive/negative validator fixtures. | FIXED_PENDING_VERIFICATION |

## Append-only W06 reservation amendment — PR #788 — 2026-11-27

### W06 registry extension (legacy registry rows above remain unchanged)

| Work Item ID | Registered parent | Step / executable leaf | Owner | Scope | Status | Evidence / next action |
|---|---|---|---|---|---|---|
| GLAFIRA-S000-W06 | `1.7.2.1.1.1` | `1.7.2.1.1.1.1` | GLAFIRA | Dispatcher PR inventory reconciliation; bounded JSON transport, fail-closed comparison, pagination consistency and regression tests; issue #768 | IN_REVIEW | Implementation and regression-hardening PR #797 on Main base `fa4dd61c766b57d750bc5f08a10355866a9330c6`; exact-head CI, complete job logs and independent review remain mandatory |

### W06 lifecycle event — PROPOSED → READY

- **Event sequence:** `0001`
- **Unique event ID:** `WBS-2026-11-27-GLAFIRA-S000-W06-PROPOSED-READY-001`
- **Transition:** `PROPOSED → READY`
- **Timestamp:** `2026-11-27T20:00:35Z`
- **Actor:** repository owner `micronizationlab`
- **Reason:** owner approved the focused documentation-only reservation and confirmed that the owner is the sole human approver; no third-party human approval is required.
- **Evidence:** owner instruction in this conversation; issue #768; PR #788 and its exact Main base `8f0a8354434c031e1b6f331f2b69b15256d9d7c5`.
- **Next transition:** after PR #788 merges, append `READY → RESERVED` with the exact merge SHA and current Main SHA. The first authorized post-reservation implementation commit then appends `RESERVED → IN_PROGRESS` and updates only the W06 registry `Status` projection in this controlled sub-scope.

### PR #788 owner-approved false-green exception — docs-only scope

- **Waived check:** Project Dispatcher only; its green conclusion is NOT PASSED and is not accepted as evidence of successful reconciliation.
- **Observed exact-head reproduction before the final documentation refresh:** run `46060276952`, job `140712577878`; the log contains `/usr/bin/jq: Argument list too long` and the job still concluded success.
- **Scope:** PR #788 documentation-only reservation; no implementation source, pin or follow-on PR is covered.
- **Owner approval:** the owner explicitly confirmed that the owner is the only approver and authorizes this reservation. No third-party human approval is required.
- **Remaining gates:** Security Scan, Java format, applicable change-aware Docs/path checks, technical triage of actionable review findings, exact-Main freshness and full path-ownership scan.
- **Final exact-head evidence:** publish the final base SHA, PR head SHA, run IDs and job IDs in a top-level PR comment after the last commit; do not add that evidence to the PR head it validates. After merge, append the merge SHA and final evidence in a separate W06 ledger amendment.

### W06 implementation candidate

- **Current candidate:** PR #795, branch `fix/dispatcher-fail-closed-inventory-20261127`, current pre-reservation head `ce186427baf06c1525a7f5c2e262c11d9f43bf9d`.
- **Earlier candidate:** PR #791 is frozen and superseded for this repair.
- **Gate:** after #788 merges, rebase #795 onto exact current Main, preserve its single-file W06 scope, and create a new authorized post-reservation commit. Do not merge until the corrected Dispatcher check and all applicable exact-head checks pass.


### W06 lifecycle events after reservation merge — PR #795

| Sequence | Unique event ID | Transition | Timestamp | Actor | Reason / evidence |
|---|---|---|---|---|---|
| 0002 | `WBS-2026-11-27-GLAFIRA-S000-W06-READY-RESERVED-002` | READY → RESERVED | 2026-11-27T20:02:26Z | GLAFIRA | PR #788 merged; merge SHA `532c8051b87b13fc994706999d2deec8db9cd2be` |
| 0003 | `WBS-2026-11-27-GLAFIRA-S000-W06-RESERVED-IN-PROGRESS-003` | RESERVED → IN_PROGRESS | 2026-11-27T20:12:41Z | GLAFIRA | First post-reservation implementation commit on PR #795; exact commit SHA is recorded in the PR's post-commit evidence comment |


### W06 lifecycle event — PR #797 follow-up hardening

| Sequence | Unique event ID | Transition | Timestamp | Actor | Reason / evidence |
|---|---|---|---|---|---|
| 0004 | `WBS-2026-11-27-GLAFIRA-S000-W06-IN_PROGRESS-IN_REVIEW-004` | IN_PROGRESS → IN_REVIEW | 2026-11-27T20:43:49Z | GLAFIRA | Follow-up PR #797 opened on Main base `fa4dd61c766b57d750bc5f08a10355866a9330c6`; review candidate head at opening `77b7ef9a5397df9da5e922155f3adf0445439ef7`. Scope is the existing W06 reservation: stable open-only inventory, bounded GraphQL-to-REST fallback, duplicate-page rejection, three-snapshot stabilization, empty-inventory confirmation, snapshot-preservation diagnostics and production failure-summary assertions. Exact final head and CI evidence must be refreshed after this ledger append. |

## Append-only W10 reservation amendment — Core pending-delivery recovery guard — 2026-11-28

### W10 registry extension (legacy registry rows and W06 history remain unchanged)

| Work Item ID | Registered parent | Step / executable leaf | Owner | Scope | Status | Evidence / next action |
|---|---|---|---|---|---|---|
| GLAFIRA-S000-W10 | `1.1.7.1.1.1` | `1.1.7.1.1.1.1` (subtask `1.1.7.1.1.1`) | GLAFIRA (active assignment after fresh scan) | Core pending-delivery recovery guard; issue #828 | PROPOSED | PR #834; branch `wbs/GLAFIRA-S000-W10-pending-delivery-journal-guard`; base `06b9bfdee05c9cc626b5fafb7446870b53a0cc5c`; changed files WBS §17 + W10 row/detail only; implementation files `PendingDelivery.kt` and new `PendingDeliveryInstrumentedTest.kt` remain blocked pending #827 merge and exact Main/path pin |

### GLAFIRA-S000-W10 — detailed WBS record

- **Hierarchy:** ancestor chain `1.1` → `1.1.7` → `1.1.7.1`; task `1.1.7.1.1`; subtask `1.1.7.1.1.1`; seven-component executable leaf `1.1.7.1.1.1.1`. The registry parent is the leaf's immediate parent subtask `1.1.7.1.1.1`.
- **Tracker:** issue #828; no legacy Program 150 step is claimed.
- **Owner approval:** explicit owner directive on 2026-11-28 to create the shared defect register and act across all 11 workstreams; this authorizes the W10 registration record, not implementation outside its gates.
- **Accountable executor:** GLAFIRA (active assignment begins only after a fresh priority scan).
- **Independent reviewer:** Proofline (review-only, not the executor); owner acceptance is a separate gate.
- **Reservation PR:** #834; branch `wbs/GLAFIRA-S000-W10-pending-delivery-journal-guard`; exact base SHA `06b9bfdee05c9cc626b5fafb7446870b53a0cc5c`; changed files are WBS §17 and only the W10 registry row + detailed W10 record in this file.
- **Reservation-PR allowed paths:** `docs/GLAFIRA_HIERARCHICAL_WBS_STANDARD.md` §17 and only the W10 registry row + detailed W10 record in this file. No W06/W08/W09 row, other ledger row, event or prior history may be changed.
- **Exclusive implementation paths after reservation merge:** `app/src/main/java/com/micronizationlab/glafira/PendingDelivery.kt`; `app/src/androidTest/java/com/micronizationlab/glafira/PendingDeliveryInstrumentedTest.kt` (new). The first authorized implementation commit may additionally update only the W10 `Status` cell and append W10 lifecycle events in this ledger, and update only the matching W10 projection in `docs/GLAFIRA_HIERARCHICAL_WBS_STANDARD.md` §17, in the same commit as required by §13. No other WBS section, ledger row or prior history is authorized.
- **Scope amendment (2026-11-30):** the matching WBS projection path is explicitly granted only for the W10 §17 projection; this does not activate W10, waive the fresh Action Pool A / Workstream 11 priority scan, or bypass the #827 implementation dependency.
- **Dependencies:** PR #827 supplies the shared symlink-safe preflight. Implementation cannot begin until #827 merges, its exact resulting Main is read, and a separate post-merge pin records the two exclusive implementation paths.
- **Reservation predecessors:** owner approval recorded above; fresh complete Action Pool A / ready-work scan in #782 immediately before assignment, with timestamp, Main SHA and priority-relevant ready item IDs; verify no equal/higher-priority item became dependency-ready between scan and assignment. If the pool changes, repeat the scan. Until then W10 remains PROPOSED and inactive.
- **Implementation predecessors only:** #827 merge, inspection of its exact merged source and a separate exact post-merge Main/path pin. These gates do not block W10's reservation lifecycle.
- **Procedure:** (1) verify shared guard no-follow semantics; (2) replace marker-only path test with the shared recovery guard; (3) ensure early return precedes claim/provider/history/result/ACK writes; (4) add only the narrowest deterministic test seam needed, preserving production defaults; (5) use a symlinked journal to a target directory with no pending marker; (6) invoke actual `executePendingMessage`; (7) assert provider never called, queue unclaimed, no history/result writes and target bytes unchanged; (8) test absent journal, normal pending marker and successful normal dispatch; (9) inspect full exact-head CI logs and JUnit XML.
- **Acceptance:** fail closed on a symlinked journal with no marker; no provider request or result persistence; byte-for-byte target preservation; absent journal and ordinary dispatch continue to work; normal marker remains blocked; actual production execution path is tested; independent review and all required exact-head checks pass.
- **Out of scope:** backup/archive implementation, cryptography, protocol, queue schema, retry policy, UI, scheduler or unrelated Core code.
- **Lifecycle:** owner approval is recorded above; fresh priority scan → PROPOSED → READY before reservation merge; exact PR #834 merge SHA → READY → RESERVED. If reconciliation is interrupted after merge, append READY → RESERVED with the exact merge SHA before any subsequent reservation proceeds. Implementation remains blocked until #827 is merged and a separate exact post-merge Main/path pin is recorded.

### W10 post-merge reconciliation — 2026-11-28

- **Documentation merge:** PR #834 merged as a documentation-only reservation at exact merge SHA `3ae8aaa600cda8bee5276de3ce95baa472b4d2bb`.
- **Lifecycle guard:** the required fresh pre-assignment priority scan was not captured as a complete, timestamped snapshot of both Action Pool A and Workstream 11 before that merge. Therefore this entry does **not** claim a PROPOSED → READY or READY → RESERVED transition.
- **Canonical status:** W10 remains **PROPOSED and inactive**. The merge SHA is recorded for provenance only; it does not authorize implementation, assignment, or edits to `PendingDelivery.kt` / `PendingDeliveryInstrumentedTest.kt`.
- **Next gate:** perform and record the full two-pool priority scan against current protected Main, then obtain the required owner acceptance and append the valid lifecycle transition before implementation. Do not infer readiness from the documentation merge.

## Append-only WBS status transition — GLAFIRA-S024-W01 — 2026-11-29

- **Reservation / WBS / tracker:** `GLAFIRA-S024-W01` / `1.1.6.1.1.1.1` / issue #780; reservation PR #793.
- **Transition:** `RESERVED` → `BLOCKED`.
- **Event identity / sequence:** `GLAFIRA-S024-W01-EVENT-0001`; sequence `1`.
- **Actor / authority:** GLAFIRA coordinator applying the exclusive-path ownership gate; the project owner has not authorized overlapping edits.
- **Timestamp / reason:** `2026-11-29T03:19:23Z`; reason: `GlafiraTaskStore.kt` is already exclusively assigned to the GLAFIRA-S093-W01 storage/state primitive leaf (.1) under the merged reservation #752.
- **Blocker evidence:** PR #752 merged the S093 parent reservation; the ledger assigns `GlafiraTaskStore.kt` to its `.1` leaf. W01 #793 also listed the same path, creating an active exclusive-path collision.
- **Resolution rule:** S093 `.1` must reach verified DONE and release the path. W01 then requires an owner-approved reservation amendment and a fresh exact-Main/path-overlap scan before claiming the path or editing source.
- **Projection:** W01 registry status is BLOCKED with `blocked_from=RESERVED`; the reservation identity and prior state remain immutable.

## Append-only WBS status transition — GLAFIRA-S024-W02 — 2026-11-29

- **Reservation / WBS / tracker:** `GLAFIRA-S024-W02` / `1.1.6.1.1.1.2` / issue #780; follow-on to W01.
- **Transition:** `PROPOSED` → `BLOCKED`.
- **Event identity / sequence:** `GLAFIRA-S024-W02-EVENT-0001`; sequence `1`.
- **Actor / authority:** GLAFIRA coordinator applying the documented predecessor gate; W01 is RESERVED and not DONE.
- **Timestamp / reason:** `2026-11-29T03:18:25Z`; reason: W02 implementation must not start until W01 is merged and accepted DONE.
- **Blocker evidence:** W01 registry entry is RESERVED under PR #793; W02's declared predecessor is W01 DONE.
- **Resume rule:** when the blocker is resolved, append a resolution event and restore only to `PROPOSED`; then satisfy READY/RESERVED gates normally. No source work or dispatch is authorized while BLOCKED.
- **Projection:** W02 registry status is BLOCKED with `blocked_from=PROPOSED`; the prior state and event remain immutable.

## WBS reservation — Core P1 encrypted memory in shared database — 2026-11-27

- **Program:** Step 24 — scoped encrypted memory with provenance, confidence, expiry and owner correction/export/delete. This reservation contributes to Step 24; it does not complete it.
- **Work Item / WBS / parent / tracker:** `GLAFIRA-S024-W01` / executable leaf `1.1.6.1.1.1.1` / parent `1.1.6.1.1.1 — Build encrypted scoped memory persistence` / issue #780.
- **Hierarchy:** `1.1` GLAFIRA Core → `1.1.6` Governed durable Core memory → `1.1.6.1` Shared Core database persistence → `1.1.6.1.1` Encrypted schema and repository → `1.1.6.1.1.1` Build encrypted scoped memory persistence → `1.1.6.1.1.1.1` W01 existing-Core-DB migration, Keystore crypto, project deletion and portable snapshot integration. `1.1.5` remains assigned to Core authority boundaries by approved ADR-0001.
- **Executor / reviewer:** GLAFIRA coordinator / independent CodeRabbit and Proofline review; owner controls merge.
- **Reservation branch / exact base:** `wbs/core-memory-step24-1.1.6.1.1.1.1-20261127` / Main `8f0a8354434c031e1b6f331f2b69b15256d9d7c5`.
- **Reservation PR identity / changed files:** PR #793; actual changed files are `docs/GLAFIRA_EXECUTION_LEDGER.md`, `docs/GLAFIRA_HIERARCHICAL_WBS_STANDARD.md`, and `docs/GLAFIRA_CORE_FOUNDATION_SPEC.md`.
- **Exclusive implementation paths (W01):** `app/src/main/java/com/micronizationlab/glafira/GlafiraMemoryCrypto.kt`; `app/src/main/java/com/micronizationlab/glafira/GlafiraPortableCoreSnapshot.kt`; `app/src/main/java/com/micronizationlab/glafira/ProjectManager.kt`; `app/src/test/java/com/micronizationlab/glafira/GlafiraMemorySchemaMigrationTest.kt`; `app/src/androidTest/java/com/micronizationlab/glafira/GlafiraMemoryBackupInstrumentedTest.kt`; `app/src/androidTest/java/com/micronizationlab/glafira/ProjectManagerDeletionInstrumentedTest.kt`.
- **W01 objective:** add encrypted memory storage primitives to the one authoritative Core database and ensure those rows survive portable Core backup/restore, project deletion and interrupted deletion recovery before repository APIs are implemented.
- **W01 predecessors:** GLAFIRA-S093-W01 storage/state primitive leaf (`.1`) must be verified DONE before W01 may claim or edit `GlafiraTaskStore.kt`; the typed `MemoryRepository` and `CoreMemoryRecord` contracts exist in `GlafiraCoreContracts.kt`. W02 is blocked until W01 is merged, accepted and recorded DONE.
- **W01 out of scope:** no second SQLite database; no repository CRUD/search/export API; no plaintext FTS/index; no UI, agent auto-promotion or model-triggered memory writes; no change to task queue semantics; no export of Android Keystore key bytes; no claim that Program Step 24 is complete.
- **Deferred exclusive implementation paths (reserved for W01 but not editable yet):** `app/src/main/java/com/micronizationlab/glafira/GlafiraTaskStore.kt` remains owned by GLAFIRA-S093-W01 `.1` until verified DONE. `app/src/main/java/com/micronizationlab/glafira/GlafiraCoreBackupCoordinator.kt` and `app/src/main/java/com/micronizationlab/glafira/BackupArchive.kt` remain owned by the active Backup & Recovery work item / PR #798 until that work is verified DONE. W01 is BLOCKED from editing all three paths in the meantime. After release, each path may be claimed only by an owner-approved reservation amendment, a fresh exact-Main scan and a non-overlapping path check before any edit.
- **W01 procedure:** (1) inspect `GlafiraTaskStore` schema v12 and migration/test patterns; (2) add schema v13 tables in the existing `glafira_core_tasks.db`; (3) make migration additive and transactional, preserving task, ownership, trace, outbox and result rows; (4) bind memory identity and security-relevant metadata (record ID, schema version, scope type/ID, classification, kind, status and expiry) into AES/GCM associated data so SQLite label tampering fails authentication; (5) implement a durable, idempotent project-deletion intent/recovery protocol in `ProjectManager`: a later failure in message/history/preferences cleanup must leave the project explicitly pending deletion and non-usable, never silently restore it as active after its memory has been irreversibly removed; retry must finish all cleanup; (6) keep key bytes outside SQLite and portable backup, and fail closed on missing/invalidated keys without silently replacing them; (7) update `GlafiraPortableCoreSnapshot`, `GlafiraCoreBackupCoordinator` and `BackupArchive` staging flow so memory is exported as logical payloads only inside the authenticated encrypted archive, never as source-device ciphertext or Keystore key bytes; decrypted memory must not remain as plaintext under persistent `filesDir` if the process stops before archive creation—use streaming or encrypted ephemeral staging with crash-safe cleanup; (8) version the portable snapshot and migrate pre-W01 v2 and v3 archives through the existing ordered migration chain, then supply an empty memory table for the new schema while preserving every prior table and row; (9) during restore, validate each logical payload and re-encrypt it with the destination installation's Keystore key before committing; (10) add migration, AAD tamper, project-deletion failure/retry, interrupted-export, legacy-v3, clean-install/cross-device restore-and-decrypt, and missing-destination-key fail-closed tests; (11) run exact-head Android JVM, APK, Shared Contracts and managed-emulator tests and inspect full logs.
- **W01 acceptance:** one authoritative Core database; schema v12→v13 is additive/transactional and preserves existing rows; memory access-control metadata is authenticated as AES/GCM AAD; project deletion uses a durable intent so partial cleanup cannot expose an active project with deleted memory and retry completes idempotently; decrypted memory is never left in persistent plaintext staging after interruption; v2 and v3 portable archives migrate compatibly through the existing ordered migration chain to the new snapshot schema; portable backup exports logical memory payloads only inside the authenticated encrypted archive, never source ciphertext/key bytes; restore re-encrypts with the destination installation's Keystore key; clean-install/cross-device restore decrypts successfully and missing destination key fails closed without partial restore; exact-head Android JVM, Debug APK, Shared Contracts, managed-emulator Backup/Restore instrumentation, Security Scan, Project Dispatcher, Docs CI and independent review pass.
- **Follow-on W02:** `GLAFIRA-S024-W02` / leaf `1.1.6.1.1.1.2` — implement the existing typed `MemoryRepository` contract from `GlafiraCoreContracts.kt` without changing its method types: `put/get/search/update/delete/export` each receive `MemoryAccessContext`; use `CoreMemoryRecord`, `MemoryIdentifier`, `MemoryQuery` and `MemoryExport`. Exclusive paths: `app/src/main/java/com/micronizationlab/glafira/GlafiraSqliteMemoryRepository.kt`; `app/src/main/java/com/micronizationlab/glafira/GlafiraCoreRuntimeOwner.kt`; `app/src/test/java/com/micronizationlab/glafira/GlafiraSqliteMemoryRepositoryTest.kt`. W02 acceptance covers actor/project/role/scope/classification authorization before decrypt; authenticated AAD metadata; no unscoped get-all; PROPOSED-by-default agent writes; owner-only confirmation; provenance; expiry/supersession/tombstones; bounded deterministic search; exact-head tests and independent review. W02 cannot start before W01 is merged and accepted.
- **Reservation freshness gate:** immediately before merging this reservation, re-read current Main and every open reservation PR/draft; verify no duplicate WBS leaf, allow repeated Work Item IDs only for leaves under the same registered parent, reject cross-parent Work Item reuse, and reject overlapping implementation paths. If overlap is found, do not activate either reservation until the conflict is reconciled. The same scan is repeated before implementation dispatch.
- **Status:** W01 BLOCKED (`blocked_from=RESERVED`) / NOT IMPLEMENTED because `GlafiraTaskStore.kt` is exclusively held by GLAFIRA-S093-W01 `.1`; W02 BLOCKED (`blocked_from=PROPOSED`) / NOT IMPLEMENTED (dependency: W01 not DONE). Source edits are prohibited until the S093 path is released and the owner-approved W01 reservation amendment is merged. PR #41 remains a stale reference only; its second-database design is explicitly rejected.

## WBS reservation — Backup & Recovery owner-facing UX design — 2026-11-25

- **Work Item / WBS / parent / Program:** `GLAFIRA-S095-D01` / `1.2.2.1.1` / parent `1.2.2.1 — Manual backup and restore UX` under `1.2.2 — Owner-facing backup and restore experience` / tracker issue #678 / Program Step 95 (partial: manual backup prerequisites, progress, verification and actionable errors).
- **Hierarchy:** `1.2` Backup and Recovery → `1.2.2` Owner-facing backup and restore experience → `1.2.2.1` Manual backup and restore UX → `1.2.2.1.1` Define owner-facing information architecture and wireframe-level lifecycle states.
- **Trigger / priority:** Backup & Recovery lane's assigned Amazon Q executor for #670 supplied no acknowledgement, branch, commit or test evidence after repeated requests. The Amazon Q label/reservation was released; #670 remains BLOCKED and is not replaced by this design task. This is the separate GLAFIRA DESIGN fallback requested by the owner.
- **Executor / reviewer:** GLAFIRA coordinator (design specification only); independent documentation reviewer. Owner must explicitly approve the final design before WBS status can move to DONE or implementation can be authorized.
- **Branch / base / PR:** `design/backup-recovery-owner-flows-v2-20261125`, based initially on Main `155b5dd117b97579983d3aa9df6a9e8a69c30e1e`; design PR #683.
- **Exclusive files in PR #683:** `docs/design/BACKUP_RECOVERY_UX.md`; `docs/GLAFIRA_EXECUTION_LEDGER.md` (this reservation and its evidence only).
- **Dependencies:** No predecessor for information architecture and wireframe-level flows. Shared visual tokens in issue #679 are a dependency only for final visual styling; mark token-dependent values as pending and do not invent approved colors, typography or component measurements.
- **Objective:** Specify owner-facing create/export, destination selection, progress, verification, restore preflight, conflict/rollback, interruption/re-entry and recovery-required journeys, including success/loading/empty/error/unknown/cancel states and accessible descriptions.
- **Safety boundary:** No Core behavior, archive schema, encryption, key/passphrase handling, backup implementation, restore implementation, permissions, Bridge protocol or security/approval boundary changes. Never place secrets in examples, logs, URLs or UI copy. Design does not replace the separate clean-device restore or physical-device acceptance work.
- **Numbered execution procedure:**
  1. Read current Main archive/backup contracts and record which manifest fields and destination-verification facts are actually available; do not infer missing metadata.
  2. Draft the information architecture and wireframe, separating selected destination from immutable operation/verified-copy destination.
  3. Define manual backup and local export entry points, destination selection, exact destination read-back verification, and safe outcomes for first-run/no-verified-copy states.
  4. Define remote overlap fencing, promotion, cleanup reconciliation and ambiguous provider outcomes without blind retries or unsupported copy-presence claims.
  5. Define restore staging, authenticated digest-bound preview, destructive Core-data replacement, vault inclusion, new installation identity, non-authoritative replica and owner re-review.
  6. Define recovery passphrase retry, fail-closed terminal recovery state, cancellation boundary, process-death re-entry and truthful unknown states.
  7. Add Android/Desktop adaptation notes; leave #679 visual tokens pending and do not invent visual styling.
  8. Run Markdown lint and link checks on both changed files; review every PR comment against the updated text and preserve comments that require owner decision.
  9. Submit PR #683 for independent documentation review and explicit owner approval; do not mark the leaf DONE before approval.
- **Acceptance / tests:** Each journey has entry conditions, owner action, visible status, state transition, failure/retry behavior and recovery guidance; platform adaptation notes cover Android and Windows Desktop first, with iOS consistency; manifest and archive facts are grounded in the current contract; visual tokens explicitly pending #679; Markdown lint and link checks pass; every review finding is resolved or explicitly retained as an owner decision; affirmative owner approval is recorded before DONE.
- **Size exception:** owner explicitly authorized temporary PR-size-limit exceptions for the current remediation cycle on 2026-11-29; PR #683's 219 added lines are covered by that authorization. This is temporary and does not change repository limits.
- **Status:** RESERVED / awaiting independent review and explicit owner approval. The first scratch branch `design/backup-recovery-owner-flows-20261125` was superseded before PR submission; no implementation or WBS completion is claimed.

## Proposed WBS registration — Bridge pairing UX — 2026-11-28 (PR #801 W08-only repair)

This is a W08-only registration. PR #801 registers Bridge pairing UX only; it does not register Windows Agent UX (which is handled separately by PR #837). The 2026-11-28 owner directive authorized the registration, and the 2026-11-30 owner directive explicitly accepts advancing W08 now because it is blocking downstream work. This is a narrow priority override for this documentation-only reservation; it does not authorize editing the future design artifact or changing runtime behavior. The controlled shared-ledger exception applies only to the W08 registry row and detailed W08 record; all other rows and prior events remain unchanged.

### W08 registry extension (legacy registry rows and W06 history remain unchanged)

| Work Item ID | Registered parent | Step / executable leaf | Owner | Scope | Status | Evidence / next action |
|---|---|---|---|---|---|---|
| GLAFIRA-S000-W08 | `1.3.1.1.1.1` | `1.3.1.1.1.1.1` | GLAFIRA (owner-approved W08 priority override) | Android↔Windows Hub pairing UX design; issue #677; future deliverable `docs/design/BRIDGE_PAIRING_UX.md` | RESERVED | Reservation PR #801 merged at exact SHA `995c143c252fc93454c45c646af18a0657c9235e`; W08 READY → RESERVED is recorded. Future design artifact remains blocked pending separate exact post-merge Main/path pin. |

### GLAFIRA-S000-W08 — Bridge pairing UX
- **Hierarchy:** task `1.3.1.1.1`; subtask `1.3.1.1.1.1`; seven-component executable leaf `1.3.1.1.1.1.1`.
- **Tracker / future scope:** issue #677; exclusive future deliverable `docs/design/BRIDGE_PAIRING_UX.md` only.
- **Accountable executor:** GLAFIRA (owner-authorized; W08 reservation is READY under the explicit 2026-11-30 owner priority override; design artifact remains gated by merge and exact post-merge path pin).
- **Independent reviewer:** Proofline (review-only, not the executor); owner acceptance is a separate gate.
- **Reservation-PR allowed paths:** `docs/GLAFIRA_HIERARCHICAL_WBS_STANDARD.md` §15 and only the W08 registry row + detailed W08 record in this file. No other ledger row, event or prior history may be changed.
- **Future exclusive path:** `docs/design/BRIDGE_PAIRING_UX.md`, not authorized for editing by this reservation PR.
- **Dependencies:** Windows Hub pairing/enrollment contract #123; owning-Core authority and trusted recipient boundary #366; Android client dependency chain #392/#381; shared tokens #679/#684. Until shared tokens are accepted, information architecture and wireframes only.
- **Owner approval:** the 2026-11-28 directive authorized W08 registration; the explicit 2026-11-30 instruction to proceed because W08 is blocking downstream work accepts this W08 reservation and narrowly overrides the no-higher-priority hold for the documentation-only registration. It does not authorize implementation of the design artifact or runtime behavior.
- **Predecessors / priority gate:** the two-pool scan is recorded in #782 at 2026-11-30 12:55:11 UTC against protected Main `c450fee8513b061c8d77c1cde68815dbb2f61ca0`. Action Pool A had 82 open PRs; P0 #260/#266 and P2 Backup #790 plus the stacked recovery chain remain active; #828 is blocked by closed-unmerged #827; #858 still requires its own WBS reservation. Workstream 11 intake checked #706/#707/#708/#709/#710/#727/#430/#473; no helper-authored report or new helper PR was found in those assigned items. The pools are not empty of higher-priority work. The owner explicitly overrides the no-higher-priority hold for this documentation-only W08 reservation so it can proceed in parallel and unblock W09; no runtime/source paths or build/release capacity are taken from P0/P2 work. Re-read Main and both pools immediately before the design assignment; any intervening relevant change invalidates the pin.
- **Procedure:** (1) inventory actual Android and Hub contracts; (2) specify expiring invitation and QR/manual-code fallback; (3) specify one-time bootstrap proof and visual SAS/fingerprint comparison with mismatch abort; (4) allow controlled display of the short-lived one-time proof only on the owner-approved enrollment screen; (5) prohibit reusable credentials, private keys and bearer secrets from logs, diagnostics, screenshots and persistent UI; (6) specify least-privilege scopes and explicit approval/denial; (7) specify device inventory, revoke/rotate, reconnect and restart recovery; (8) cover loading/empty/success/error/expired/cancelled/revoked and accessibility states; (9) cite an existing contract for every action or mark it FUTURE.
- **Acceptance:** complete state/screen/control inventory; no trust based on device name or arbitrary LAN endpoint; SAS and ephemeral QR/manual-code proof are visible only in the controlled owner-approved enrollment flow; no reusable credentials or secrets logged/persisted; distinct paired/connected/offline/pending/revoked states; independent review and owner approval. No live LAN/two-PC acceptance is implied.
- **Out of scope:** TLS, cryptography, protocol, permissions, runtime, database/schema, Android HTTPS server, Hub authority and security-policy changes.
- **Lifecycle:** PR #801 merged successfully at `995c143c252fc93454c45c646af18a0657c9235e`; W08 READY → RESERVED is recorded against that exact merge SHA. The future design file remains blocked until a separate exact post-merge Main/path pin is recorded.


## Append-only W13 registration — Multi-AI provider refusal attribution — 2026-12-01

### W13 registry extension

| Work Item ID | Registered parent | Step / executable leaf | Owner | Scope | Status | Evidence / next action |
|---|---|---|---|---|---|---|
| GLAFIRA-S000-W13 | `1.10.2.1.1.1` | `1.10.2.1.1.1.1` | GLAFIRA (one-time owner authorization) | Explicit provider-refusal attribution and GLAFIRA identity boundary; issue #858 | IN_PROGRESS | Branch `fix/provider-refusal-attribution-20261201`; implementation commits `3800ede39111f5437fa73e629de46a1d9e0179ea`, `90a581c75b6acf7c986c815c9cd3db89f0ef7a22`, `9fc60c29a77a84fbb204a916581548d0eae82322`, `b4dc9f7f1035ade2392e05275931a93e4f47d4d9` (redact credential-like refusal reasons), `12e1dbb180f93cbb1cf62be8c72a1d4a93bcb4fc` (redaction and false-positive regression cases); no tests/CI or merge |

### GLAFIRA-S000-W13 — detailed reservation and one-time authorization

- **Hierarchy:** `1.10` Multi-AI / specialists → `1.10.2` provider response integrity and attribution → `1.10.2.1` preserve GLAFIRA identity on provider refusal → `1.10.2.1.1` structured refusal classification → `1.10.2.1.1.1` conservative refusal recognition and regression coverage → executable leaf `1.10.2.1.1.1.1`.
- **Tracker:** issue #858.
- **Owner authorization:** one-time authorization supplied 2026-12-01 to create the runtime WBS and proceed with this scoped repair. This is separate from the already-merged Multi-AI design reservation #766/#680.
- **Executor:** GLAFIRA coordinator. **Reviewer:** independent review required before merge.
- **Branch:** `fix/provider-refusal-attribution-20261201`, created from current `main`.
- **Exclusive implementation paths:** `app/src/main/java/com/micronizationlab/glafira/AiProviderResult.kt`; `app/src/main/java/com/micronizationlab/glafira/AiProviderClient.kt`; `app/src/test/java/com/micronizationlab/glafira/AiProviderOutcomeTest.kt` (existing provider-outcome suite).
- **Scope:** classify explicit first-person provider refusals only when they occur at the beginning of provider output; preserve provider ID and bounded reason; report in Russian that the restriction belongs to the named provider, not GLAFIRA Core.
- **No-go boundaries:** no automatic retry, provider switching, paid fallback, provider-key changes, billing, wallet, credentials access, or universal safety-policy changes.
- **Procedure and acceptance:** conservative English/Russian refusal patterns; ordinary negative answers and quoted refusals remain normal content; structured `PROVIDER_REFUSAL` failure with `REJECTED` outcome; Russian provider attribution; regression tests for true positives, false positives and non-refusal errors; exact-head review and validation only when owner reauthorizes checks.
- **Current implementation evidence:** commits `3800ede39111f5437fa73e629de46a1d9e0179ea` (structured refusal metadata and conservative classifier), `90a581c75b6acf7c986c815c9cd3db89f0ef7a22` (provider boundary uses classifier), and `9fc60c29a77a84fbb204a916581548d0eae82322` (corrected regex word-boundary and sentence extraction), `7af59f9d6cec523ab8cce5fb3d09e53e0ca2bf27` (English/Russian refusal and false-positive regression cases), `b4dc9f7f1035ade2392e05275931a93e4f47d4d9` (redacted credential-like values from refusal metadata), and `12e1dbb180f93cbb1cf62be8c72a1d4a93bcb4fc` (added redaction and Russian false-positive/non-refusal HTTP regression cases), `4a9bec68deff5de826ef938515615621d1f203c0` (added explicit answer/fulfill/complete refusal verbs while excluding “cannot help but”), and `f7c1eb68d3a438c19445cf69c4ee8b68c012b170` (covered the idiomatic-negative false positive and explicit answer refusal).
- **Status:** IN_PROGRESS, unvalidated. No PR created, no tests/build/CI run, no merge. A reviewable PR and exact-head validation remain future gates; the one-time authorization does not waive them.
### W13 lifecycle events — one-time owner authorization — 2026-12-01

| Sequence | Unique event ID | Transition | Actor | Reason / evidence |
|---|---|---|---|---|
| 0001 | `WBS-2026-12-01-GLAFIRA-S000-W13-PROPOSED-READY-001` | PROPOSED → READY | Owner / GLAFIRA | Owner explicitly approved the one-time provider-refusal attribution runtime WBS; no retry/fallback/billing scope. |
| 0002 | `WBS-2026-12-01-GLAFIRA-S000-W13-READY-RESERVED-002` | READY → RESERVED | GLAFIRA | Exact current Main `70879b2e5063e44930152b2c1ebb4d91553b4c7`, owner authorization, branch and two exclusive Kotlin paths recorded. |
| 0003 | `WBS-2026-12-01-GLAFIRA-S000-W13-RESERVED-IN_PROGRESS-003` | RESERVED → IN_PROGRESS | GLAFIRA | First authorized W13 source commit `3800ede39111f5437fa73e629de46a1d9e0179ea` to reserved implementation path. |

