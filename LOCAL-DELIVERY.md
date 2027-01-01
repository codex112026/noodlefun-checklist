# 本地开发交付（未完成版）

基准：2a201178ca81ffbce942b58ed89515a66720ecc2。未提交 GitHub。

本轮修改：服务端上传创建时重新检查发送者授权，拒绝待审批接收方（即使存在旧链接），网页取件不再绑定旧配对接收者；新增待审批目标上传回归测试。Android 与 Windows 服务端接收历史优先使用 receivedAt，旧记录回退创建时间；Android 接收错误提示去除旧配对措辞。

验证：go test -count=1 ./...、go test -race ./...、go vet ./...、go build 均成功。Android、Windows 未编译，未实机验收。

未完成或未核实：旧身份安全恢复、Windows 自动全局拖拽窗口（现有托盘手动入口）、完整客户端历史与 UI 验收、审批后台全流程测试、全部需求逐项审计。版本号保持原值。本包不是全部功能完成版本。

后续本地修改：设备身份查询、客户端重命名和后台设备管理使用持久化设备 ID，避免重命名重新派生 ID；新增 TestPersistedDeviceIDSurvivesRename。go test ./... 通过（4.555s）。尚未实现凭证轮换或恢复入口。此前对话提及的列宽与 Android 页码修改未在本轮核实。

## Offline identity migration checkpoint
Internal quiesced-server rotation helper and regression tests added. No public/admin recovery endpoint; concurrent live rotation is not supported. Go tests and vet passed.

## Offline recovery command checkpoint
Added `server recover-device DEVICE_ID --server-stopped`. Stop every server process using the data directory and back up state before running. The flag is an operator assertion, not an enforced cross-process lock. Capture stdout privately (new bearer token); never share it in logs. No client import UI yet. Exact ID lookup rejects names and ambiguous IDs. Go tests, vet and build passed. No Windows automatic drag changes in this checkpoint.

### Recovery credential import checkpoint
- Android and Windows settings accept a masked 64-hex administrator recovery credential only when no local credential is present. Validate against configured HTTPS server before saving; reject pending identities; reset local selected target and retain server-side links.
- Android API requests no longer follow redirects automatically. Windows recovery request rejects redirects.
- Server `go test ./...` passed (4.602s); `go vet ./...` passed. Client builds and device tests not run. Offline recovery still requires manual server shutdown; admin GUI and automatic Windows drag detection remain incomplete. HTTPS-only import is a deliberate security restriction.

## Data directory exclusive locking
Normal server startup and offline recovery now acquire the same nonblocking OS file lock before loading state. Linux deployment is supported; unsupported server OSes fail closed. All processes must use the upgraded binary and the same lock-capable filesystem. Never remove the lock file while running. Unit lock contention/release test and `go test ./...` (4.616s), `go vet ./...`, `go build` passed. Online admin recovery and Windows global drag detection remain incomplete; client builds not verified.

### Quick-drop target display checkpoint
- Windows quick-drop title now uses the last target reported by the main UI, updates on target changes and on reopening. No automatic global drag detection added.
- Server go test ./... (cached), go vet ./..., and go build passed. Rust compiler unavailable; Windows changes uncompiled.
- Target title is informational, not an authorization decision. No GitHub changes.

### Admin recovery guidance
Added per-device offline recovery command and safety guidance to admin device management. No online credential rotation endpoint. Go tests (4.595s), vet and build passed. Client builds not verified.

### History controls checkpoint
Re-audited actual source: Windows column widths and Android direct page jump were absent. Added per-history persistent width sliders and Android validated page jump. Go tests (4.615s), vet and build passed; client compilation unavailable. Global automatic drag and online recovery remain open.

### Android receive history isolation
Scoped completed history by configured server and credential hash; unscoped legacy history retained but hidden, not assigned to a new identity. In-flight records rejected when scope changes; retry caches reset between scopes. Existing files untouched. Go tests (4.576s), vet and build passed; Android compilation and runtime isolation not verified. Windows isolation and global drag, online recovery remain open.

## Stable Android receive history
Bound verified device ID and server to credential-scoped history; retained token-scoped task guard. Legacy history copied only if destination absent; no merge yet. Android compilation not verified.

