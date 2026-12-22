# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/2.0.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

A version is MAJOR.MINOR. The jar adds the TeamCity build number as PATCH, for example `0.8.33`.
Versions 0.1 to 0.8 were assigned afterwards, in December 2026, from the git history. Their jars
were all published as `0.1.<build>`:

| Version | Starts at | Jars of `main` |
|---|---|---|
| 0.8 | #94, 2026-12-16 | `0.1.32` |
| 0.7 | #35, 2026-12-14 | `0.1.29` |
| 0.6 | #31, 2026-12-01 | `0.1.23`, `0.1.25` |
| 0.5 | #26, 2026-11-19 | not kept by TeamCity |
| 0.4 | #23, 2026-08-11 | not kept by TeamCity |
| 0.3 | #18, 2026-05-15 | not kept by TeamCity |
| 0.2 | #16, 2026-01-09 | not kept by TeamCity |
| 0.1 | first commit, 2025-12-09 | not kept by TeamCity |

## [Unreleased]

### Added

- A daily GitHub Action opens a Pull Request that pins the QFARM skill to the latest successful
  TeamCity build of `main`, after a smoke test. The Pull Request says whether the jar's content
  differs from the pinned jar, so the reviewer knows if the skill's text needs a check ([#95]).
- `CHANGELOG.md`, git tags `v0.1` to `v0.8`, and a `changelog` skill that tells coding agents how
  to log changes and when to tag a version.
- `search --cheap-phase scan` ranks the candidate attributes with an exact scan of boxes instead of
  a cheap evolution. On Friedman #1 it picks an informative attribute much more often from depth 3
  on, and it takes less time per candidate. The default stays `evolution`. `--scan-parent-rules`,
  `--scan-max-boxes`, `--scan-window-sizes`, `--scan-grid-rows-per-cell`, `--scan-grid-max-bins`
  and `--scan-seeds` set the scan.
- `tree.jsonl` is schema 12. It reports how the cheap phase ranked each node (`cheap`), the
  cheap-phase settings (`cheap_scan`) and the count and time of the scans (`cheap_scans`).

### Changed

