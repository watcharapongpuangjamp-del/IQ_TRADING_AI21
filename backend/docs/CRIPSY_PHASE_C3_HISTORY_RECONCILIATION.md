# Cripsy Practice History Reconciliation (C3.1-C3.4)

## Read-only discovery
The connector calls only the documented `Client.history(limit, offset, symbol)` method. The authenticated endpoint is:

`GET /api/v1/market/closed-position-history?limit=50&offset=0`

History payload fields are preserved verbatim. Schema profiling reports JSON field paths, observed types and heuristic candidates, but does not expose field values or declare the broker schema verified.

## Explicit mapping
No default field mapping is enabled. An operator-reviewed `HistoryFieldMapping` is required after inspecting a real Practice payload and broker documentation. Normalization is diagnostic only; completeness is not expiry verification.

## Reconciliation
Matching requires an exact mapped broker order ID and exact instrument. Duplicate and ambiguous IDs, instrument mismatches, expiry mismatches, and missing history records are surfaced. Every result remains `learning_eligible=False`.

## Safety
This feature is read-only. It does not place, cancel, sell or resubmit orders. It does not mark C3.0 expiry as VERIFIED, authorize LIVE, or enable model training. Practice connector guards remain in force.

## API contract tests

The API test suite covers missing Bearer authorization, rejection of non-Cripsy connectors, disconnected Practice sessions, invalid instrument formats, and successful read-only history forwarding with query parameters. These tests use a mocked connector and do not replace a real Practice-session payload validation.

The API contract tests additionally cover out-of-range pagination (422) and sanitized upstream failures (502); the latter asserts that private upstream exception text is not returned to the client.

## C3.6 structural history validation

`history_validation.py` checks normalized records for required identity/instrument fields, positive integer time/duration values, expiry-after-open ordering, settlement-not-before-expiry ordering, and consistency between timestamp delta and mapped expiry duration. It is a structural consistency gate only. It does not prove that broker fields have the asserted meanings or units, does not independently verify expiry, and always returns `learning_eligible=False`. Real Practice payload inspection and broker documentation remain required before configuring a production mapping.

## C3.7 evidence-backed mapping review gate

`history_mapping_review.py` accepts a proposed mapping only when every configured field path appears in the observed schema profile and has explicit reviewed evidence metadata: expected semantic, expected unit, non-empty source reference, reviewer, and approval. Order ID and instrument mappings are mandatory. Rejected reviews return issues and no usable mapping.

This is a governance/consistency gate, not cryptographic proof that a cited document is authentic or that the reviewer interpreted it correctly. The broker documentation and real Practice payload must still be inspected by an operator. No mapping is preconfigured, and learning remains disabled.

## C3.8 local mapping evidence store

The `history_mapping_evidence` table stores append-only review snapshots in the application's local SQL database: schema profile JSON, proposed mapping JSON, evidence metadata, reviewer, approval flag, source version, creation time, and a SHA-256 digest of the canonicalized review payload. Identical submissions are idempotent; changed review metadata creates a new snapshot. The repository exposes save/list operations only and does not expose update/delete methods.

This is an application-level append-only convention, not tamper-proof storage: a user with direct database write access can still alter rows. The digest supports change detection when recomputed against trusted copies; it is not a digital signature. No cloud storage or remote sync is introduced. Existing startup `Base.metadata.create_all` creates the new table for local SQLite databases.

## C3.9 local reconciliation audit

The `history_reconciliation_audits` table stores each reconciliation result locally with batch ID, local/broker order identifiers, status, identity/instrument/expiry match flags, reason, optional mapping evidence ID, creation time, and a SHA-256 digest. Identical result payloads are idempotent. A changed batch is recorded separately. The repository rejects any result with `learning_eligible=True`, regardless of caller input.

The repository provides batch-scoped reads with bounded limits. No broker order submission, cancellation, resubmission, or Learning activation is performed. This is an application-level audit log, not tamper-proof storage against direct database writers.

## C3.10 fail-closed Learning Data Gate