### Android history merge checkpoint
- Merge completed receive records by transfer ID and latest timestamp; remove migrated source atomically.
- Bind hidden sent IDs to verified server/device identity; guard history responses against credential changes.
- Android compilation not performed.

### Windows sender scope checkpoint
- Sender records now carry an internal hashed canonical server + credential scope; snapshots, retry and status refresh are scoped. This is credential isolation, not stable-ID history inheritance or disk persistence.
- Local Rust timestamps are seconds; history display/filter now converts to milliseconds.
- Go test and vet passed. Rust test added but not executed (cargo unavailable). Receiver isolation, UI stale-response protection and stable-ID migration remain open. No GitHub changes.

### Windows receiver scope checkpoint
Receiver snapshots are filtered by configured server and credential; the single polling worker switches its active record scope and archives previous in-memory records. Partial downloads and stale-part cleanup are scoped by a hash. The poll uses a captured WAN/LAN configuration. No Rust compilation performed. Remaining: durable history, stable-ID migration, saved-but-unconfirmed retry preservation across identity changes, cancellation of in-flight old tasks, frontend async races.

### Windows receive history persistence checkpoint
- Completed receive records saved by credential scope to app data; loaded at startup. No raw token or download authorization stored. In-flight records excluded. Existing 30-record cap remains. Stable ID migration, sender persistence and Rust compilation remain pending.

### Windows sender persistence checkpoint
- Persist waiting/delivered/expired/removed sender records grouped by existing credential hash; reload on startup, restore next ID, disable retry for restored entries. No pickup codes, upload IDs, source paths or raw tokens serialized. Restored records lack server ID and therefore cannot refresh status yet.
- Remove 30-record truncation from sender and receiver. No retention quota yet.
- Go test ./... passed (4.568s), go vet ./... passed. Rust compiler unavailable; Windows changes uncompiled. Stable identity migration and durable clear remain outstanding.

### Windows history status continuation
- Persist server transfer ID in a disk-only flattened record, compatible with earlier snapshots without this field. Do not expose it through sender snapshots or persist upload credentials. Earlier records lacking the ID cannot be reconciled automatically.
- Use stable local record IDs for hidden sent history; migrate old timestamp-bearing keys when reading. Rust/TypeScript compilation and runtime behavior remain unverified.

### Windows local history deletion checkpoint
- Added Rust clear commands for current credential/server scope; completed records only, rollback on persistence failure. Receiver retains unconfirmed records. UI invokes these commands after confirmation. No payload or server history deletion.
- Existing legacy hidden markers retained. Stable device ID inheritance and concurrent identity/snapshot races remain unresolved. Windows compilation and runtime tests not executed (no Rust toolchain).
- Server go test ./... passed (4.606s), go vet ./... and go build ./cmd/server passed; these do not validate Windows changes.

### Windows history snapshot safety
- Use exclusive, uniquely named temporary snapshots; clean up temporary files after serialization or replacement failures. Added a replacement/failure regression test. Rust toolchain unavailable; test not executed. Stable identity migration remains pending.

## Online recovery checkpoint
- Added exclusive HTTP recovery gate, admin password reauthentication, CSRF, HTTPS check and one-time credential display. Busy requests and active uploads reject recovery. Existing reverse proxy HTTPS header trust requires trusted deployment.
- go test ./... passed (4.700s); race run timed out, not verified.
- Windows/Android not built.

### Recovery target checkpoint
- Android and Windows remember the last selected target when clearing an identified device credential, and attempt restoration only for matching server and stable device ID with a fresh linked directory entry.
- Single most recent recovery target snapshot; cold-start invalid credentials without a known identity cannot reconstruct a target. Client builds and concurrency behavior remain unverified.
- Server `go test ./...` passed (4.782s), `go vet ./...` passed. No GitHub changes.

### 2026-12-21 — safer administrator device revocation
- Reject unknown or ambiguous stable device IDs rather than deleting an arbitrary device.
- Clone affected state before revocation; roll back on persistence failure and do not remove payloads on failure. Remove legacy pairing codes owned by revoked device.
- Added TestAdminRevokeAmbiguousIdentity. go test ./... passed (4.610s), go vet ./... and server build passed. Client builds not run. Windows stable history inheritance, task cancellation and automatic drag detection remain incomplete.

