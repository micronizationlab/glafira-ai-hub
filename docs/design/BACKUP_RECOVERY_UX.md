# GLAFIRA Backup & Recovery — Owner UX

**WBS:** `GLAFIRA-S095-D01` / `1.2.2.1.1` · **Program mapping:** Step 95 (partial)  
**Status:** proposal; explicit owner approval required before this leaf can be marked DONE or implementation can begin. **Visual tokens:** pending #679.

This is an information-architecture and interaction specification, not approved visual styling. It does not authorize runtime, archive-schema, encryption, permission, Bridge or security-boundary changes.

## 1. Intent and safety invariants

Give the owner a truthful answer to four questions: what is protected, where each verified copy lives, what is happening, and what restore will change. Use the ICQ 2003 flower identity with Apple/macOS clarity; final colors, type, spacing and component measurements wait for #679.

- Show **last verified backup** separately from last attempted operation.
- Bind every operation and verified result to an immutable destination identity/URI captured at operation start. Display the destination of the verified copy separately from the currently selected destination.
- Serialize or fence promotion and cleanup for a destination. A worker may promote only its own authenticated upload while its operation generation is current. It may delete an older copy only after the replacement is verified and the provider's current inventory confirms that the target is obsolete.
- If a provider write/delete acknowledgement is ambiguous, show **state unknown** until read-back/listing reconciles it. Do not claim that both copies remain, blindly retry a new upload, or delete an object based only on a missing acknowledgement. Reconcile using the original operation/request identity first.
- Never delete the last known-good copy before its replacement is verified and durably promoted. If cleanup cannot be reconciled, retain the safe known copy and report the exact uncertainty.
- Never display, log, export or transmit passphrases, raw keys, API credentials or vault plaintext. Non-exportable Android Keystore keys used for encryption/signing are not prohibited; they remain device-local and are never included in archives.
- Do not persist a raw backup passphrase for unattended work. Until an owner-approved, Keystore-wrapped unattended authentication contract exists and is implemented, keep scheduled/daily backup disabled and explain why. Manual operations request the passphrase when needed. A future encrypted credential option requires explicit owner opt-in and separate security review.
- Clearly disclose the encrypted vault file if it is included in an archive; vault plaintext and unlock credentials are never exposed. Unlocking the restored vault remains a separate owner action.
- Restore is an exact snapshot of the archive's supported app-private contents. The preview must disclose replacement of Core records, removal of files absent from the snapshot, reset/review of interrupted work, and the loss of newer local state.
- A restore preview is bound to the exact staged archive bytes and digest that were authenticated. After confirmation, apply only that staged copy; never reopen a mutable provider URI and silently restore different bytes.
- A restored installation receives a new installation identity and is a non-authoritative replica. It must re-pair/re-authorize; interrupted work remains stopped for owner review and reconciliation before resuming.
- Interrupted restore or failed rollback leaves a blocking **Recovery required** state and Core paused. Never imply that restart clears it.
- WorkManager timing is best-effort; never promise an exact run time.
- No design decision changes Core behavior, archive schema, encryption, permissions, Bridge protocols or security boundaries.

## 2. Settings information architecture

**Settings → Backup & Recovery**

1. **Protection summary:** last verified date/time, the verified copy's destination, size and known archive metadata; last attempt and its outcome are separate; next best-effort window only when scheduling is supported.
2. **Selected destination:** provider/folder and permission state. Changing this selection never rewrites the destination recorded for an earlier verified copy or an in-flight operation.
3. **Backup inventory:** show manifest file entries and explicit exclusions. Derive a category only from a documented path-to-category mapping. The current manifest does not provide a complete included/unavailable category catalog or source app version; show **not reported by this archive** rather than inventing values.
4. **Backup controls:** Back up now; Export archive to device; Verify latest copy. Scheduled backup is disabled until the secure unattended authentication prerequisite is approved and implemented.
5. **Recovery:** Restore from backup, staged-archive preview, recovery-passphrase requirement, destructive-change summary and post-restore reauthorization notice.
6. **Activity/help:** recent operation ID, immutable destination, last durably recorded phase, verified object reference when available, and actionable errors; no raw payloads, secrets or sensitive file paths.

Android's current destination path is the system document picker and an installed document provider (e.g. Drive/Yandex when exposed by that provider). Do not imply a direct OAuth/REST connector. Windows Desktop should reuse the same state language with desktop destination selection; iOS follows when scheduled.

### Empty and loading states