- `build.gradle.kts` sets version 0.8, so the jars of `main` are named `0.8.<build>` from now on.
- `build.gradle.kts` sets version 0.9, for `--cheap-phase scan`.
- The QFARM skill pins `0.1.32` ([#96]).

## [0.8] - 2026-12-16

### Added

- `search --out` and `validate --out` choose the folder of the run folder ([#47]).
- `validate --rhs-from recompute` applies the search's target request, such as `MAX` or a
  percentile, to the validation data. `validate --support-from scale` scales the support limits to
  the size of the validation data ([#39], [#89]).
- `validate` writes each node's verdict, `status` and `dist`, to `final_rules_table.csv` and to a
  new `tree.jsonl` ([#45], [#90]).
- `validate --skip-failed-children` skips the nodes whose parent already failed ([#93]).
- `search --dedupe-cheap` removes copies of a rule from the fronts of cheap evolutions too. It is
  on by default ([#66]).
- `analyze --row-float` and `analyze --row-max` limit the memory of row clustering ([#86]).
- `check` warns about columns that look like identifiers, about a class with fewer than 20 rows,
  and about each column that QFARM drops, with the first bad value ([#42], [#49], [#64]).
- `tree.jsonl` reports `qfarm_version`, `qfarm_commit` and `qfarm_dirty` of the running jar
  ([#72]).

### Changed

- **Breaking:** `tree.jsonl` is schema 11. The area columns `delta_area` and `total_area` are gone
  from all outputs, and a node's `auc` is the AUC of its `--roc-score` score at every depth. The
  tested depth-1 AUC moved to `test_auc` ([#54], [#55], [#57], [#58]).
- **Breaking:** an RHS range that selects no row or every row, a missing predictor value, and a bad
  option value stop `search` with a message and exit code 1. Before, `search` printed a stack
  trace, or did not exit at all ([#50], [#62], [#65], [#73]).
- No rule is replaced for its age any more. Before, the evolution library replaced every rule
  older than 70 generations with a random one ([#67]).
- Numbers always use a dot as the decimal mark, whatever the system language ([#71]).
- `representative_rules_table.tsv` writes empty cells instead of `null`, and adds the depth-1 test
  ([#70]).
- Plot pages are written without the iframe wrapper and without the Pareto shading, so they are
  about 40% smaller ([#83]).
- `search` is faster, and `analyze` and `check` are faster and use less memory. The results do
  not change ([#74], [#75], [#76], [#77], [#78], [#79], [#80], [#82], [#84], [#85], [#87],
  [#92]).
- The QFARM skill pins `0.1.31` and describes the new options and checks.

### Fixed

- Columns whose names differ only in removed characters no longer share node keys and plot files
  ([#61]).
- `full_tree.svg` uses `--alpha-threshold` to mark significant nodes, instead of a fixed 0.05
  ([#56]).
- With `--roc-comp cp` or `m`, `tree.jsonl` reports the fit that scores the rows ([#69]).
- A DeLong variance that is not positive gives p = 1 instead of NaN ([#63]).
- `validate` and `analyze` say "nothing to validate" or "nothing to analyze" for a search without
  rules, instead of printing a stack trace ([#43]).

## [0.7] - 2026-12-14

### Added

- Online epochs: every evolution can run further epochs, so one node can cover several regions of
  positives, for example both ends of a U-shaped attribute. New options `--max-epochs` and
  `--max-epochs-cheap` ([#35]).
- Fitted row scores: rules get non-negative weights from a logistic fit, and a row's score is the
  sum of the weights of the rules that cover it. New options `--roc-score`, `--fit-ridge`,
  `--level1-score` and `--cheap-score` ([#35]).
- `search --dedupe` reduces rules that select the same rows to one ([#35]).
- `--svg-max-nodes` limits the trees for which QFARM draws `full_tree.svg` ([#35]).
- The QFARM skill, a Claude Code plugin that downloads a pinned jar and explains how to run it and
  read the results ([#33]).

### Changed

- **Breaking:** with the same settings, `search` gives different trees than 0.6, because of the
  epochs and the fitted scores ([#35]).
- **Breaking:** the default of `--roc-comp` changes from `cp` to `c`, and the default of
  `--max-width` from 0.8 to 1.0 ([#35]).
- **Breaking:** `analyze` names its options, files and columns `row` instead of `donor`. The old
  option names still work, the old file and column names do not ([#35]).
- **Breaking:** `tree.jsonl` is schema 10: each rule has `epoch` and `weight`, and each node has
  `final_front` ([#35]).
- `validate --seed` defaults to the seed of the original run instead of 42 ([#35]).
- Coverage bars are coloured by the epoch that covers them ([#35]).

### Fixed

- A missing Graphviz no longer stops `search` and `validate` before the result files are written.
  QFARM draws `full_tree.svg` last and skips it with a warning ([#32]).
- The jar starts on a Java runtime (JRE) without the full JDK.

## [0.6] - 2026-12-01

### Added

- A stop criterion after Rudenko and Schoenauer (2004) ends an evolution once its front is stable.
  New options `--stop-window`, `--stop-std-limit`, `--stop-std-per-pop` and `--stop-std-fixed`
  ([#31]).

### Changed

- Evolutions usually end before the generation cap, so searches are faster ([#31]).

### Fixed

- The attributes of a node keep the order in which they were added, in `search` and in `validate`
  ([#24]).
- Coverage bars are computed from the rules' intervals, so they are right also for attributes with
  many equal values ([#27]).

## [0.5] - 2026-11-19

### Added

- The `analyze` command reads a finished run and computes per-row node scores, the agreement
  between nodes and clusterings of rows and nodes ([#26]).
- `tree.jsonl` holds the rule tree and every rule of every node's front, at full precision
  ([#26]).

### Changed

- `validation_summary.txt` shows the nodes as a tree ([#25]).

## [0.4] - 2026-08-11

### Added

- The `check` command inspects a dataset and the target range before a search, and reports
  `READY`, `WARNING` or `ERROR` ([#20]).
- `--seed` sets the seed of the random number generators ([#21]).
- Depth-1 nodes are tested against a random-AUC baseline of `--rand-auc-cols` random columns.
- `--roc-comp` chooses which rules score a child when it is compared with its parent: `c`, `cp`
  or `m`.
- `--max-width` limits the width of an interval.
- `search` and `validate` print their progress and the time left.

### Changed

- **Breaking:** `validate` compares the new intervals with the original ones by a smoothed
  Spearman distance, with the limit `--spearman-threshold`, instead of a KS test.
- Support counting uses a kd tree, which makes `search` faster.
- `final_rules_summary.txt` shows the nodes as a tree.

## [0.3] - 2026-05-15

### Added

- The `validate` command re-tests the rule tree of a run on another dataset ([#18]).
- Each node gets a ROC curve and an AUC, and a child is tested against its parent with DeLong's
  test ([#18]).
- New result files: `final_rules_summary.txt`, `final_rules_table.csv`,
  `representative_rules.txt`, `log.jsonl` and one plot per node in `front_plots/` ([#18]).
- The loader handles missing values, and drops rows with a missing target ([#18]).

### Changed

- **Breaking:** QFARM has the commands `search` and `validate`. The former single command is
  `search` now ([#18]).

### Fixed

- ROC curves handle ties in the scores ([#18]).
- QFARM creates its output folders itself. Before, a missing folder stopped the run with
  `Cannot run program "dot"` ([#17]).

## [0.2] - 2026-01-09

### Added

- The tree picture shows a small schematic of each node's Pareto front ([#16]).

### Changed

- The area improvement of first-level attributes is normalized ([#8]).
- Rules outside the support limits are ignored ([#16]).

### Fixed

- The paths of the final tree and of the front plots are right, also for an absolute output path
  ([#14]).

## [0.1] - 2025-12-09

### Added

- First public version: QFARM mines rules of the form `A ∈ [a1, a2] ∧ B ∈ [b1, b2] → y ∈ [lo, hi]`
  with a depth-first rule tree and multi-objective genetic algorithms. It writes the tree as
  `tree.dot` and the steps as `step_log.json`.

[Unreleased]: https://github.com/JetBrains-Research/qfarm/compare/v0.8...HEAD
[0.8]: https://github.com/JetBrains-Research/qfarm/compare/v0.7...v0.8
[0.7]: https://github.com/JetBrains-Research/qfarm/compare/v0.6...v0.7
[0.6]: https://github.com/JetBrains-Research/qfarm/compare/v0.5...v0.6
[0.5]: https://github.com/JetBrains-Research/qfarm/compare/v0.4...v0.5
[0.4]: https://github.com/JetBrains-Research/qfarm/compare/v0.3...v0.4
[0.3]: https://github.com/JetBrains-Research/qfarm/compare/v0.2...v0.3
[0.2]: https://github.com/JetBrains-Research/qfarm/compare/v0.1...v0.2
[0.1]: https://github.com/JetBrains-Research/qfarm/releases/tag/v0.1
[#8]: https://github.com/JetBrains-Research/qfarm/issues/8
[#14]: https://github.com/JetBrains-Research/qfarm/issues/14
[#16]: https://github.com/JetBrains-Research/qfarm/pull/16
[#17]: https://github.com/JetBrains-Research/qfarm/issues/17
[#18]: https://github.com/JetBrains-Research/qfarm/pull/18
[#20]: https://github.com/JetBrains-Research/qfarm/issues/20
[#21]: https://github.com/JetBrains-Research/qfarm/issues/21
[#24]: https://github.com/JetBrains-Research/qfarm/issues/24
[#25]: https://github.com/JetBrains-Research/qfarm/pull/25
[#26]: https://github.com/JetBrains-Research/qfarm/pull/26
[#27]: https://github.com/JetBrains-Research/qfarm/issues/27
[#31]: https://github.com/JetBrains-Research/qfarm/pull/31
[#32]: https://github.com/JetBrains-Research/qfarm/pull/32
[#33]: https://github.com/JetBrains-Research/qfarm/pull/33
[#35]: https://github.com/JetBrains-Research/qfarm/pull/35
[#39]: https://github.com/JetBrains-Research/qfarm/issues/39
[#42]: https://github.com/JetBrains-Research/qfarm/issues/42
[#43]: https://github.com/JetBrains-Research/qfarm/issues/43
[#45]: https://github.com/JetBrains-Research/qfarm/issues/45
[#47]: https://github.com/JetBrains-Research/qfarm/issues/47
[#49]: https://github.com/JetBrains-Research/qfarm/issues/49
[#50]: https://github.com/JetBrains-Research/qfarm/issues/50
[#54]: https://github.com/JetBrains-Research/qfarm/issues/54
[#55]: https://github.com/JetBrains-Research/qfarm/issues/55
[#56]: https://github.com/JetBrains-Research/qfarm/issues/56
[#57]: https://github.com/JetBrains-Research/qfarm/issues/57
[#58]: https://github.com/JetBrains-Research/qfarm/issues/58
[#61]: https://github.com/JetBrains-Research/qfarm/issues/61
[#62]: https://github.com/JetBrains-Research/qfarm/issues/62
[#63]: https://github.com/JetBrains-Research/qfarm/issues/63
[#64]: https://github.com/JetBrains-Research/qfarm/issues/64
[#65]: https://github.com/JetBrains-Research/qfarm/issues/65
[#66]: https://github.com/JetBrains-Research/qfarm/issues/66
[#67]: https://github.com/JetBrains-Research/qfarm/issues/67
[#69]: https://github.com/JetBrains-Research/qfarm/issues/69
[#70]: https://github.com/JetBrains-Research/qfarm/issues/70
[#71]: https://github.com/JetBrains-Research/qfarm/issues/71
[#72]: https://github.com/JetBrains-Research/qfarm/issues/72
[#73]: https://github.com/JetBrains-Research/qfarm/issues/73
[#74]: https://github.com/JetBrains-Research/qfarm/issues/74
[#75]: https://github.com/JetBrains-Research/qfarm/issues/75
[#76]: https://github.com/JetBrains-Research/qfarm/issues/76
[#77]: https://github.com/JetBrains-Research/qfarm/issues/77
[#78]: https://github.com/JetBrains-Research/qfarm/issues/78
[#79]: https://github.com/JetBrains-Research/qfarm/issues/79
[#80]: https://github.com/JetBrains-Research/qfarm/issues/80
[#82]: https://github.com/JetBrains-Research/qfarm/issues/82
[#83]: https://github.com/JetBrains-Research/qfarm/issues/83
[#84]: https://github.com/JetBrains-Research/qfarm/issues/84
[#85]: https://github.com/JetBrains-Research/qfarm/issues/85
[#86]: https://github.com/JetBrains-Research/qfarm/issues/86
[#87]: https://github.com/JetBrains-Research/qfarm/issues/87
[#89]: https://github.com/JetBrains-Research/qfarm/issues/89
[#90]: https://github.com/JetBrains-Research/qfarm/issues/90
[#92]: https://github.com/JetBrains-Research/qfarm/issues/92
[#93]: https://github.com/JetBrains-Research/qfarm/issues/93
[#95]: https://github.com/JetBrains-Research/qfarm/pull/95
[#96]: https://github.com/JetBrains-Research/qfarm/pull/96