## Windows history inheritance checkpoint
Native HTTPS identity verification binds stable device hashes to credential-scoped history. Copies completed/server-backed records without retry authorization. Limitations: old scope retained, migration not atomic across both files, in-flight old tasks not cancelled, no Windows compilation available.

## Windows experimental drag detection
- Added opt-in tray checkbox and native mouse/foreground-window heuristic; actual file transfer still requires a native file drop. Auto-opened window hides after mouse release. May trigger on selection or window movement; not true OLE drag detection. Windows build and behavior unverified. Default off, preference not persisted.

## Auto-drop preference checkpoint
- Persist experimental auto-drop opt-in in app data using history::write_json; restore on startup; revert menu on write failure. Windows build not executed.

### Windows sender identity cancellation checkpoint
- Added cooperative identity checks before upload session creation, chunks, resume queries and finalization; identity epoch changes on credential save or server switch. Cancelled records cannot be retried.
- Retry admission now checks and changes status under one mutex, preventing simultaneous retry admission.
- Existing in-flight HTTP calls cannot be interrupted; receiver cancellation and atomic history migration remain unfinished. Rust compilation not available in this environment. Server `go test ./...` passed (4.577s).

### Receiver cancellation checkpoint
Windows receiver now checks the identity epoch, configured server and current credential before polling, processing inbox items, downloading chunks, final rename and completion requests. Partial files remain scoped to the old credential. Added cancelled-poll unit test (not run: Rust/Cargo unavailable). Blocking HTTP requests and filesystem operations already underway are not atomically cancelled; saved-but-unconfirmed records may need reconciliation. Server go test ./... passed (4.579s). No GitHub changes.

## Receive confirmation recovery
- Recover saved paths from scoped persisted history; verify size and SHA-256 before retrying confirmation. Missing or changed files are downloaded again. Check identity after confirmation response. Added Rust regression test; not run (Cargo unavailable).
- Remaining: atomic identity/file commit, crash gap before history persistence, Windows build and real-device validation.

### Local checkpoint: identity commit guard
- Serialize native credential updates and receiver configuration with the final local receive-file rename and history update. Invalidate task epochs before and after credential writes. Network calls and UI callbacks remain outside the guard.
- Server `go test -count=1 ./...`: passed (4.600s). Rust/Cargo unavailable; Windows compilation and concurrency tests not run. Android compilation not run.
- Remaining: crash consistency between rename and history persistence, in-flight HTTP cancellation, full Windows/Android verification. This is not a release.

### 2026-12-21 — Receive pre-commit journal
- Persist a `committing` receive record before renaming the verified partial payload. On restart, recover a renamed payload only when the partial is absent and size/SHA-256 match.
- Refuse final rename if history persistence fails; retain partial for retry. A crash before rename can leave an empty reserved filename; this is not a full filesystem transaction.
- Server `go test ./...` passed (4.572s). Rust/Cargo unavailable; Windows compilation and crash-injection tests remain pending.

## 2026-12-21 — Receive no-replace checkpoint
- Journal destination before publishing; Windows MoveFileW refuses existing destinations, no empty placeholder. Preserve partial on publication failure. Recovery checks verified destination even when partial remains.
- Added collision regression test; Rust/Cargo unavailable, test not executed. Server go test ./... passed (4.633s). Windows filesystem behavior and Android build remain unverified.

## 2026-12-21 — History identity recheck
- Windows sender inheritance deduplicates by nonempty server transfer ID only, including copies staged in the same migration. Legacy records without IDs remain under their original owner rather than being ambiguously merged.
- Native history binding checks the configured server before network verification and rechecks server/token under IDENTITY_COMMIT before migration. Network verification remains outside that guard.
- Server `go test -count=1 ./...` passed (4.599s). Rust/Cargo unavailable; Windows and Android compilation not performed. Cross-file migration is still not atomic.

## 2026-12-21 — Receive status UI consistency
- Windows history recognizes the native `committing` state and does not describe it as a completed save. Status filters and summaries show Chinese labels while preserving raw filter values. Active committing details default open.
- Server `go test -count=1 ./...` passed (4.638s). Windows/Android compilation not run. This is a local checkpoint, not a release.