`history_learning_gate.py` evaluates structural validation, mapping review, evidence reference, exact reconciliation status, expiry match, independent broker-field semantic verification, and explicit dataset-admission approval. The two external approvals default to false. A passing decision only admits a record to a separately governed candidate dataset; `learning_eligible` remains false and the gate does not train, deploy, or promote models.

No broker history field semantics are considered independently verified merely because a schema path exists or a mapping reviewer approved it. Real Practice payloads and authoritative field documentation are still required before those approvals can truthfully be supplied.

## C3.11 Practice history capture

The explicit POST capture endpoint stores the raw `records` payload and schema profile in the local SQL database only. It accepts only responses marked `account_type=PRACTICE`, `history_supported=true`, and `read_only=true`. The raw records are canonicalized as JSON and SHA-256 hashed; identical payloads are idempotent. Payloads over 2 MiB are rejected. Capture metadata preserves query limit/offset/instrument, record count, profile, and unverified flags.

Authenticated endpoints:
- `POST /api/v1/market/closed-position-history/captures` — query and persist a Practice capture
- `GET /api/v1/market/closed-position-history/captures` — list capture metadata
- `GET /api/v1/market/closed-position-history/captures/{capture_id}` — retrieve the exact stored records and schema profile

This is local database persistence, not cloud storage. The original read-only history GET remains non-persistent. Raw broker payloads may contain account-related information; protect the local database and API token. Schema verification and expiry confirmation remain false until independently supported by authoritative broker documentation and observed Practice records.

Capture idempotency is scoped to the payload hash plus the exact request limit, offset, and instrument filter. The same raw payload returned for a different page/filter remains a distinct capture record; `payload_sha256` always represents the raw records JSON itself.

## C3.12 History Inspector and export

Capture inspection endpoint:
- `GET /api/v1/market/closed-position-history/captures/{capture_id}/inspect` — structural field paths, observed types, and heuristic candidate lists only. It does not assign broker semantics.

Export endpoint:
- `GET /api/v1/market/closed-position-history/captures/{capture_id}/export?format=json`
- `GET /api/v1/market/closed-position-history/captures/{capture_id}/export?format=csv`

JSON export preserves the original records and schema profile. CSV export uses observed top-level object keys and serializes nested objects/arrays as JSON cells; non-object records are placed in a `raw_record_json` column. Exports are authenticated and read-only. No data is normalized, edited, or sent to the broker.


## C3.13 — Automated Practice History Reconciliation Inspector

- Added `history_reconciliation_inspector.py` to consume a stored Practice capture and a selected local mapping-evidence snapshot.
- Mapping is accepted only when the snapshot is approved and the evidence-backed review gate confirms every mapped path against the capture's observed schema profile.
- Reconciliation considers only local orders explicitly marked `PRACTICE`; LIVE-mode orders are excluded.
- New authenticated endpoint: `POST /api/v1/market/closed-position-history/mapping-evidence` persists an explicitly reviewed mapping/evidence snapshot locally. It does not infer or approve field meanings.
- New authenticated endpoint: `POST /api/v1/market/closed-position-history/captures/{capture_id}/reconcile?evidence_id={evidence_id}`.
- Results are persisted to the local reconciliation audit repository. The endpoint does not update, settle, cancel, or resubmit orders and does not contact the broker.
- The report always returns `learning_eligible=false`. Structural validation and mapping review do not prove the broker's field semantics; evidence provenance still requires independent operator verification.
- If the mapping snapshot is missing, unapproved, malformed, or fails review, the run is blocked without producing reconciliation rows.
- Tests added for missing evidence, unapproved evidence, exact identity/instrument/expiry match, and exclusion of non-Practice orders.


## C3.14 — Evidence Integrity and Schema-Bound Review

- Mapping review now rejects conflicting semantic or unit attestations for the same mapped field. A valid approval cannot override a contradictory evidence row.
- Mixed approval records for one field are rejected; every attestation for a mapped path must be approved and complete.
- The reconciliation inspector now recomputes the mapping-evidence SHA-256 digest before use.
- The evidence snapshot's stored schema profile must exactly match the Practice capture's schema profile. A valid evidence package from a different capture schema is blocked.
- New tests cover contradictory semantics, mixed approval, evidence tampering, and cross-schema evidence reuse.
- This is an integrity and consistency control, not cryptographic proof of source authenticity: source references remain operator-provided and must be independently checked.