- **No verified backup:** “No verified backup is recorded for this destination yet. An unverified archive may still exist; verify it before relying on it.” Primary action: **Back up now** or **Export archive to device**. Do not show an old timestamp or imply protection.
- **No activity:** “No backup or restore activity yet.”
- **Loading:** show “Checking backup status…” and keep stale values visibly labeled as last-known, not current. Do not show a verified state until the current source has been checked.
- **Unknown:** if operation or provider state cannot be reconciled, label it unknown and offer a safe recheck; do not convert unknown into success or failure.

## 3. Main screen wireframe

```text
[GLAFIRA flower]  Backup & Recovery
[Protection state]  Last verified · verified-copy destination · size
                    Last attempt · operation ID · outcome
                    Next window · best effort (only when supported)
[Selected destination] Provider/folder · access status
                      [Change destination] [Recheck access]
[Backup contents]   Manifest entries · explicit exclusions · unknown metadata
                    [View manifest]
[Actions]           [Back up now] [Export archive to device]
                    [Verify latest copy]
[Schedule]          Disabled until secure unattended authentication is available
[Recovery]          [Restore from backup]
[Recent activity]   Verified / failed / unknown / cancelled + next action
```

Example values are illustrative; runtime values must come from actual manifest, destination, operation and verification records. Never attribute a completed operation to the currently selected destination if that differs from the immutable destination recorded for the operation.

## 4. Create backup, local export and verify

### Preflight

- Confirm destination and persistent write access; if permission expired, offer Reconnect and keep the previous destination setting until a new one succeeds.
- Capture an immutable destination identifier/URI and operation ID before work starts.
- Request the recovery passphrase for this manual operation; never prefill or store the raw passphrase.
- Explain remote backup versus local export. Local export uses the system document picker and a user-selected file destination.
- If Core maintenance/recovery is unavailable, explain that backup is waiting and do not start a conflicting operation.
- Scheduled backup remains unavailable until a reviewed Keystore-wrapped unattended authentication design exists. Do not silently fall back to a missing or plaintext-stored passphrase.

### Progress

Show named phases only when the worker can support and durably record them: consistent snapshot → encrypted archive creation → local authentication → destination write/upload → read-back of the exact destination object → authentication/verification of the saved copy → fenced promotion → provider inventory reconciliation → best-effort cleanup of obsolete copies. Do not invent percentages or stages. Persist operation ID, immutable destination, phase and verified-object reference before advancing where the runtime supports it; after process death, reconcile with the provider and show **unknown** if the last confirmed stage cannot be established.

### Local export

1. Owner selects **Export archive to device** and chooses a document destination.
2. Create and authenticate the encrypted source archive.
3. Compute and retain the source archive's cryptographic digest, then write to the selected destination without overwriting an unrelated file.
4. Read back the exact destination copy, require its digest to match the source archive, and authenticate that same read-back copy. Authentication alone is insufficient because a provider may return an older valid archive.
5. Show **Local export verified** only after destination read-back, digest equality and authentication all succeed. If read-back is unavailable or fails, show **Export not verified** and do not describe the destination file as usable.

### Remote outcomes

- **Verified:** show the immutable destination, timestamp, size and verified object identity; update Last verified only after destination read-back/authentication and promotion succeed.
- **Verified; cleanup pending:** show the verified replacement and report old-copy inventory as **unknown** until provider reconciliation proves which copies remain. Never assert “both copies remain” from a failed delete acknowledgement.
- **Upload outcome unknown:** reconcile the original operation/request identity and provider inventory before retrying. Do not issue an unlinked second upload.
- **Cancelled/interrupted:** state the last durably confirmed phase, whether a verified copy is confirmed to exist, and whether provider state is unknown.
- **Failed before first verified backup:** say that no verified backup exists. Only say a previous copy was kept when its continued presence has been confirmed.

## 5. Destination states

| State | Message/action |
|---|---|
| Not selected | No destination configured · Choose destination |
| Connected | Write access available · Back up now |
| Permission expired | Access expired; the last verified copy remains at its recorded destination only if rechecked · Reconnect |
| Read-only | Persistent write access unavailable · Choose another folder |
| Offline/unavailable | Destination cannot be reached · Retry later |
| Quota/storage limit | Not enough destination capacity · Free space or choose another |
| Provider error | Provider did not confirm the operation · Reconcile status before retrying |
| Operation in progress | Show the operation's captured destination, not a newly selected folder |
| Provider outcome unknown | Destination state is unknown · Recheck/reconcile before another write or cleanup |