## 2026-12-21 — Android history navigation
- Local baseline: lotus-homedrop-status-ui-checkpoint.zip. Chinese status labels preserve raw filter values; compact rows show status; pagination and jump controls precede records; empty results are explicit and page is clamped after record changes.
- Server `go test -count=1 ./...` passed (4.614s); unrelated to Android UI correctness. Android and Windows builds not run. No GitHub changes; not a release.

### Historical duplicate device administration
- Admin device overview counts duplicate devices, sorts them first, and displays platform and registration time (unknown for legacy records without metadata).
- No automatic deletion or identity merging. Existing rename/revoke authorization remains unchanged.
- Added TestAdminHistoricalDuplicateDevices. `go test ./...` passed (4.552s). Client builds not run.

### Experimental drag detection refinement
- Use cursor hit-test and root window classes instead of foreground window alone; restrict starts to Explorer/desktop list surfaces. Recheck button and preference on UI dispatch; generation guard prevents delayed hide from overriding a subsequent manual show during the delay.
- Still heuristic: selection rectangles may trigger and some Explorer versions may not match. Default remains off. Windows build and real-device validation not performed (Cargo unavailable).
- Server go test ./... passed (4.617s); unrelated to Windows correctness. No GitHub changes.

### History clear identity guard
- Serialize both native history-clear commands with credential/server changes and history inheritance using IDENTITY_COMMIT; reject empty credentials before mutation. This prevents a stale clear command from passing validation and clearing another server's receive history after configuration changes.
- Server go test -count=1 ./... passed (4.611s), go vet ./... passed; neither validates the Rust changes. Windows and Android builds remain unverified. Cross-file inheritance atomicity remains open. No GitHub changes.

### History persistence failure visibility
- Baseline: history-clear-guard checkpoint. Receiver persistence now fails closed when storage was not initialized, preventing identity mapping from advancing after a falsely successful receive-history migration. Windows startup and credential recovery report incomplete HTTPS history binding instead of silently swallowing the error.
- Server go test -count=1 ./... passed (4.586s); go vet ./... exited successfully. Windows/Android compilation not performed. Cross-file migration atomicity remains open. No GitHub changes.

### History migration retry guard
- Baseline: history-failure checkpoint. Persist an owner-specific pending marker before copying histories; remove only after both copies and identity mapping save succeed. Block local history clear for that owner while marker exists. Rebinding retries idempotent copies. This is not a cross-file atomic transaction; a further credential rotation before retry may leave an old marker.
- Server go test -count=1 ./... passed (4.632s). Rust/Cargo unavailable; client builds and marker failure tests not run. No GitHub changes.

### Interrupted history migration across repeated credential rotation
- Scan pending owner markers scoped to the verified server/stable device hash, merge their eligible histories together with the mapped owner, deduplicate using existing transfer-ID rules, and retire older markers only after both histories and mapping are saved. Current marker remains until cleanup finishes.
- Added Rust unit test for marker identity scoping. Rust/Cargo unavailable; test and client builds not run. This remains a retryable migration, not an atomic multi-file transaction. Malformed marker files fail closed and may require repair.
- Server go test -count=1 ./... passed (4.609s); go vet ./... passed. No GitHub changes.

### History marker validation and compile audit
- Fixed unresolved `io::ErrorKind` reference in history.rs; validate stable marker hashes and mapped owner hashes before migration. Malformed markers fail closed without deleting history. Extended marker unit test for invalid content.
- Server `go test -count=1 ./...` passed (4.585s); `go vet ./...` passed. Cargo unavailable, Rust tests and both client builds not run. No GitHub changes. Cross-file transaction remains open.

### Pending marker identity conflict guard
- Refuse to overwrite or retire a current-owner migration marker associated with a different stable identity, even when no migration sources are found. Added assertions to the existing Rust marker test.
- Server `go test -count=1 ./...` passed (4.581s); `go vet ./...` passed. Rust and Android builds not run. No GitHub changes. This is not a release or a cross-file atomic transaction.