## C3.15 — Practice History Workflow Orchestrator

- Added `history_workflow_orchestrator.py` to expose a staged workflow report: Practice capture, evidence integrity, schema binding, mapping review, capture validation, order reconciliation, local audit persistence, and learning admission.
- New authenticated endpoint: `POST /api/v1/market/closed-position-history/captures/{capture_id}/workflow?evidence_id={evidence_id}`.
- The endpoint reads only stored Practice captures, approved mapping evidence, and local orders marked `PRACTICE`. It does not call the broker.
- Successful reconciliation results are persisted to the local audit table. Blocked workflows do not persist reconciliation rows and identify the blocking stage/reason.
- The response includes counts for records, identity matches, mismatches, and validation failures.
- The report explicitly keeps learning admission disabled and confirms no order mutation or model training.
- Added tests for completed, blocked mapping-review, and non-Practice workflows.


## C3.16 — End-to-End Workflow and Audit Hardening

- The workflow now distinguishes a clean completion (`COMPLETED_READ_ONLY`) from a completed run containing structurally invalid records (`COMPLETED_WITH_VALIDATION_ISSUES`).
- The capture-validation stage is marked `REVIEW_REQUIRED` whenever one or more normalized records fail validation; the run remains read-only and learning admission remains disabled.
- Repaired the history API test module so all capture/workflow tests remain inside the test class and the `unittest.main()` entrypoint is at the end of the module.
- Added authenticated API tests for workflow bearer-token enforcement, unknown capture handling, audit bearer-token enforcement, and empty audit lookup.
- Added authenticated read-only endpoint: `GET /api/v1/market/closed-position-history/workflows/{batch_id}/audit?limit=100` to retrieve persisted local audit rows.
- The workflow still persists audit rows only after the reconciliation inspector completes its structural/mapping checks. No broker mutation or model training is performed.
- GitHub combined status returned no CI status checks for the latest update. Runtime pytest/unittest execution remains outstanding.


## C3.17 — Capture Integrity, Stable Validation Binding, and Reconciliation Counters

- Recompute SHA-256 over the canonical captured raw payload before reconciliation. A modified payload is blocked as `BLOCKED_CAPTURE_INTEGRITY`.
- Require the approval flag stored in the evidence snapshot body to agree with the database approval column, in addition to verifying the evidence digest.
- Attach each validation result to its broker record by exact Broker Order ID rather than list position. This prevents appended local-order-not-in-history rows from shifting validation results onto the wrong broker record.
- Expand workflow counters to report unmatched broker records, duplicate/ambiguous matches, and local orders absent from the requested history page separately from field mismatches.
- Added tests for capture tampering, approval-state disagreement, validation-to-record association, and duplicate/missing-page summary counters.
- This remains local, read-only processing. It does not prove that broker field semantics are authentic; source references still require independent operator verification.
- Runtime tests and real Practice account capture have not yet been executed in this environment.


## C3.18 — Pagination Integrity Audit

- Added `audit_history_pages` to inspect locally captured Practice pages without calling the broker.
- Pages are ordered by requested offset and checked for consistent limit/instrument filter, contiguous offsets, stored record count, Practice account type, and raw-payload SHA-256 integrity.
- Broker Order IDs are extracted only through the explicitly reviewed mapping path from an approved, digest-verified mapping-evidence snapshot whose semantic review passes.
- Duplicate Broker Order IDs across pages are reported with each capture ID and record index.
- A short page confirms the terminal page. A final page containing exactly the requested limit is not assumed complete; the report requires another page or a short terminal page.
- Added authenticated endpoint: `POST /api/v1/market/closed-position-history/pagination-audit?evidence_id={evidence_id}`, body `{"capture_ids":["phc_..."]}`. It accepts 1–200 previously captured page IDs and performs local-only inspection.
- Report statuses: `PAGINATION_COMPLETE_READ_ONLY`, `PAGINATION_REVIEW_REQUIRED`, and explicit blocked states. Learning remains disabled and orders are never mutated.
- Tests added for contiguous pages, terminal-page confirmation, offset gaps, cross-page duplicates, payload tampering, inconsistent page filters, missing IDs, and API input/authentication.
- Important limitation: this is offset-based completeness checking. It does not establish that the broker's history endpoint provides a stable snapshot while new trades are closing; repeated pulls over a changing history window may still require a later reconciliation pass.
- Runtime test execution and a real Practice history capture remain outstanding.


