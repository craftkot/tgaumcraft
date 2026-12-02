# Closure lane checkpoint — 2026-12-02

## Scope and refs

- Repository: `craftkot/tgaumcraft`.
- Fresh `main` HEAD: `a4280834adc5a20b6951098af937d30ca4aeca56`.
- Working branch before this checkpoint: `feature/closure-near-complete` at `2a6da6f037330a5da5ac5225c8843986024788a3`.
- PR [#4](https://github.com/craftkot/tgaumcraft/pull/4): OPEN / DRAFT / UNMERGED; 413 changed files, 51,267 additions, 198 deletions; compare against main reports 2,494 commits ahead and 0 behind. This aggregate is not safe to merge as a single unit. No merge or force-push.
- Re-read `AGENTS.md`, `ROADMAP_RU.md`, `analysis/PARALLEL_WORKFLOW_RU.md`, the fixed `analysis/PROGRESS_AUDIT_2026_10_16.md`, and the closure lane journal. The user explicitly assigned this chat to `feature/closure-near-complete`; no other lane was modified.

## Exact-SHA validation on `2a6da6f037330a5da5ac5225c8843986024788a3`

- Push Full Port CI [#46891589280](https://github.com/craftkot/tgaumcraft/actions/runs/46891589280): **SUCCESS**. Core parity: 10,054 assertions. BETA26 asset verification passed, including the newly restored animated phial overlay/model chain. NeoForge build: `BUILD SUCCESSFUL in 55s`. Dedicated server reached `Done (6.058s)`. JAR artifact: [#15609153192](https://github.com/craftkot/tgaumcraft/actions/runs/46891589280/artifacts/15609153192).
- PR Full Port CI [#46891599911](https://github.com/craftkot/tgaumcraft/actions/runs/46891599911): **SUCCESS** on the same SHA.
- Aura / Crystal GameTests [#46891600304](https://github.com/craftkot/tgaumcraft/actions/runs/46891600304): **SUCCESS**. Both write and cold-restart read phases completed; logs include persisted aura restore, resumed crystal-worldgen queue without force-loading, crystal support variants, Flux Rift event transaction and Wisp/Salis checks.
- Label art real-client smoke [#46891600358](https://github.com/craftkot/tgaumcraft/actions/runs/46891600358): **SUCCESS**. Real inventory screenshots showed distinct blank/Aer/Ignis label pixels; aspect tint checks passed. Artifact: [#15609143921](https://github.com/craftkot/tgaumcraft/actions/runs/46891600358/artifacts/15609143921).
- Wisp zap real-client smoke [#46891600265](https://github.com/craftkot/tgaumcraft/actions/runs/46891600265): **SUCCESS**. Actual client received the server payload, observed ages 1/2/3, saw transient bolt components and verified zero visible components after expiry. Artifact: [#15607969999](https://github.com/craftkot/tgaumcraft/actions/runs/46891600265/artifacts/15607969999).
- Salis queue unload JVM regression [#46891600081](https://github.com/craftkot/tgaumcraft/actions/runs/46891600081): **SUCCESS**.

## Still pending — do not infer success

- Jar liquid / metal / aspect-label renderer workflow [#46891600019](https://github.com/craftkot/tgaumcraft/actions/runs/46891600019) remains **QUEUED** at the last poll. Its real-client job has not started. In particular, the restored BETA26 32-frame `phial_overlay.png` is source-verified and model-linked, but the new real-client pixel-difference acceptance has **not** yet passed.
- Pedestal rotation [#46891599977](https://github.com/craftkot/tgaumcraft/actions/runs/46891599977), Flux Rift ambient sound [#46891600264](https://github.com/craftkot/tgaumcraft/actions/runs/46891600264), and two-client Salis routing [#46891599965](https://github.com/craftkot/tgaumcraft/actions/runs/46891599965) were still **IN PROGRESS** at the last poll. Other M16 workflows remained queued.
- The phial smoke must prove the real `PhialItem.useOn` interaction, authoritative jar debit 25→15 Aer, and visible overlay animation between two inventory screenshots. A green source verifier or server build is not sufficient.

## Change and score

- No production Java or resource files were changed in this validation checkpoint; the previous branch commits already restored the exact BETA26 phial overlay and added the real-client assertion.
- This file is an append-only supplemental checkpoint. The existing `analysis/lanes/closure-near-complete.md` is a very large historical journal; it was not rewritten to avoid replacing or truncating its accumulated evidence.
- Fixed rubric remains **59/100** (FIRSTSTEPS 9/10, theory 9/12, aura/world/crystals 5/9, alchemy 6/12, infusion 5/11, graphics/sound/localization 4/6). No point awarded; M16 and M08 remain open.

## Next action

1. Poll [#46891600019](https://github.com/craftkot/tgaumcraft/actions/runs/46891600019).
2. If the real-client stage starts, inspect its logs and screenshots; require jar debit and nonzero phial-slot animation pixel difference.
3. If it fails, classify the failure precisely (dependency/runner, test harness, or actual game behaviour) before editing code. Do not lower the acceptance threshold.
4. Continue the remaining M16 client matrix. Keep the missing M07 `pageturn` event and alchemy-owned phial/Alembic interaction out of this lane until the corresponding lane is coordinated.