### Local candidate version alignment
- Bumped local fallback client versions to 0.4.6-alpha (Android code 12) and Server to 0.5.3-alpha. Updated CHANGELOG and PROJECT-STATUS; no release or GitHub changes.
- After version changes: go test -count=1 ./... passed (4.581s), go vet ./... and go build ./cmd/server passed. Client builds not run; Rust/Cargo and Gradle unavailable. No new functional fix in this checkpoint.

### Identity mapping uniqueness guard
- Based on the existing next-verified working tree. Validate the entire stable identity mapping before inheritance: reject malformed keys, duplicate credential owners and a current owner already assigned to a different stable identity. Added a Rust regression test. Fail closed; no automatic deletion or repair of conflicting mappings.
- Server `go test -count=1 ./...` passed (4.628s), `go vet ./...` and `go build ./cmd/server` passed. Rust/Cargo and Gradle unavailable; client builds and new Rust test not executed. Cross-file atomicity remains open. No GitHub changes.

### Pending source ownership guard
- Validate every interrupted migration source against the existing identity map before copying any history. Reject conflicting ownership rather than deleting records.
- Server go test -count=1 ./... passed (4.651s); go vet ./... passed. Cargo unavailable; Windows code not compiled. Cross-file atomicity remains open. No GitHub changes.

### File history pagination review
- Windows: separate page jump draft from current page, validate before applying, clamp stored page after list shrinks; classify extensionless filenames and dotfiles as other. Android: align dotfile classification and default expanded state for committing receives.
- Server race tests passed (5.747s), vet and build passed. Windows TSX transpile syntax check passed; not a full typecheck/build. Offline npm install failed ENOTCACHED for @tauri-apps/api. Rust/Cargo and Gradle unavailable. No GitHub changes.

### Compact history UI review
- Windows: move pagination above records, scope compact input/select styling to history toolbars, remove outer shell margins and add narrow-window navigation wrapping. Both clients: correct presence explanation from 90 to 55 seconds to match server presence.go.
- TSX transpile diagnostics: 0. Server go test -count=1 ./... passed (4.624s); go vet passed. No visual/device acceptance or full client build. No GitHub changes. Cross-file history transaction remains open.

### Recent history expansion review
- Both clients default active/error and records dated within five minutes to expanded on first rendering; older records default collapsed. Windows tracks manual toggles in component state; Android keys received and server history rows by stable transfer ID rather than changing record contents. Expansion is not persisted across page unmounts. Five-minute window is a UI heuristic, not a persisted unread flag.
- TSX transpile diagnostics: 0. Server go test -count=1 ./... passed (4.599s); go vet passed. Client full builds and real-device UI acceptance remain unverified. No GitHub changes.

### Admin session lifecycle closure
- Successful login revokes the previous valid session presented by the same browser before issuing a fresh 30-day cookie. Other browsers are unaffected. Expiration is exclusive at the expiry second. Added HTTP lifecycle regression coverage for cookie flags, renewal, restart, logout, expiration and password change.
- Server go test -count=1 ./... passed (4.632s), go vet and go build passed. Client source unchanged; client builds remain unverified. Revocation marker cleanup and cross-file history transaction remain open. No GitHub changes.

## 2026-12-21 — Admin revocation retention
- Periodic and manual cleanup removes regular, correctly named revocation markers older than 31 days by mtime; unknown entries retained. Assumes reliable server clock and filesystem timestamps.
- Added retention regression test. Go test (4.581s), vet and server build passed. Client builds not run.

## 2026-12-21 — Historical duplicate resolution regression
- Added HTTP regression coverage for admin rename CSRF, normalized duplicate rejection, persistence failure rollback, successful resolution and persisted identity/link preservation after reload.
- Targeted test passed; full server race suite passed (5.739s). Combined vet/build command timed out after race suite; no fresh vet/build success claimed. Client builds not run. No production code or GitHub changes.

## Local validation runner and marker file protection
- Reject non-regular pending history markers (including symlinks) rather than skipping them or reading their target. Added directory-marker regression assertions; Rust tests not run. This is not a cross-file atomic transaction.
- Added `python tools/validate_local.py server|windows|android|all` (choose one argument). Windows requires native Windows, Node/npm, Rust and Tauri prerequisites; Android requires Gradle, JDK and Android SDK. Dependency installation may need network. Runner reports blocked/failed checks and exits nonzero; Windows/Android branches not executed here.
- Actual runner `all`: Go tests 4.633s, race 5.755s, vet and build passed; Windows blocked by host OS, Android blocked by missing Gradle. No GitHub changes.