## C3.19 — Incremental Practice History Synchronization

- Added local SQL model `PracticeHistorySyncStateModel`, scoped by Practice account and instrument filter. It stores page limit, recent Broker Order IDs, last verified capture/hash, and completion timestamp.
- Added `build_incremental_sync_plan` to produce bounded offsets and the known Broker Order ID set. The plan deliberately starts at offset zero on each run because newly closed trades can shift offset-based history.
- The strategy is an overlapping head scan: compare returned IDs with the saved known-ID set and stop early only when the caller's page-scanning process observes a page containing only known IDs. The current API returns a plan; it does not yet run the broker page loop.
- Added `GET /api/v1/market/closed-position-history/sync-plan` to retrieve the local scan plan without contacting the broker.
- Added `POST /api/v1/market/closed-position-history/sync-checkpoint?evidence_id={evidence_id}`. It advances the local checkpoint only when the submitted captures pass the pagination integrity audit and the mapping evidence digest, approval state, schema binding, and semantic mapping review all pass.
- Checkpoints merge and retain up to 5,000 recent Broker Order IDs. A failed or incomplete pagination audit does not advance the checkpoint.
- This is not a broker delta cursor: it uses overlap scanning because the documented history interface in this workstream is offset-based. Deep scans are still needed periodically to detect late-settled or older records.
- Added planner tests and authenticated API tests. Runtime execution, full test suite, and real Practice account verification remain outstanding.


### C3.20 — Bounded Incremental Sync Worker

- Added authenticated `POST /api/v1/market/closed-position-history/sync-run` with bounded `page_limit`, `max_pages`, optional instrument, and mandatory approved mapping evidence.
- The worker calls only the existing Cripsy read-only history method. Each response must explicitly identify Practice, read-only support, and the approved schema profile before being captured into local SQL.
- Pages are requested sequentially from offset zero. The worker continues until it receives a terminal short page or reaches the configured page cap. It does not stop merely because a page contains known IDs: a full page is not proof that the broker history has ended.
- Each page is stored as an immutable capture and audited together for offset continuity, payload digest, record count, missing/duplicate Broker Order IDs, and terminal-page confirmation.
- The checkpoint advances only when a terminal short page is observed and the full pagination audit returns `PAGINATION_COMPLETE_READ_ONLY`. Partial scans, interrupted connections, schema/mapping problems, and integrity issues retain captures for inspection but do not advance the checkpoint.
- The response reports new IDs relative to the previous checkpoint, page-level capture IDs, the audit report, and whether the checkpoint advanced.
- This endpoint is a bounded, request-triggered worker, not a continuously running background scheduler. It performs no order submission or mutation, no learning admission, and no cloud persistence. The broker history call is read-only and Practice-only.
- Automatic reconnect/retry and scheduled execution are not included yet. If the session disconnects or a page fails, the run returns an interrupted status and the next run restarts from offset zero, reusing idempotent local capture deduplication.
- API tests cover authentication, invalid instrument rejection before broker access, and refusal to run without approved mapping evidence. Runtime execution and real Practice account verification remain outstanding.


### C3.21 — Persistent Local Sync Queue and Background Worker