A stored URI alone does not prove a destination is connected. Recheck the actual permission at operation start. Never promise permanent free storage or capacity.

## 6. Verify latest copy

1. Identify the exact archive, immutable destination and operation/object identity.
2. Read back the destination object; for local export, read back the selected file.
3. Authenticate the saved bytes; validate manifest, hashes and compatibility data actually present.
4. Show Verified only after all checks pass.
5. On failure, preserve the last known-good copy and classify access, transport, authentication, corruption or compatibility. If provider state is ambiguous, reconcile before retrying.

Verification is read-only: it never rotates, replaces or deletes backup objects. The current manifest exposes file entries and explicit exclusions; source app version and full included/unavailable categories are not guaranteed. Display only values present in the manifest or derived from a documented path mapping; otherwise show **not reported**.

## 7. Restore flow

### Inspect before mutation

Stage the selected archive into protected app-private storage, authenticate it and calculate a digest before presenting the preview. Show the archive date and source only when present in authenticated metadata; show app/schema compatibility only when the manifest supplies it or the runtime can verify it. Bind the preview and confirmation to the staged file identity/digest. If the original provider object changes after staging, the staged authenticated copy remains the only input to this restore.

Show actual manifest file entries and explicit exclusions. The encrypted `password_vault.enc` file may be included in the archive; disclose that encrypted vault data is restored and requires a separate vault unlock. Do not claim that the encrypted vault file is excluded. Raw passphrases, API/OAuth credentials, non-exportable Android Keystore keys, owner grants, approvals, leases and live installation authority are not restored.

### Explicit confirmation

Explain both:

- **Restored:** exact staged snapshot contents and manifest exclusions; encrypted vault file inclusion where present and separate unlock requirement.
- **Changed:** current app-private files absent from the archive may be removed; live Core records are replaced by the selected snapshot; newer tasks/results and local state may disappear; interrupted/running work is reset or marked for review/reconciliation; owner approvals, leases and device authority are not carried over.
- **Authority:** restore creates a new installation identity and a non-authoritative replica. Fresh owner authorization and peer re-pairing are required before external actions or task execution.

Require a separate owner confirmation that names the archive, digest/identity and destructive consequences. Label the final action **Restore this staged snapshot**, not a generic Continue. Apply only the staged authenticated bytes after confirmation.

### Progress and cancellation

Selected archive read → stage and authenticate → preview/digest confirmation → portable Core compatibility validation → local safety snapshot verification → staged apply → database/Core health verification → recovery completion. Do not claim “Restored” before the final health check. If a phase is not observable, show overall progress rather than invented detail.

- Before mutation begins, cancellation is safe: discard the staged selection, preserve current data and return to archive selection.
- Once staged apply starts, disable user cancellation. Leaving the screen does not cancel the operation; show that it continues under the coordinator's maintenance lease.
- If the process dies or apply fails after mutation begins, do not infer cancellation success. Enter **Recovery required**, preserve journal/safety material and keep Core paused until rollback/recovery is verified.

### Outcomes

- **Restored and verified:** show archive identity/date and categories supported by the manifest; disclose new installation identity, non-authoritative replica status, vault unlock requirement and fresh owner review/re-pairing.
- **Rejected before mutation:** explain wrong passphrase, authentication failure, unsupported version, corrupt manifest or incompatibility; say current data is unchanged only when proven.
- **Commit durable; journal cleanup pending:** the recovery transaction reached its durable commit point, but cleanup did not finish. The commit may represent either the selected archive being applied or the prior state being restored by rollback. Unless a separate durable outcome record identifies which path completed, show “Очистка журнала ожидает завершения; результат применения выбранного архива неизвестен.” Keep Core paused. **Continue recovery** completes committed cleanup without asking for a passphrase; it must not roll back or infer which data set is active from the commit marker alone.
- **Apply failed; rollback verified:** state that restore failed and previous local state was restored and verified.
- **Rollback failed/interrupted/unknown:** enter Recovery required; preserve journal/safety material; keep Core paused; no Ignore action or success claim.

## 8. Recovery required

This is a blocking state, not an ordinary error banner.

