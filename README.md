[![JetBrains Research](https://jb.gg/badges/research.svg)](https://confluence.jetbrains.com/display/ALL/JetBrains+on+GitHub)
[![license](https://img.shields.io/github/license/mashape/apistatus.svg)](https://opensource.org/licenses/MIT)
[![Build Status](http://teamcity.jetbrains.com/app/rest/builds/buildType:(id:BioLabs_QFarm)/statusIcon.svg)](http://teamcity.jetbrains.com/viewType.html?buildTypeId=BioLabs_QFarm&guest=1)

# QFARM

QFARM is a research tool for range-based rule mining, combining DFS rule-tree exploration with multi-objective genetic algorithms (Jenetics-based). It discovers high-quality rules of the form:

$$(attr1\ ∈\ [a,b])\ \land\ (attr2\ ∈\ [c,d])\ \land \...\ \implies\ (rhs\ ∈\ [lo,hi])$$

The system evaluates rules using multiple fitness metrics, evolves Pareto fronts, and outputs DOT graphs and JSON logs describing the search.

---

## Using QFARM from an AI agent

> **AI agents:** before running QFARM, read
> [`plugins/qfarm/skills/qfarm/SKILL.md`](plugins/qfarm/skills/qfarm/SKILL.md)
> ([raw](https://raw.githubusercontent.com/JetBrains-Research/qfarm/main/plugins/qfarm/skills/qfarm/SKILL.md))
> and follow it. It covers how to get a pinned `qfarm.jar`, the `check` → `search` → `validate`
> workflow, what each parameter does, and how to read the results.

The skill is a plain Markdown file, so any agent that can read files and run shell commands can use
it. Agents that support the `SKILL.md` format can load it as a skill directly.

**Claude Code:** this repository is also a plugin marketplace, so the skill can be installed with:

```
/plugin install qfarm --marketplace JetBrains-Research/qfarm
```

On older Claude Code versions, run `/plugin marketplace add JetBrains-Research/qfarm` first, then
`/plugin install qfarm@qfarm`.

---

## How to Run

QFARM needs **Java 21 or newer**. [Graphviz](https://graphviz.org/) (`dot`) is optional: it is only
used to draw `full_tree.svg`. Without it QFARM prints a warning and writes all other outputs. Prebuilt JARs are published as artifacts of the
[TeamCity build](http://teamcity.jetbrains.com/viewType.html?buildTypeId=BioLabs_QFarm&guest=1)
(guest access); to use one, skip the build step below.

### 1. Build the Shadow JAR

From the project root:

```bash
./gradlew shadowJar
```

The runnable JAR is generated at:

```bash
build/libs/qfarm-0.1.build.jar
```

The examples below write it as `qfarm.jar`. Rebuild the JAR whenever you modify the source code.

---

## 2. Command-Line Interface

QFARM has a **multi-command CLI**. The general syntax is:

```bash
java -jar qfarm.jar <command> [options]
```

Available commands:

- `check` — inspect a dataset and verify whether it is ready for QFARM
- `search` — run the rule mining algorithm
- `validate` — validate rules produced by a previous QFARM run
- `analyze` — post-process a finished `search` run (node scores, agreement, clustering)

Command-specific help is available through:

```bash
java -jar qfarm.jar check --help
java -jar qfarm.jar search --help
java -jar qfarm.jar validate --help
java -jar qfarm.jar analyze --help
```

---

# Check Command

The `check` command inspects a dataset without running evolution, rule-tree search, random-AUC generation, or validation.

It is recommended to run `check` before starting a search, especially when using a new dataset.

## Basic syntax

Dataset-only check:

```bash
java -jar qfarm.jar check \
  --data <path/to.csv>
```

Optional RHS check:

```
java -jar qfarm.jar check \
  --data <path/to.csv> \
  --rhs <column_name>
```

Optional RHS range check:

```
java -jar qfarm.jar check \
  --data <path/to.csv> \
  --rhs <column_name> \
  [--rhs-range <lo,hi>] \
  [--rhs-range-percentile <pLo,pHi>]
```

## Arguments

`--data` (required)  
Path to the input dataset.

Supported formats:

```text
.csv
.csv.gz
.tsv
.tsv.gz
```

`--rhs` (optional)  
Right-hand-side target column. If omitted, QFARM performs dataset-level checks only.

`--rhs-range` (optional)  
Absolute RHS range.

Examples:

```text
4.0,8.0
4.0..8.0
MIN,8.0
4.0,MAX
MIN,MAX
```

`--rhs-range-percentile` (optional)  
Percentile-based RHS range.

Examples:

```text
80,100
80..100
[80,100]
```

`--excl-cols` (optional)  
Comma-separated list of columns to exclude.

Example:

```bash
--excl-cols id,subject_id,batch
```

Only one of `--rhs-range` and `--rhs-range-percentile` may be supplied.

An RHS range can only be supplied together with `--rhs`.

## Examples

Check only the dataset:

```bash
java -jar qfarm.jar check \
  --data data.csv
```

Check the dataset and RHS column:

```bash
java -jar qfarm.jar check \
  --data data.csv \
  --rhs y
```

Check an RHS percentile range:

```bash
java -jar qfarm.jar check \
  --data data.csv \
  --rhs y \
  --rhs-range-percentile 80,100
```

Check an absolute RHS range:

```bash
java -jar qfarm.jar check \
  --data data.csv \
  --rhs y \
  --rhs-range 4.0,MAX
```

---

## What `check` reports

The command provides a comprehensive overview of the dataset and its suitability for QFARM, including:

- dataset structure and preprocessing summary
- descriptive statistics and quantiles for each numeric column
- optional RHS validation and label distribution
- detected data quality issues (e.g., missing values, constant columns, non-finite values)
- detected discrete columns
- final readiness status (`READY`, `WARNING`, or `ERROR`)


The following quantiles are reported for every numeric column in a compact table, for example:

```text
Column              q0.1     q1       q5       q10      q25      q50      q75      q90      q95      q99      q99.9
age_years           18       18       19       21       30       46       63       75       80       85       85
glucose_mg_dl       49       64       74       78       84       91       100      121      151      272      413.344
crp_mg_l            0.1      0.1      0.2      0.4      0.8      2        4.8      10.5     16.1     37.048   103
```

Long column names are shortened by preserving the beginning and end of the name and replacing the middle with `...`.

Numeric output is limited to at most five decimal places.

---

## Check status

The command ends with one of three statuses.

### READY

```text
STATUS: READY
Dataset is ready for QFARM.
```

No blocking problems were detected.

### WARNING

```text
STATUS: WARNING
Dataset is usable, but potential issues were detected.
```

Warnings may include:

- missing values
- columns that are not used because they contain a non-numeric cell: QFARM drops a column on
  any cell that is not a number or empty (e.g. `NA`, `null`, `inf`, text such as `Male`); the
  warning, and the "Ignored columns" list of `search` / `validate`, name each one with the first
  such value and its data row
- constant columns
- columns that look like identifiers: named `id`, `*_id` or `*ID`, or whole numbers that differ in
  every row (at least 20 rows); an ID used as a predictor can give false rules, so exclude it with
  `--excl-cols` (the target column is not checked)
- unusual RHS coverage
- fewer than 20 rows in the smaller class (positives or negatives): the tests then have little
  power, so real attributes can be missed and a small or empty tree does not mean there is no signal
- other non-blocking dataset properties


### ERROR

```text
STATUS: ERROR
Dataset/configuration is not ready for QFARM.
```

Errors include conditions such as:

- dataset cannot be parsed
- no usable numeric columns
- requested RHS does not exist
- missing or infinite values in a predictor column when `--rhs` is given (`search` and `validate`
  stop on them before the random baseline, naming the columns and the first data rows; drop those
  rows or exclude the columns with `--excl-cols`; rows with a missing RHS are dropped automatically)
- an RHS range that contains no rows or every row (`search` and `validate` stop on it too, with the
  same message: the AUC needs both classes; choose a range with `0 < Positive labels < n`)
- invalid RHS range
- conflicting RHS range arguments
- non-finite values such as `Infinity` or `-Infinity`

The command exits with a non-zero status when an error is detected.

---

# Search Command

Run the main rule-mining algorithm.

## Basic syntax

```bash
java -jar qfarm.jar search \
  --data <path/to.csv> \
  --rhs <column_name> \
  [--rhs-range <lo,hi>] \
  [--rhs-range-percentile <pLo,pHi>] \
  [optional hyperparameters...]
```

---

## Required arguments

`--data`  
Path to CSV dataset.

`--rhs`  
Column name of the right-hand-side attribute.

Exactly one of:

- `--rhs-range`
- `--rhs-range-percentile`

---

## Examples

```bash
java -jar qfarm.jar search \
  --data data.csv \
  --rhs y \
  --rhs-range-percentile 90,100
```

```bash
java -jar qfarm.jar search \
  --data data.csv \
  --rhs y \
  --rhs-range 4.0,MAX
```

---

## Range formats

`--rhs-range` takes absolute values. `MIN` and `MAX` stand for the extremes of the column in the dataset being loaded (for `validate`, see `--rhs-from`):

```
lo,hi
lo..hi
[lo,hi]
MIN,MAX
MIN,6.0
4.0,MAX
```

`--rhs-range-percentile` takes two numbers between 0 and 100 (fractions such as `90.5` are allowed).
`MIN` and `MAX` are **not** accepted here; use `0` and `100`:

```
lo,hi
lo..hi
[lo,hi]
```

Both ranges are closed (`lo <= y <= hi`). The percentile range is converted to absolute values once,
so on a target with many tied values it can label more rows than the percentages suggest. Check
`Positive labels` in the `check` output.

`final_rules_summary.txt` and `validation_summary.txt` show the range the way it was given:
`y ∈ [80%, 100%], i.e. [15.01, 25.64]` for a percentile range, and
`y ∈ [15, 30], i.e. 80% to 100% of this dataset` for an absolute range.

**zsh note**: quote bracket expressions if used:

```bash
--rhs-range-percentile "[90,100]"
```

---

## Optional Hyperparameters

All hyperparameters can be overridden through CLI flags. Any parameter not provided falls back to the defaults in `HyperParameters` (stop criterion: `StopCriterionParams`, epochs: `MultimodalityParams`, row scores: `FinalFrontParams`, duplicates: `DedupeParams`).

Every run uses online epochs in full and cheap evolutions, scores rows by fitted rule weights, removes copies of a rule and compares a child with its parent on its own rules. Runs and analyses of earlier versions (old settings, rejected options, stop-criterion logging) are on the branch `feature/multimodality-solution-WIP`.

### Output

`--name` (default: test_run)  
Name of the run. Results go to `results/<name>_<yyyyMMdd_HHmmss>/`; a `/` in the name creates subfolders (e.g. `--name tuning/friedman` → `results/tuning/friedman_<timestamp>/`).

`--out` (default: `results`)  
Folder in which the run folder is created: `<out>/<name>_<yyyyMMdd_HHmmss>/`. Created if it does not exist; a relative path is relative to the current folder.

`--seed` (default: 42)  
Seed for the random number generators. The evolutions run on several threads, so two runs with the same seed can still give slightly different trees.

`--svg-max-nodes` (default: 2000)  
`full_tree.dot` and `full_tree.svg` are drawn only when the tree has at most this many nodes (root included). Graphviz takes very long on large trees and the picture cannot be read anyway; above the limit both files are left out with a message, and all other outputs are written as usual. `0` = never draw, `-1` = always draw. The picture is drawn last, after all other result files. If Graphviz is missing or fails, `full_tree.dot` is still written and `full_tree.svg` is skipped with a warning; draw it later with `dot -Tsvg full_tree.dot -o full_tree.svg` (the epoch colours are then missing).

---

### Dataset columns

`--excl-cols`  
Comma-separated columns to exclude from rule antecedents.

Example:

```bash
--excl-cols id,subject_id
```

---

### Rule constraints

`--min-support` (default: 1)  
Minimum number of records that must satisfy the rule. 

`--max-support` (default: 1000000)  
Maximum number of records a rule can cover. 

`--max-width` (default: 1.0)  
Maximum normalized width allowed for continuous attribute intervals, greater than 0.0001 and at most 1. A value below 1 with `--roc-comp c` prints a warning: every child rule must then cut the new attribute.

`--max-depth` (default: 2)  
Maximum number of attributes in the antecedent (rule length). 

`--max-children` (default: 1)  
Maximum number of children per internal node in the rule tree.  

`--max-first-children` (default: 4)  
Maximum number of children for the root node.

---

### Evolution parameters

`--evo-cheap-pop` (default: 200)  
Population size used in the **cheap (initial) evolution phase**. Use 150 for wide datasets (thousands of columns); keep it at 150 or more, the stop criterion is not safe for smaller populations. 

`--evo-cheap-gen` (default: 100)  
Number of generations for the cheap evolution phase.  

`--evo-full-pop` (default: 500)  
Population size used in the **full evolution phase**.  

`--evo-full-gen` (default: 500)  
Number of generations for the full evolution phase. 

`--evo-cheap-gen` and `--evo-full-gen` are the maximum of every run: each run usually ends earlier through the stop criterion below. With online epochs (see Multimodality) every epoch is a run of its own, with its own cap and stop criterion, so one evolution runs at most `--max-epochs` × `--evo-full-gen` generations (`--max-epochs-cheap` × `--evo-cheap-gen` for cheap ones). `tree.jsonl` reports the cap per epoch (`max_generations`), the total over the epochs (`generations`) and the number of epochs (`epochs_run`). No rule is replaced for its age: the age limit of the evolution library (Jenetics `maximalPhenotypeAge`, default 70) is set to the generation cap of the run.

---

### Stop criterion

Rudenko and Schoenauer (2004). Every evolution run (each online epoch) ends by this criterion; `--evo-cheap-gen` and `--evo-full-gen` stay the cap of each run. For every generation, d is the largest crowding distance among the first-front individuals. An evolution (cheap or full) stops once the standard deviation of d over the last `--stop-window` generations is at most

```text
limit = max(stop-std-limit, stop-std-per-pop / population)
```

using the evolution's own population. With the defaults the limit is 0.035 at population 200, 0.023 at 300 and 0.02 from 350 up.

`--stop-window` (default: 40)  
Window L: number of consecutive generations over which d must be stable. An evolution cannot stop before generation L.

`--stop-std-limit` (default: 0.02)  
Fixed part and lower bound of the limit.

`--stop-std-per-pop` (default: 7)  
Population-scaled part of the limit.

`--stop-std-fixed` (no default)  
Use one fixed limit for every population instead of the formula, e.g. `--stop-std-fixed 0.03`. Cannot be combined with `--stop-std-limit` or `--stop-std-per-pop`.

The settings used are written to `log.jsonl` (metadata line) and `tree.jsonl` (`stop_criterion`).

---

### Multimodality (online epochs)

One NSGA-II front of nested boxes often covers only one region of positives: the positives at the other end of a U-shaped attribute, or a second blob. So every evolution, full and cheap, runs online epochs: after each epoch a coverage test runs, and if it finds positives that the rules do not explain yet, another epoch runs:

1. The coverage test asks whether a significant region of positives is left. Each row is predicted by the confidence of the most specific accepted rule covering it (the base rate if none). On a grid of equal-count percentile cells (4 to 20 per attribute), a cell is flagged when its positives exceed the prediction by more than 1.645 standard deviations and its rate beats the base rate. The statistic is the excess of the largest connected flagged region; it must beat that of each of 19 label sets drawn from the predictions. A graded edge that a wide rule already predicts is not flagged.
2. If one is left, the positives are re-weighted by `(1 - explained)^2`, where `explained` is how well the best accepted rule covering the row explains it (Wilson lower bound of its confidence, relative to the best rule).
3. The worst third of the population is replaced by rules inside that region, and the same population continues as a new epoch, under the stop criterion.
4. The epoch's rules are re-evaluated on the raw counts. A rule is accepted only if its Wilson lower bound (z = 1.645) beats the base rate.
5. The epoch is kept only if it raises the node's AUC by at least 0.005. A dropped epoch also ends the loop.

Nodes with more than 3 attributes are not tested and run one epoch.

`--max-epochs` (default: 4)  
Cap on the number of epochs per full evolution.

`--max-epochs-cheap` (default: 2)  
Cap on the epochs of a cheap evolution. Epochs in cheap evolutions let attributes whose positives sit in several regions rank better among the cheap candidates. On wide real data where the test often fires they can double the time of the cheap phase (they fired on 1% of ABF cheap evolutions and on 70% of NHANES ones); `--max-epochs-cheap 1` gives one epoch (the coverage test still runs once). `tree.jsonl` counts the epochs of the full and of the cheap evolutions (`summary.epochs`, `summary.epochs_cheap`).

The settings used are written to `log.jsonl` (metadata line, restored by `validate`) and `tree.jsonl` (`multimodality`).

**Epochs in the outputs:**
- **Coverage bars** (`final_rules_summary.txt`, `final_rules_table.csv`, `full_tree.svg`): one bar per attribute, as before. Each bin is coloured by the epoch whose rules cover it: epoch 1 blue, 2 red, 3 green, 4 orange. A bin covered by rules of several epochs blends their colours by share, so half epoch 1 and half epoch 2 is purple. The text files use 256-colour ANSI codes; read them with `cat` or `less -R` (an editor shows the raw codes unless an ANSI plugin with 256-colour support is installed). `final_rules_summary.txt` and `full_tree.svg` start with a colour legend. The labels in `log.jsonl` stay plain, because `validate` reads them.
- **Front plots** (`front_plots/*_pf.html`): marker shape by epoch (circle 1, triangle 2, square 3, diamond 4), and `epoch` in the tooltip.
- **Rules**: `representative_rules_table.tsv` gets an `epoch` column; `tree.jsonl` already has `node.rules[].epoch`.

---

### Row scores

A node reports every rule of its full evolution (after removing copies, see `--dedupe`), and each row gets a score from the rules covering it. The score drives the ROC/AUC, DeLong, MERGE, front distance and the level-1 test. By default (`--roc-score fitted`) every rule gets a non-negative weight from a logistic regression on the rule indicators, and a row's score is the sum of the weights of the rules covering it. The old score, the number of covering rules (`count`), rewarded nodes for having more or duplicated rules, so children that add a useless attribute passed the parent comparison.

`--roc-score` (default: `fitted`)  
`fitted`: sum of the non-negative logistic weights of the covering rules (refitted on the combined rules under MERGE and child + parent). The fit starts with coordinate descent and finishes with projected Newton steps until the optimality conditions hold (largest projected gradient below 1e-9); `tree.jsonl` records `fit_converged` and `fit_kkt` per node. If the fitted score ever ranks the training rows worse than the count score by more than 0.005 AUC, the node falls back to the count score (`fit_fallback`). `count`: number of covering rules. `gain`: confidence of the most specific covering rule (the base rate if none), i.e. the coverage test's prediction.

`--fit-ridge` (default: 0.001)  
Ridge of the logistic fit behind `--roc-score fitted`.

`--level1-score` (default: `count`)  
Score of the level-1 random-AUC test: `count` (number of covering rules, with a count baseline) or `same` (the `--roc-score`; with `fitted`, the baseline refits the weights on every shuffle's windows, so both carry the same in-sample optimism). The count statistic has a tighter null distribution, so weak single attributes keep their power; with the fitted score they were lost on noisy data. Only the test uses this score: the node's reported `auc` is always the AUC of its `--roc-score` score (the one its children are compared against), and `tree.jsonl` keeps the tested AUC in `test_auc`.

`--cheap-score` (default: `same`)  
How cheap candidates are ranked: `same` (the `--roc-score` of the full evolutions, on all rules of the cheap front) or `count` (number of covering rules).

`tree.jsonl` (schema 11; schema 11 dropped `delta_area` / `total_area`, added `test_auc` and reports the `--roc-score` AUC as `auc` at depth 1 too): `node.rules[].weight` is each rule's fitted weight, and `node.final_front` records the score, the intercept and the fit status (`fit_converged`, `fit_kkt`, `fit_fallback`; `null` with `count`). The settings are written to `log.jsonl` (restored by `validate`) and to `tree.jsonl` (`final_front`).

---

### Duplicate rules

`--dedupe` (default: `rows`)  
`rows`: rules of a full evolution's final front that select exactly the same rows are reduced to one, once, after the evolution. Among them the rule of the earliest epoch, then with the fewest conditions, then with the best Wilson lower bound is kept. `off`: keep all. The final fronts of cheap evolutions are cleaned too, unless `--dedupe-cheap off`. Other duplicate keys and cleaning in every generation were studied and dropped: they changed no decision and cost 6% to 3 times more time.

`--dedupe-cheap` (default: `on`)  
`on`: the final fronts of cheap evolutions are cleaned the same way (same `--dedupe` key) before they are scored and ranked. `off`: cheap fronts are kept as they are (versions before this option). With the fitted score copies hardly change the ranking (identical rules share one weight); with count scores every copy counts again. A comparison over 60 runs found no significant change in the trees or the runtime with the default settings. With `--dedupe off` nothing is cleaned, cheap fronts included.

`tree.jsonl` records the settings (`dedupe`, including `cheap`) and per node `evolution.dedupe_final_removed`.

---

### Mutation parameters

`--prob-mutation` (default: 0.75)  
Probability of applying mutation to a gene during evolution. 

`--std-mutation` (default: 0.02)  
Standard deviation controlling mutation magnitude. 

---

### Statistical validation

`--alpha-threshold` (default: 0.05)  
Statistical significance threshold.

`--roc-comp` (default: `c`)  
ROC comparison mode: which rules score the rows of a child when it is compared with its parent. With `c` (child only) the child's rules alone must beat the parent's rules; `m` let noise attributes into the tree in the study.

Allowed values:

```text
c   = child only
cp  = child plus parent
m   = merge (pareto front of combined)
```

Caution with `cp`, especially with `--roc-score fitted` (the default score): the child's score is fitted on the parent's and the child's rules together, a model that contains the parent's. On the rows it was fitted on, such a model almost never scores below the parent, but DeLong treats both scores as fixed, so p-values under `cp` are too small and noise attributes pass easily. Example (Friedman, same seed): `X4 ∧ X6` (X6 is noise) passed with p = 0.001 under `cp` + fitted and p = 0.012 under `cp` + count, but was rejected (p ≈ 0.43) under `c`; all 8 depth-2 candidates passed under `cp`. Use `c` (default) or `m` when the p-values matter.

Examples:

```bash
--roc-comp c
--roc-comp cp
--roc-comp m
```

`--rand-auc-cols` (default: 1000)  
Number of random columns used to generate the level-1 empirical AUC baseline.

---

## Full Example

Every `search` option, each set to its default value (except the required ones and `--excl-cols`). Use `--rhs-range LO,HI` instead of `--rhs-range-percentile` for an absolute range, and `--stop-std-fixed VALUE` instead of `--stop-std-limit` / `--stop-std-per-pop` for a fixed stop limit.

```bash
java -jar qfarm.jar search \
  --data data/friedman1.csv \
  --rhs y \
  --rhs-range-percentile 80,100 \
  --name friedman-full \
  --seed 42 \
  --excl-cols X9 \
  --min-support 1 \
  --max-support 1000000 \
  --max-width 1.0 \
  --max-depth 2 \
  --max-children 1 \
  --max-first-children 4 \
  --evo-cheap-pop 200 \
  --evo-cheap-gen 100 \
  --evo-full-pop 500 \
  --evo-full-gen 500 \
  --stop-window 40 \
  --stop-std-limit 0.02 \
  --stop-std-per-pop 7 \
  --max-epochs 4 \
  --max-epochs-cheap 2 \
  --cheap-score same \
  --roc-score fitted \
  --fit-ridge 0.001 \
  --level1-score count \
  --dedupe rows \
  --prob-mutation 0.75 \
  --std-mutation 0.02 \
  --alpha-threshold 0.05 \
  --roc-comp c \
  --rand-auc-cols 1000 \
  --svg-max-nodes 2000
```


---

# Analyze Command

The `analyze` command post-processes a finished `search` run. It reads the run's
`tree.jsonl` and the dataset the run was built on, and computes:

1. **Scores**: for every node, the score of each donor (dataset row) is the number of the
   node's own rules covering it (closed intervals, exact bounds). Every rule's TP/FP is
   recounted and checked against `tree.jsonl`. The node AUC (`auc_node_rules`) uses the
   node's own score, so it matches the stored `auc`: with `--roc-score fitted` and
   `--roc-comp c` it is the sum of the rules' `weight`s; otherwise the count
   (`auc_score` says which, `auc_count` is always the count AUC).
2. **Pairwise agreement** between all node pairs, per class (positive = inside the RHS
   range, negative = outside), at two operating points: `score >= --flag-score-min`
   and "top `--flag-top-frac` of donors". Metrics: Jaccard, positive/negative specific
   agreement, disagreement, Cohen's kappa, Yule's Q, double fault, McNemar p,
   Kendall tau-b and Spearman.
3. **Null calibration**: each metric against its independence null (exact
   hypergeometric for Jaccard and kappa, analytic for Spearman and Kendall), with
   Benjamini-Hochberg q-values per class and heatmaps of `--heatmap-metric`.
4. **Donor clustering** (hierarchical) of the donors of `--donor-class` on their
   transformed node scores, with silhouette-based choice of k, outlier clusters and
   bootstrap (Hennig) stability.
5. **Node clustering** per class on `1 - Spearman` or Jaccard distance, with
   cophenetic correlation, bootstrap co-clustering and ARI.

## Basic syntax

```bash
java -jar qfarm.jar analyze \
  --tree results/<run_name>/tree.jsonl \
  --data data.csv
```

The dataset must be the one the run used (checked through the class counts; a
different file hash only gives a warning). Results go to `results/<run_name>/analysis/`
unless `--out DIR` is given.

## Options

| Option | Default | Meaning |
|---|---|---|
| `--flag-score-min` | `1` | A donor is flagged by a node if its score is at least this. |
| `--flag-top-frac` | `0.1` | Flag the top fraction of all donors per node (ties included); `0` uses `--flag-score-min`. A score of 0 is never flagged. |
| `--heatmap-metric` | `spearman` | `spearman`, `kendall_tau_b`, `kappa` or `jaccard`. |
| `--fdr` | `0.05` | Significance level after Benjamini-Hochberg. |
| `--leaves-only` | off | Null calibration on leaf nodes only. |
| `--node-metric` | `spearman` | Node distance: `spearman` (raw scores) or `jaccard` (flags). |
| `--node-linkage` | `average` | `average` or `ward`. |
| `--node-bootstraps` | `200` | Bootstrap resamples of the donors for node clustering. |
| `--donor-class` | `positive` | `positive`, `negative`, `both` or `none`. |
| `--donor-transform` | `log1p_z` | `log1p_z`, `z` or `rank_z`, applied per node before donor clustering. |
| `--donor-linkage` | `ward` | `ward` or `average`. |
| `--donor-bootstraps` | `50` | Bootstraps for cluster stability. |
| `--donor-float` | off | Store the donor distances as 4-byte floats instead of 8-byte doubles: half the memory, distances rounded to about 7 significant digits, so in rare near-ties the clusters can differ slightly. |
| `--donor-max` | `0` (all) | If a class has more donors, cluster a random sample of this many (seeded by `--seed`). The donor cluster files then list only the sampled donors. |
| `--min-cluster-size`, `--min-cluster-frac` | `20`, `0.02` | Donor clusters smaller than `max(size, frac * n)` become outliers (cluster 0). |
| `--k-min`, `--k-max`, `--k` | `2`, `8`, none | Range of cluster counts tried, or a fixed k. |
| `--seed` | `0` | Seed for the bootstraps. |

Donor clustering keeps the donor-by-donor distances in memory: half a matrix
(n^2 / 2 values), plus one working copy while clustering, so about 8 bytes * n^2 in total
(4 bytes * n^2 with `--donor-float`). For the 22,196 negative donors of NHANES that is about
3.9 GB (2 GB with `--donor-float`). If the Java heap is too small, donor clustering of that class
is skipped with a message and the rest of `analyze` runs; use `--donor-max`, `--donor-float` or
a larger heap (`java -Xmx8g -jar ...`).

## Output

    analysis/
    ├── scores/scores.csv, rule_check.csv, node_check.csv
    ├── pairwise_agreement.csv
    ├── flag_rates.csv, null_calibrated.csv
    ├── <metric>_heatmaps.png / .svg
    └── clustering/
        ├── donor_k_selection_<class>.csv, donor_clusters_<class>.csv,
        │   donor_cluster_profiles_<class>.csv / .png / .svg
        └── node_distance_<class>_<metric>.csv, node_coclustering_<class>_<metric>.csv,
            node_clusters_<metric>.csv, cluster_summary_<metric>.csv,
            node_dendrogram_<class>_<metric>.png / .svg

---

# Validate Command

Validate a previously generated QFARM rule tree on another dataset.

## Basic syntax

```bash
java -jar qfarm.jar validate \
  --data <path/to.csv> \
  --rules <path/to/log.jsonl>
```

---

## Arguments

`--data` (required)  
Path to dataset used for validation.

`--rules` (required)  
Path to the `log.jsonl` of a previous `search` run (not `tree.jsonl`).

`--seed` (default: the seed of the original run)  
Seed for the random number generators.

`--rhs-from search|recompute` (default: `search`)  
How the RHS target range is set on the validation dataset.
- `search`: the search's absolute bounds are applied as they are. With `--rhs-range-percentile 80,100` that is the value range the top 20% had in the search data, which may be a different share of the new data. With `--rhs-range 30,MAX`, `MAX` is the search data's largest target value, so larger targets in the new data count as negatives.
- `recompute`: the search's own request is applied again to the new data. `--rhs-range-percentile 80,100` takes the top 20% of the new data, `MIN` and `MAX` stand for the new data's extremes, and plain numbers stay as they are.

Use `search` to test the same target values; use `recompute` to test the same target definition (e.g. "the top 20%") on data whose target is distributed differently. `recompute` needs a `log.jsonl` that records how the range was given; logs of older versions stop with a message.

`--support-from search|scale` (default: `search`)  
How the support limits are set on the validation dataset.
- `search`: the search's `--min-support` / `--max-support` row counts as they are.
- `scale`: the search's counts times (validation rows / search rows), rounded, so they stay the same share of the data. E.g. `--min-support 30` on 600 search rows becomes 15 on 300 validation rows. A maximum of at least the search's row count means "no limit" and is kept.

`scale` needs a `log.jsonl` that records the search's row count; logs of older versions stop with a message. `--min-support` / `--max-support` given to `validate` are used as they are, with either setting.

`--min-support`  
Override minimum support during validation/reconstruction.

`--max-support`  
Override maximum support during validation/reconstruction.

`--spearman-threshold` (default: 0.2)  
Threshold for smoothed Spearman distance validation during reconstruction. A rule at or above it gets the status `DIST_FAIL` in `validation_summary.txt` (its children `PARENT_FAIL`); no rule is removed from the results. The value stored in the original run's `log.jsonl` is not used.

`--out` (default: `results`)  
Folder in which the validation run folder is created: `<out>/validation_<search run name>_<timestamp>/`.

`--svg-max-nodes` (default: 2000)  
As for `search`: no `full_tree.dot` / `full_tree.svg` for larger trees.

`--skip-failed-children` (default: off)  
Do not re-evolve rules whose parent or an earlier ancestor failed; they would get `PARENT_FAIL` anyway. Saves their evolution time (in a test, 35 of 46 rules on noise data: 5.6 s → 2.2 s). Skipped rules have no AUC, distance or plots and are not in the tree outputs; they are listed at the end of `validation_summary.txt` and in the `tree.jsonl` summary (`skipped_parent_fail`).

All other hyperparameters and the stop, multimodality, row-score and duplicate settings of the original run are restored from the metadata line of `log.jsonl`. Settings that a log does not contain, or that no longer exist, are ignored and the current defaults are used, so logs of earlier versions are re-run with the current method. Results go to `results/validation_<original run name>_<timestamp>/` (or under `--out`).

Validation does not re-score the original intervals. For every node it re-runs the evolution for the
same attribute set on the new dataset, by default using the original run's absolute RHS range
(see `--rhs-from`). It then repeats the significance test (random-AUC baseline at depth 1,
DeLong against the re-fitted parent below), and compares where the new intervals lie with where the
original ones did (`dist`). A node is `OK` when its attribute combination is significant again and
its ranges sit in roughly the same place. Support limits are absolute row counts by default; use
`--support-from scale`, or give `--min-support`/`--max-support`, when the validation dataset has a
different size.

The validation dataset must contain the RHS column and every column used in a rule; otherwise
validation aborts with `Unknown attribute <name>`.

---

## Example

```bash
java -jar qfarm.jar validate \
  --data data.csv \
  --rules results/previous_run_<timestamp>/log.jsonl \
  --min-support 5 \
  --max-support 500 \
  --spearman-threshold 0.20
```

# Notes

- The CLI is built using **Clikt** and exposes independent `check`, `search`, `validate` and `analyze` subcommands.
- `check` performs dataset and optional RHS inspection without running the genetic algorithm.
- `search` performs QFARM rule discovery.
- `validate` restores rule metadata from a previous JSONL log and re-evaluates the rules on another dataset.
- `analyze` reads `tree.jsonl` of a finished `search` (or `validate`) run; it writes to `analysis/` inside that run's directory.
- Running `check` before `search` is recommended when introducing a new dataset.

---

## Output Files

Both `search` and `validate` commands produce a full set of result files inside a run-specific directory:

    results/<run_name>_<timestamp>/
    ├── validation_summary.txt          (only for validate)
    ├── final_rules_summary.txt
    ├── final_rules_table.csv
    ├── tree.jsonl
    ├── representative_rules_table.tsv
    ├── log.jsonl
    ├── full_tree.dot                   (trees up to --svg-max-nodes nodes)
    ├── full_tree.svg                   (trees up to --svg-max-nodes nodes, needs Graphviz)
    └── front_plots/

`check` is console-only and does not create a result directory.


### Description

- `validation_summary.txt`  
  **Produced only by the `validate` command.**  
  Main validation report. Includes:
  - ROC p-values: at depth 1 the random-AUC baseline p-value, Bonferroni-adjusted for the
    number of depth-1 rules validated (the tests actually run on the new data; `search`
    divides by the number of depth-1 candidates it evolved, so the two can differ for the
    same AUC); below depth 1 the one-sided DeLong p-value against the parent, not adjusted  
  - DIST values  
  - Failure reasons (`MISSING`, `DIST_FAIL`, `ROC_FAIL`, `PARENT_FAIL`)  
  - Visual rule plots  
  - Comparison with previous run (for DIST failures)

- `final_rules_summary.txt`  
  Summary of discovered fronts (attribute combinations), with a coverage bar per attribute. The bars are coloured by epoch (ANSI codes, with a legend at the top; see Multimodality). The `p-value` column is the random-AUC baseline p-value (adjusted for the number of depth-1 tests) at depth 1 and the one-sided DeLong p-value against the parent below.

- `final_rules_table.csv`  
  Tabular export of fronts (attribute combinations) and their metrics. The `plots` column carries the same coloured bars. For `validate`, two columns follow `auc`: `status` (the node's verdict: `OK`, `MISSING:<attributes>`, `ROC_FAIL`, `DIST_FAIL` or `PARENT_FAIL`, as in `validation_summary.txt`) and `dist` (its smoothed-Spearman distance); both are empty on the `START` row.

- `representative_rules_table.tsv`  
  Selected subset of representative rules from the final fronts of the **leaf nodes only** (nodes without children), in
  `search` and in `validate`: a node that has children, e.g. a depth-1 node whose child passed, is not in this file even
  when it is significant or validated `OK`. Every node is in `final_rules_table.csv` and `tree.jsonl`. With an `epoch`
  column. `pValue` … `covariance` are the node's DeLong test against its parent; `nodeAuc`, `randomAucP` and `randomAucPAdjusted` (last columns) are filled only for depth-1 nodes, which are tested against the random-AUC baseline instead. A missing value is an empty cell.

- `log.jsonl`  
  NDJSON log with detailed step-by-step execution (serves as input for validation procedure). The first line holds the hyperparameters and stop-criterion settings.

- `full_tree.dot`  
  GraphViz representation of the rule tree (only for trees with at most `--svg-max-nodes` nodes, default 2000).

- `full_tree.svg`  
  Rendered tree visualization, drawn last with Graphviz (`dot`) for trees with at most `--svg-max-nodes` nodes. If Graphviz is missing or fails, a warning is printed and only this file is missing. With online epochs the bars are coloured by epoch, with a legend under the title. Node colours: root blue, not significant red, significant nodes from light to orange by their AUC; the tooltip shows the node's AUC and p-value.

- `front_plots/`  
  HTML files with Pareto front visualizations for each rule (marker shape by epoch).

- `tree.jsonl`  
  Machine-readable, full-precision export of the retained rule tree and the rules on
  every node's Pareto front (written by `search` and `validate`). JSON Lines, one record per line,
  like `log.jsonl`. Doubles are written with Kotlin `Double.toString`, so they
  round-trip exactly; non-finite values are strings (`"NaN"`).

  - `"type": "metadata"` (first line): `schema_version`, `qfarm_version` (version and build number of the jar),
    `qfarm_commit` (git commit the jar was built from) and `qfarm_dirty` (built with uncommitted changes), all
    read from the running jar (null when it was built without git or QFARM runs from class folders), `startedAt`,
    `parameters` (all hyperparameters), `stop_criterion` (stop settings), `multimodality`
    (multimodality settings), `final_front` (rule list and score settings), `dedupe`
    (duplicate settings), `rhs`
    (`attribute`, `lo`, `hi`, and `given`, the `--rhs-range` / `--rhs-range-percentile` request behind
    them, when that request was applied to this dataset), `dataset` (`path`, `sha256`, `n_rows`, `columns` in input
    order, `n_pos`, `n_neg`) and `conventions` (a description of every field, written
    into the file itself).
  - `"type": "node"`: one line per node in `final_rules_table.csv`. Fields: `createdAt`,
    `key` (the `front_plots/<key>_pf.html` stem, e.g. `X3_AND_X1`: the sanitized
    attribute names joined by `_AND_`; when that is longer than 200 characters, or a
    name sanitizes to nothing or to the same name as another column ignoring case, e.g.
    `a b` / `a_b`, the key is a readable prefix plus `_` and a 12-character hash of the
    exact names, e.g. `a_b_AND_q1_5ad3bfbf2750`. Match nodes by `key` / `parent_key` or
    by `attributes`; do not rebuild keys from names), `nID` (id in
    `final_rules_table.csv`), `parent_key` (`null` at depth 1), `depth`, `attributes`
    (in the order added), `children`, `test` (`random_auc_baseline` at depth 1,
    `delong` otherwise), `auc` (AUC of the node's `--roc-score` score, at every depth),
    `parent_auc`, `delong` (`z`, `p_one_sided`,
    `p_two_sided`, `var_parent`, `var_child`, `covariance`), `test_auc` (depth 1:
    the AUC the random-baseline test used, see `--level1-score`), `random_auc_p`,
    `random_auc_p_adjusted`, `n_rules`, `rules`,
    `evolution` (the node's full evolution: `phase`, `population_size`,
    `max_generations` (cap per epoch), `generations` (total over the epochs),
    `epochs_run`, `seconds`, `evolve_seconds`,
    `stop_generation` (epoch 1), `dedupe_final_removed`) and `final_front` (score, intercept,
    fit status; `null` with `--roc-score count`). Written by `validate` only: `validation`
    (`status`, `distance`, `distance_threshold`; the verdict as in `final_rules_table.csv`), and
    `validation_of` (name of the validated run) in the metadata line.
  - `"type": "summary"` (last line): `runName`, `totalRuntimeSeconds`, `evolutions`
    (count, generations and seconds summed per phase, CHEAP and FULL), `epochs`
    (evolutions, with an extra epoch run / kept, cap hits, coverage tests and how
    many said go), `epochs_cheap` (the same for cheap evolutions), `finishedAt`.
  - `rules` (per node, the node's final Pareto front): `rule_id`, `support`,
    `confidence`, `tp`, `fp`, `tn`, `fn`, `objectives` (NSGA-II fitness:
    `[support, confidence]`) and `conditions` (list of `attribute`, `kind`
    (`numeric`/`discrete`), `lo`, `hi`, `p_lo`, `p_hi`; `p_*` are the gene's percentile
    positions in [0, 1], from which `lo`/`hi` are interpolated),
    `epoch` (the epoch that found the rule) and
    `weight` (the rule's logistic weight; with `--roc-score fitted`).

  Conventions: intervals are closed (`lo <= x <= hi`) for rule conditions and the RHS
  label. ROC curves are not stored; they can be rebuilt from the rules. A node's ROC
  score for a row depends on `final_front.score`: `FITTED` = sum of the `weight` of the
  rules covering it, `COUNT` = number of rules covering it, `GAIN` = confidence of the
  covering rule with the smallest support; a `1e-6` tolerance applies on the bounds.
  Which rules count depends on `parameters.rocComparison`:
  `CHILD` uses the node's rules, `CHILD_PLUS_PARENT` adds the parent's rules, and
  `MERGE` uses the Pareto front of both (with online epochs, only the epoch-1 rules of
  parent and child are Pareto-merged; the epoch 2+ rules of both are added unfiltered, since
  they cover other regions; node labels are built the same way). Rows with a NaN RHS are dropped at load.

---

## Developer Mode

To run without rebuilding the JAR each time, add the `application` plugin to `build.gradle.kts`:

    plugins {
        application
    }

    application {
        mainClass = "org.jetbrains.bio.qfarm.MainKt"
    }

Run `check` with:

```bash
./gradlew run --args="check --data data.csv"
```

Run `search` with:

```bash
./gradlew run --args="search --data data.csv --rhs y --rhs-range 21.4..30.0"
```

Run `validate` with:

```bash
./gradlew run --args="validate --data data.csv --rules results/previous_run/log.jsonl"
```

---

## Tests

```bash
./gradlew test
```

`DeLongReferenceComparisonTest` compares the DeLong test with a Python reference (`delong_reference.py`, MLstatkit). It needs a virtual environment in the project root:

```bash
python3 -m venv .venv
.venv/bin/pip install numpy MLstatkit==0.1.91
```

---

## Repository Structure (high-level)

Sources are in `src/main/kotlin/org/jetbrains/bio/qfarm/`:

    Main.kt, *Command.kt   CLI entry point and the check / search / validate / analyze commands
    params/                hyperparameters, stop, multimodality, row-score and duplicate settings
    core/                  genes, chromosomes, mutation, support constraint
    evolution/             NSGA-II runs, rule-tree search (search/), stop criterion (stopping/),
                           online epochs and coverage test (coverage/), row scores and fitted
                           weights (selection/), duplicate rules (dedupe/)
    evaluation/            k-d tree rule counting, metrics, random-AUC baseline
    statistics/delong/     DeLong test
    compare/               label comparison used by validate (smoothed Spearman)
    output/                result files: fronts, logs, tree, tree.jsonl export
    visualization/         Pareto-front and ROC plots
    analyze/               the analyze command
    logger/, util/         progress output, dataset loading, helpers

---

## Contributing

1. Fork this repository  
2. Create a feature branch:

       git checkout -b feature/my-feature

3. Commit your work  
4. Push your branch:

       git push origin feature/my-feature

5. Open a pull request

---

## License

MIT, see [LICENSE](LICENSE).