- Added `PracticeHistorySyncJobModel` in local SQL with job ID, approved evidence reference, instrument scope, page limits, attempt counters, state, result JSON, timestamps, and last error.
- Added authenticated `POST /api/v1/market/closed-position-history/sync-jobs` to enqueue a bounded job and `GET /api/v1/market/closed-position-history/sync-jobs/{job_id}` to inspect progress/result.
- A single application-lifespan worker polls the local queue and executes the existing bounded read-only sync workflow. Jobs are persisted before execution and survive application restarts.
- On startup, jobs left in `RUNNING` are returned to `QUEUED`; a resumed run starts from offset zero and uses existing immutable capture deduplication.
- Transient `SYNC_INTERRUPTED` outcomes and unexpected worker exceptions are retried up to three attempts. Non-transient review/integrity outcomes fail closed and are not retried automatically.
- Only one queued/running job per instrument filter is accepted to avoid concurrent offset scans for the same scope. Different instruments may be queued independently; the worker processes one job at a time.
- The worker is application-local and in-process, not a separate distributed scheduler. It runs while the API process is alive; a restart recovers queued/running jobs from SQL. No external queue, cloud database, or scheduler service is introduced.
- All work remains Practice-only, read-only, with no order mutation and learning admission disabled. Job status is not proof of successful real-account connectivity; actual Practice validation remains outstanding.
- Added API tests for authentication and missing-evidence rejection. Runtime tests, process-restart integration tests, and real Practice account verification remain outstanding.


### C3.22 — Queue Claim and Retry Backoff Hardening

- Added nullable `next_attempt_at` to the local sync-job model and an idempotent SQLite column migration for existing installations.
- Worker selection ignores queued jobs until their retry time is due. Transient interruptions and unexpected worker exceptions use bounded exponential backoff (5, 10, then up to 300 seconds), capped at three attempts.
- The conditional status update remains the atomic claim guard: only a worker that changes a row from QUEUED to RUNNING proceeds. Claim contention now yields briefly instead of spinning continuously.
- Removed the unconditional startup reset of every RUNNING row because it could steal work from another live API process.
- Enqueue conflict checks treat an all-instrument job as overlapping every instrument-specific job.
- Lease-based recovery of genuinely abandoned RUNNING jobs, worker heartbeat, multi-process integration verification, and Pause/Resume/Cancel remain outstanding. Runtime tests and Practice-session validation have not been run here.


### C3.23 — Lease-Based Queue Recovery and Worker Heartbeat

- Added local SQL lease ownership fields to each sync job: worker ID, lease expiry, and heartbeat timestamp. Existing SQLite databases receive idempotent column migrations.
- The worker claims either a due QUEUED job or a RUNNING job whose lease has expired. Claiming remains a conditional SQL update, so two workers cannot both acquire the same current lease.
- A worker renews its lease every 20 seconds with a 90-second expiry while the bounded history scan is executing. A process that terminates without cleanup eventually leaves an expired lease that another worker can reclaim.
- Terminal and retry transitions clear lease ownership. A worker only finalizes an exception path while it still owns the job.
- Recovery is lease-based, not immediate startup reset. A RUNNING job with a valid lease is left untouched.
- Important limitation: this lease protects queue ownership, but a process pause longer than the lease window or a long broker call that prevents heartbeat scheduling can still cause a duplicate read-only scan. Captures/checkpoints remain idempotent and read-only; multi-process stress tests and SQLite datetime behavior still require runtime verification.
- Enqueue overlap detection is still a read-then-insert operation and is not protected by a database uniqueness/locking primitive; concurrent enqueue requests may race. This is tracked for the next hardening pass.
- Runtime tests, migration tests against an existing database, multi-process recovery tests, and real Practice account validation have not been run in this environment.


### C3.24 — Atomic Enqueue Serialization

- Added a singleton local SQL mutex row for sync-job enqueue operations. The enqueue endpoint performs a write to this row before checking active scope conflicts and inserting a new job.
- On SQLite, the write transaction serializes concurrent enqueue attempts across API processes; the overlap check and job insert are committed in the same transaction.
- All-instrument jobs continue to conflict with every instrument-specific job, and instrument-specific jobs conflict with the same instrument or an all-instrument job.
- The lock row is initialized idempotently during SQLite schema migration. No remote queue or cloud persistence is introduced.
- Runtime concurrency tests and lock-contention behavior still require execution against the target SQLite deployment.