## 2026-12-21 — Local closure candidate
- Windows drag watcher: require a fresh press, cancel on Escape or disabled preference, avoid rearming until release. Still heuristic and uncompiled.
- Reject non-regular identity map and dangling pending-marker symlinks. Cross-file atomicity remains open.
- Both history UIs reset obsolete status filters when the status disappears. This intentionally clears a stale filter rather than retaining an empty result.
- Added docs/LOCAL-ACCEPTANCE.md. Local validation: Go tests 4.642s, race cached pass, vet/build pass; TSX transpile zero diagnostics; Windows native and Android blocked. No GitHub changes.

## Five-task follow-up
- F34: persist pending guard even for mapping-only writes; still not a cross-file atomic transaction.
- W18/W19: ignore mouse held at startup; nonblocking delayed hide with generation guard. Still heuristic, native testing required.
- P1/P2: preserve selected status filter when live records disappear, showing empty results rather than silently broadening the filter.
- Server validation: tests 4.589s, race 5.721s, vet and build passed. Client builds not run.

## 2026-12-21 — Five-task source delivery candidate
- F34: serialize native history snapshot reads with identity migration; existing durable markers and idempotent copying retained. Not a cross-file atomic transaction.
- W18/W19: reject stale queued drag callbacks using press and window generations; associate automatic hide with the automatic show generation. Explorer mouse heuristic remains experimental and disabled by default.
- P1/P2: Android receive history split into local/server tabs (local default); Windows card grid can shrink below 210px.
- Server: go test -count=1 ./... passed (4.611s), go vet ./... and go build ./cmd/server passed. Windows/Android compilation and real-device validation not performed.
- Local source delivery candidate, not a verified release; GitHub unchanged.

## F34 / W18 / W19专项优化
- F34: persist source-owner markers before copying and retire them only after mapping save. Existing JSON recovery remains; no SQLite migration or cross-file atomicity claim.
- W18: use Windows system drag metrics with a 16px minimum and 120ms hold threshold; still heuristic, default off.
- W19: invalidate delayed hide generation after successful native drop event dispatch; dispatch is not delivery confirmation.
- Server go test -count=1 ./... passed (4.577s); go vet passed. Windows Rust and Android not compiled.

### F34 SQLite foundation (not active)
Added bundled rusqlite and a standalone transactional snapshot store with read-only legacy import and compare-and-swap replacement. Live sender/receiver and identity binding remain on JSON. Rust compilation and integration tests not run; F34 remains incomplete.

### F34 snapshot API checkpoint
Added typed serialization entry points for independent SQLite snapshot reads/writes and a Rust test covering import, stale transaction rejection, rollback and preservation of legacy JSON. Live activation deliberately remains disabled until sender/receiver and identity migration can be switched together. Cargo unavailable; Rust tests not run. No other modules changed.

## F34 — SQLite live integration (2026-12-21)

Windows sender and receiver now load and persist SQLite snapshots. Identity binding stages both histories under nested locks and commits both snapshots plus identity mapping in one SQLite transaction. Returned errors restore staged memory; legacy JSON remains untouched. Existing migration markers remain until successful commit. Added sender/receiver rollback tests.

Validation: server go test ./... passed (4.603s). Rust/Cargo unavailable; new dependency, Windows build, rollback tests and upgrade/real-device acceptance are NOT verified. Do not downgrade to JSON-only clients without a separate export/migration plan: legacy JSON is no longer current. This is a source candidate, not a release.


## 2026-12-21 — Windows build hotfix
- Fixed both E0308 errors in main.rs by borrowing quick_drop_title() for Tauri set_title(&str), as reported in Actions logs 137506896077.
- Local ZIP baseline SHA-256: 01fc0bf09e70b073bfa687ec5702527134cb472eb8b094d63535df01bd6134c2
- No version, workflow, Server, Android or SQLite changes. Windows rebuild and runtime tests pending.
