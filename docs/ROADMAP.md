# Stillwater musician-first delivery roadmap

!!! warning "Historical (Stillwater)"
    This page is Stillwater's music-first plan from before Wave Pool was forked, kept for reference only.
    The features it plans (sheet music, scores, play-along, concerts, music labels) have been removed from
    Wave Pool, and the musician acceptance checklists it mentions are gone. It doesn't describe Wave Pool's
    direction: see the [product note](DESIGN.md).

**Status:** Proposed iteration assignments for owner review (December 1, 2026). This document does not declare any issue complete or any checkpoint approved.

Stillwater remains a general-purpose, offline-first peer file library, but **Android musician workflows are the immediate development priority**. Desktop peer/client support (#20) remains in the long-term backlog, not a prerequisite.

## Agent-facing iteration metadata

Every issue scheduled for one of the four checkpoints should carry **exactly one** `iteration:*` label:

- `iteration:1-music-stand` — score library, PDF reader, stylus annotations, pedals
- `iteration:2-concert-ready` — setlists, concert presentation, dependable recording
- `iteration:3-interactive-practice` — MusicXML playback and GUI editing
- `iteration:4-advanced-musician-tools` — AI conversion, score following, collaboration

These labels represent **planned checkpoint ownership, not feature completion or implementation order**. A dependency may be developed earlier, but its acceptance belongs to the labeled checkpoint. Cross-cutting epics can remain unlabeled; their actionable child issues should be labeled. Do not assign multiple checkpoint labels to a single issue without explicitly splitting it. Preserve existing priority/category labels.

**When picking up an issue:** check its `iteration:*` label, read this roadmap and `docs/DESIGN.md`, confirm dependencies, and include its checkpoint in the PR description. Never merge a whole checkpoint to `main` solely because automated tests pass.

## Checkpoints and proposed issue mapping

| Gate | Planned issues (initial, subject to review) | Human acceptance question |
| --- | --- | --- |
| **1 — Usable digital music stand** | #18, #23, #31, #52, #62, #63, #65, #68 | Can the musician independently import, find, mark up and turn pages of real scores on a tablet? |
| **2 — Concert-ready** | #22, #24–#30, #32, #33, #60, #64 | Would the musician trust it for rehearsal or a live performance, including offline use and recovery? |
| **3 — Interactive practice** | #48, #49, #72, #73 | Is MusicXML playback, looping and visual correction useful and understandable? |
| **4 — Advanced musician tools** | #50, #51, #56, #67, #71 | Do conversion and collaboration features solve real problems at acceptable reliability? |

**Not yet scheduled:** #20 desktop app (backlog); generic AI/model features and cross-cutting engineering work must be scoped as dependencies rather than silently bundled. Epics #55 and other parent issues may span checkpoints.

## Branch and release workflow

Use short-lived feature branches and a temporary `milestone/<checkpoint>` integration branch **when necessary**; do not introduce permanent `develop`/full Git Flow by default. Keep `main` stable. Produce a candidate installable APK for each checkpoint and record its exact commit/version. This branch policy is a proposal, not a CI change. Do not merge until owner approval.

### Engineering quality gate

- Relevant automated tests, lint, build and security/data-integrity checks must pass, with evidence.
- Hardware-only behavior (stylus, pedals, native audio, offline switching, phone/tablet layouts) must be tested on actual target devices.
- Explicitly disclose incomplete features, known defects and unverified claims.

### Musician usability gate

For each candidate, create `docs/testing/checkpoints/<checkpoint>.md` (or equivalent issue/PR attachment) using the acceptance template (Stillwater's `docs/testing/MUSICIAN_ACCEPTANCE.md`, since removed). Have the musician try realistic tasks **without coaching**. Capture observations, severity, pass/fail and a clear decision:

- **Accepted:** owner approves milestone after musician evaluation.
- **Needs changes:** create linked issues, fix and retest before merge.
- **Deferred:** explicitly remove or move noncritical features, recording why; do not silently treat failure as success.

The musician's feedback is a required usability input; the repository owner makes the final merge/release decision. A rejected individual feature need not block unrelated work if explicitly deferred.

## Reconciliation rules

Issues may already contain requirements or implementation that conflict with the central design. Do not rewrite or close them automatically. Before work, reconcile acceptance criteria with `docs/DESIGN.md`. Example: older "Performance Mode" wording in #24 should be reviewed against the chosen user-facing **Concert Mode** name. Checkpoint assignments are planning metadata and may change after review.

## Next review

Confirm scope and dependencies of each label; identify which features already exist, which need fixes, and which need new issues. Add a milestone candidate and acceptance file only when a testable bundle is assembled. No APK or usability testing is claimed by this document.