- Title: **Recovery required**. Explain that restore was interrupted or rollback could not be verified.
- Show only verified, non-sensitive facts: last durably known stage, journal presence and Core paused status. If stage cannot be reconstructed, show **last stage unknown**.
- **Committed state:** a valid durable `restore.committed` marker proves that a recovery transaction crossed its commit point; it does not, by itself, distinguish successful application of the selected archive from a committed rollback to the prior state. **Continue recovery** only re-syncs the journal and finishes committed cleanup. This path does not need the backup passphrase and must not attempt rollback. The coordinator's `recover` API returns `Unit`, not a `COMMITTED_CLEANUP_COMPLETED` result. After it returns, the UI must re-check `GlafiraCoreBackupCoordinator.hasInterruptedRestore(context)`; report journal cleanup complete only when that check is false, and otherwise keep the recovery gate visible. Report the data outcome as unknown unless a separate authenticated, durable outcome record proves whether the selected archive or the prior state was committed.
- **Pending rollback state:** when `restore.pending` exists without a committed marker, **Continue recovery** requires the same passphrase used to create the interrupted restore's safety archive, because recovery must authenticate and apply that archive. Do not store the passphrase; allow a fresh retry after authentication failure.
- Recovery may fail because safety material is missing/corrupt, the journal is unsafe, or its Keystore key is unavailable. In that terminal state, keep Core blocked, preserve every remaining artifact, explain that automatic recovery cannot continue, and offer only safe escalation: export redacted diagnostics and contact the owner/operator. Never offer Ignore, delete, or bypass.
- No ordinary backup, task dispatch or project mutation while the Core recovery gate is closed.
- Do not expose raw paths, keys, decrypted snapshots or stack traces. Any diagnostic export must be explicitly redacted.

## 9. Error copy pattern

Use **what happened → what is confirmed safe → next action**. The copy must branch on whether a verified copy is actually confirmed to exist.

- Permission expired, prior copy confirmed: “GLAFIRA can’t write to this folder. Your last verified backup remains at [recorded destination]. Reconnect or choose another destination.”
- Permission expired, no prior copy: “GLAFIRA can’t write to this folder. No verified backup exists yet. Reconnect or choose another destination.”
- Upload interrupted, provider state reconciled and no valid object exists: “The previous upload did not produce a verified copy. [Confirmed last-copy status]. Check destination access, then retry the backup.”
- Upload interrupted, provider state reconciled and the exact object is present: “The uploaded archive matches this operation. Verify/promote this saved copy; do not upload it again.”
- Upload interrupted, provider state unknown: “The provider did not confirm whether the upload completed. Backup status is unknown. Recheck this operation before starting another upload.”
- Remote verification failed: “The destination copy could not be verified and was not made current. The last verified copy is [confirmed status]. Recheck folder access, then run Verify latest copy; start a new backup only after provider inventory is reconciled.”
- Wrong passphrase: “This backup could not be authenticated. Your current data has not been changed.” Use only when pre-mutation failure is established; offer **Try again** with the correct passphrase.
- Rollback authentication failed while the journal and safety archive are present and validated: “The recovery archive could not be authenticated. Core remains paused. Re-enter the passphrase used for this interrupted restore to retry authentication.” Offer a passphrase retry only for this retryable authentication case.
- Rollback material is missing/corrupt, the journal is unsafe, or its Keystore key is unavailable: “Automatic recovery cannot continue because required recovery material is unavailable or unsafe. Core remains paused and all remaining evidence is preserved. Export redacted diagnostics and contact the owner/operator.” Do not offer a passphrase retry, Ignore, delete or bypass for terminal failures.

Never claim a previous backup exists, remains unchanged, or is still available without a current confirmed record or provider reconciliation. Never claim rollback succeeded without verification.

## 10. Accessibility and acceptance

- Every state has text; color/icon are supplementary. Announce status changes to assistive technology.
- Progress exposes the current durably recorded phase as text; never rely on animation alone.
- Restore confirmation names the exact staged archive and digest, destructive consequences, Core record replacement, authority reset and encrypted-vault inclusion where present.
- Controls have persistent labels, logical reading order, visible focus and adequate touch targets.
- Errors sit beside the relevant action and remain available after focus moves.
- Acceptance covers first-run/no-verified-backup, empty activity, loading, selected versus verified destination, local export/read-back, remote operation reconciliation, overlap/fencing, success/error/unknown/cancel states, staged-archive identity, Core replacement, vault disclosure, recovery passphrase retry, terminal recovery failure, secret exclusion and Android/Desktop adaptation.
- Shared visual tokens remain pending #679.
- Explicit owner approval of this design is required before this WBS leaf can be marked DONE or any implementation begins.
- This proposal does not close the separate clean-device restore, provider round-trip, process-death recovery or physical-device acceptance work.
