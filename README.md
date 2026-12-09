[![JetBrains Research](https://jb.gg/badges/research.svg)](https://confluence.jetbrains.com/display/ALL/JetBrains+on+GitHub)
[![license](https://img.shields.io/github/license/mashape/apistatus.svg)](https://opensource.org/licenses/MIT)
[![Build Status](http://teamcity.jetbrains.com/app/rest/builds/buildType:(id:BioLabs_QFarm)/statusIcon.svg)](http://teamcity.jetbrains.com/viewType.html?buildTypeId=BioLabs_QFarm&guest=1)

# QFARM

QFARM is a research tool for range-based rule mining, combining DFS rule-tree exploration with multi-objective genetic algorithms (Jenetics-based). It discovers high-quality rules of the form:

$$(attr1\ ∈\ [a,b])\ \land\ (attr2\ ∈\ [c,d])\ \land \...\ \implies\ (rhs\ ∈\ [lo,hi])$$

The system evaluates rules using multiple fitness metrics, evolves Pareto fronts, and outputs DOT graphs and JSON logs describing the search.

---

## How to Run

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
- constant columns
- unusual RHS coverage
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

Both `--rhs-range` and `--rhs-range-percentile` accept:

```
lo,hi
lo..hi
MIN,MAX
MIN,6.0
4.0,MAX
```

**zsh note**: quote bracket expressions if used:

```bash
--rhs-range-percentile "[90,100]"
```

---

## Optional Hyperparameters

All hyperparameters can be overridden through CLI flags. Defaults are set by a profile:

`--profile` (default: `v2`)  
`v2`: the settings chosen in the multimodality study (December 2026): online epochs in full and cheap evolutions, rows scored by fitted rule weights, copies of a rule removed, child-only comparison, max width 1.0. In option form: `--multimodality epochs --multimodality-cheap epochs --cheap-score same --final-front all --roc-score fitted --dedupe rows --roc-comp c --level1-score count --max-width 1.0`.  
`legacy`: the settings of earlier versions: `--multimodality off --multimodality-cheap off --cheap-score count --final-front all --roc-score count --roc-comp cp --level1-score same --max-width 0.8`, no duplicate removal. Use it to reproduce older runs.  
Options given explicitly always win over the profile. With `v2`, an explicit `--max-width` below 1 prints a warning: with `--roc-comp c` every child rule must cut the new attribute.

Any other parameter not provided falls back to the defaults in `HyperParameters` (stop criterion: `StopCriterionParams`). The defaults of the parameter classes are the `legacy` settings; `validate` uses them for logs written before a setting existed.

### Output

`--name` (default: test_run)  
Name of the run. Results go to `results/<name>_<yyyyMMdd_HHmmss>/`; a `/` in the name creates subfolders (e.g. `--name tuning/friedman` → `results/tuning/friedman_<timestamp>/`).

`--seed` (default: 42)  
Seed for the random number generators. The evolutions run on several threads, so two runs with the same seed can still give slightly different trees.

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

`--max-width` (default: 1.0; `--profile legacy`: 0.8)  
Maximum normalized width allowed for continuous attribute intervals.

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

`--evo-cheap-gen` and `--evo-full-gen` are the maximum: each evolution usually ends earlier through the stop criterion below.

---

### Stop criterion

Rudenko and Schoenauer (2004). For every generation, d is the largest crowding distance among the first-front individuals. An evolution (cheap or full) stops once the standard deviation of d over the last `--stop-window` generations is at most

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

`--stop-mode` (default: `stop`)  
`stop`: evolutions end when the criterion fires. `log` (analysis): every evolution runs to the generation cap; the criterion is evaluated and per-generation convergence data (hypervolume, front points) is written to `stop_calibration.jsonl`, and `tree.jsonl` gets the front at the stop (`rules_at_stop`). `off`: no criterion.

`--log-duplicates` (flag, off)  
With `--stop-mode log`: also count duplicate rules in the population every generation (`stop_calibration.jsonl`). Costly on large data.

The settings used are written to `log.jsonl` (metadata line) and `tree.jsonl` (`stop_criterion`).

---

### Multimodality (online epochs)

One NSGA-II front of nested boxes often covers only one region of positives: the positives at the other end of a U-shaped attribute, or a second blob. With `--multimodality epochs` (the default), a coverage test runs after each epoch of a node's full evolution, and with `--multimodality-cheap epochs` (also the default) after each epoch of the cheap evolutions that rank the candidate attributes. If the test finds positives that the rules do not explain yet, another epoch runs:

1. The coverage test asks whether a significant region of positives is left. See `--coverage-test`.
2. If one is left, the positives are re-weighted by `(1 - explained)^2`, where `explained` is how well the best accepted rule covering the row explains it (Wilson lower bound of its confidence, relative to the best rule).
3. The worst third of the population is replaced by rules inside that region, and the same population continues as a new epoch, under the stop criterion.
4. The epoch's rules are re-evaluated on the raw counts. A rule is accepted only if its Wilson lower bound (z = 1.645) beats the base rate.
5. The epoch is kept only if it raises the node's AUC by at least 0.005. A dropped epoch also ends the loop.

Nodes with more than 3 attributes are not tested and run one epoch.

`--multimodality` (default: `epochs`; `--profile legacy`: `off`)  
`off`: one epoch, as in earlier versions.  
`log`: one epoch; the coverage test then runs once and its decision is written to `tree.jsonl`. The rules are those of `off`.  
`epochs`: online epochs, as described above.

`--coverage-test` (default: `frontfit`)  
`frontfit`: each row is predicted by the confidence of the most specific rule covering it (the base rate if none). The test looks for regions with clearly more positives than predicted, on a grid of equal-count percentile cells. It is calibrated with 19 label sets drawn from the predictions.  
`levelsets`: looks for elevated regions among the rows the rules do not explain, compared against those rows' own rate. It also fires on graded edges that the wide rules already predict, so extra epochs run that are then dropped.

`--max-epochs` (default: 4)  
Cap on the number of epochs per full evolution.

`--multimodality-cheap` (default: `epochs`; `--profile legacy`: `off`), `--max-epochs-cheap` (default: 2)  
`epochs`: cheap evolutions also run online epochs (needs `--multimodality epochs`), at most `--max-epochs-cheap`, so attributes whose positives sit in several regions rank better among the cheap candidates. On wide real data where the test often fires this can double the time of the cheap phase; `off` gives the old speed (the cheap epochs fired on 1% of ABF cheap evolutions and on 70% of NHANES ones). The cheap candidates of every expanded node (cheap AUC, epochs, selected or not) are written to `tree.jsonl` (`node.cheap_candidates`, `summary.root_cheap_candidates`, `summary.epochs_cheap`).

`--high-dim-test` (default: `skip`)  
How the coverage test treats nodes with 3 or more attributes. `skip`: normal grid up to 3 attributes, no test above. `coarse`: a coarser grid (40 rows per cell, at least 3 bins per attribute, cells read without neighbours) at any depth. `projected`: a 2-D grid at any depth, the new attribute by the parent's prediction; the seed box comes from the rows of the flagged region. Nodes with 1 or 2 attributes always use the normal grid. `tree.jsonl` records the space of every test (`coverage_tests[].space`, `bins`).

The settings used are written to `log.jsonl` (metadata line, restored by `validate`) and `tree.jsonl` (`multimodality`).

**Epochs in the outputs** (with `--multimodality epochs`; runs with `off` or `log` write the files as earlier versions did):
- **Coverage bars** (`final_rules_summary.txt`, `final_rules_table.csv`, `full_tree.svg`): one bar per attribute, as before. Each bin is coloured by the epoch whose rules cover it: epoch 1 blue, 2 red, 3 green, 4 orange. A bin covered by rules of several epochs blends their colours by share, so half epoch 1 and half epoch 2 is purple. The text files use 256-colour ANSI codes; read them with `cat` or `less -R` (an editor shows the raw codes unless an ANSI plugin with 256-colour support is installed). `final_rules_summary.txt` and `full_tree.svg` start with a colour legend. The labels in `log.jsonl` stay plain, because `validate` reads them.
- **Front plots** (`front_plots/*_pf.html`): marker shape by epoch (circle 1, triangle 2, square 3, diamond 4), and `epoch` in the tooltip.
- **Rules**: `representative_rules_table.tsv` gets an `epoch` column; `tree.jsonl` already has `node.rules[].epoch`.

---

### Final rule list per node and row scores

A node reports every rule of its full evolution (after removing copies, see `--dedupe`), and each row gets a score from the rules covering it. The score drives the ROC/AUC, DeLong, MERGE, front distance and the level-1 test. By default (`--roc-score fitted`) every rule gets a non-negative weight from a logistic regression on the rule indicators, and a row's score is the sum of the weights of the rules covering it. The old score, the number of covering rules (`count`), rewarded nodes for having more or duplicated rules, so children that add a useless attribute passed the parent comparison.

The rule-selection modes `thin`, `lasso` and `lasso-signed` were studied and set aside; they are still available for comparison. With them, the reported rules also drive the labels, front plots, representative rules and `tree.jsonl`, and children are still seeded with all rules.

`--final-front` (default: `all`)  
`all`: every rule.  
`thin`: rules with the same covered rows are reduced to the simplest one. Then, per epoch, the K rules of the epoch's Pareto front that cover the largest (support, confidence) area are kept (exact hypervolume subset selection; reference point = support 0, base rate).  
`lasso`: after the same deduplication, L1-penalised logistic regression (5% ridge) on the rule indicators, with non-negative weights. The penalty decreases until K rules have a weight. The 2 most confident rules of each epoch are always kept. Weights come from an unpenalised refit. It can stop below K when no further rule gets a positive weight.  
`lasso-signed`: the same with weights of any sign and no protected rules (plain RuleFit selection), for reference.

`--final-k` (default: 40), `--final-k-rule` (default: `fixed`), `--final-k-factor`  
`fixed`: K = `--final-k`. `front`: K = factor (default 0.25) x the size of the node's epoch-1 front. `population`: K = factor (default 0.08) x population. `rows`: K = factor (default 0.4) x sqrt(rows).

`--final-split` (default: `size`)  
How `thin` splits K between epochs. `size`: in proportion to each epoch's Pareto front. `equal`: equally. `gain`: in proportion to each epoch's AUC contribution. Every epoch keeps at least 2 rules.

`--final-protect` (default: 0)  
With `thin`: the rules with the best Wilson lower bound (z = 1.645) of each epoch that are always kept; the hypervolume chooses the rest of the epoch's share.

`--roc-score` (default: `fitted`; `--profile legacy`: `count`)  
`fitted`: sum of the non-negative logistic weights of the covering rules (refitted on the combined rules under MERGE and child + parent). The fit starts with coordinate descent and finishes with projected Newton steps until the optimality conditions hold (largest projected gradient below 1e-9); `tree.jsonl` records `fit_converged` and `fit_kkt` per node. If the fitted score ever ranks the training rows worse than the count score by more than 0.005 AUC, the node falls back to the count score (`fit_fallback`). `count`: number of covering rules. `gain`: confidence of the most specific covering rule (the base rate if none), i.e. the coverage test's prediction.

`--fit-ridge` (default: 0.001)  
Ridge of the logistic fit behind `--roc-score fitted`.

`--level1-score` (default: `count`; `--profile legacy`: `same`)  
Score of the level-1 random-AUC test: `count` (number of covering rules, with a count baseline) or `same` (the `--roc-score`; with `fitted`, the baseline refits the weights on every shuffle's windows, so both carry the same in-sample optimism). The count statistic has a tighter null distribution, so weak single attributes keep their power; with the fitted score they were lost on noisy data.

`--cheap-score` (default: `same`; `--profile legacy`: `count`)  
How cheap candidates are ranked: `same` (the `--roc-score` of the full evolutions, on all rules of the cheap front) or `count` (number of covering rules).

`tree.jsonl` (schema 7): `node.rules` are the reported rules (with `weight` under `fitted` or `lasso`), `node.rules_not_selected` the others with a reason, and `node.final_front` records the score, K, the epoch quotas, the lasso penalty, the number of duplicates, the fit status (`fit_converged`, `fit_kkt`, `fit_fallback`) and the time. The settings are written to `log.jsonl` (restored by `validate`) and to `tree.jsonl` (`final_front`).

Example (rule selection for comparison): `--final-front thin --roc-score gain`

---

### Duplicate rules

`--dedupe` (default: `rows`; `--profile legacy`: unset = no cleaning with `--final-front all`, same covered rows inside `thin`/`lasso`)  
Which rules of a full evolution count as duplicates; they are removed from the final front once, after the evolution. `rows` (rules that select exactly the same rows) was chosen; the other keys and cleaning every generation were studied and set aside (no gain, 6% to 3 times more time) and are kept for comparison. `off`: keep all (also inside thin/lasso). `bounds`: same attributes and bounds in values. `percentiles`: same bounds in percentiles. `rounded`: percentile bounds equal after rounding to `--dedupe-round` (default 0.005). `rows`: same covered rows. `metrics`: same support and confidence, whatever the attributes. `near`: covered rows overlapping by Jaccard at least `--dedupe-jaccard` (default 0.98). Among duplicates the rule of the earliest epoch, then with the fewest conditions, then with the best Wilson lower bound is kept.

`--dedupe-when` (default: `final`)  
`final`: only the final front of each full evolution is cleaned. `generation`: at the start of every generation, duplicates in the population are replaced (`--dedupe-replace mutate`: a mutated copy, default; `random`: a new random rule), and the final front is cleaned as well. Cheap evolutions are not affected.

`tree.jsonl` records the settings (`dedupe`) and per node `evolution.dedupe_final_removed`, `dedupe_replaced`, `dedupe_seconds`.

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

`--roc-comp` (default: `c`; `--profile legacy`: `cp`)  
ROC comparison mode: which rules score the rows of a child when it is compared with its parent. With `c` (child only) the child's rules alone must beat the parent's rules; `m` let noise attributes into the tree in the study.

Allowed values:

```text
c   = child only
cp  = child plus parent
m   = merge (pareto front of combined)
```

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

Every `search` option, each set to its default value (except the required ones and `--excl-cols`). Use `--rhs-range LO,HI` instead of `--rhs-range-percentile` for an absolute range, and `--stop-std-fixed VALUE` instead of `--stop-std-limit` / `--stop-std-per-pop` for a fixed stop limit. The options after `--final-front` up to `--final-protect` only matter with `--final-front thin` or `lasso`, and `--dedupe-replace`, `--dedupe-jaccard`, `--dedupe-round` only with the matching `--dedupe` settings.

```bash
java -jar qfarm.jar search \
  --data data/friedman1.csv \
  --rhs y \
  --rhs-range-percentile 80,100 \
  --name friedman-full \
  --seed 42 \
  --excl-cols X9 \
  --profile v2 \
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
  --stop-mode stop \
  --multimodality epochs \
  --coverage-test frontfit \
  --high-dim-test skip \
  --max-epochs 4 \
  --multimodality-cheap epochs \
  --max-epochs-cheap 2 \
  --cheap-score same \
  --final-front all \
  --final-k 40 \
  --final-k-rule fixed \
  --final-split size \
  --final-protect 0 \
  --roc-score fitted \
  --fit-ridge 0.001 \
  --level1-score count \
  --dedupe rows \
  --dedupe-when final \
  --dedupe-replace mutate \
  --dedupe-jaccard 0.98 \
  --dedupe-round 0.005 \
  --prob-mutation 0.75 \
  --std-mutation 0.02 \
  --alpha-threshold 0.05 \
  --roc-comp c \
  --rand-auc-cols 1000
```

To reproduce a run of an earlier version, use `--profile legacy` (and the run's other parameters).

---

# Analyze Command

The `analyze` command post-processes a finished `search` run. It reads the run's
`tree.jsonl` and the dataset the run was built on, and computes:

1. **Scores**: for every node, the score of each donor (dataset row) is the number of the
   node's own rules covering it (closed intervals, exact bounds). Every rule's TP/FP is
   recounted and checked against `tree.jsonl`.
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
| `--min-cluster-size`, `--min-cluster-frac` | `20`, `0.02` | Donor clusters smaller than `max(size, frac * n)` become outliers (cluster 0). |
| `--k-min`, `--k-max`, `--k` | `2`, `8`, none | Range of cluster counts tried, or a fixed k. |
| `--seed` | `0` | Seed for the bootstraps. |

Donor clustering keeps a full donor-by-donor distance matrix in memory
(8 bytes * n^2 * 2), so clustering tens of thousands of donors needs several GB of heap.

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

`--min-support`  
Override minimum support during validation/reconstruction.

`--max-support`  
Override maximum support during validation/reconstruction.

`--spearman-threshold` (default: 0.2)  
Threshold for smoothed Spearman distance validation during reconstruction.

All other hyperparameters and the stop, multimodality, final-front and duplicate settings of the original run are restored from the metadata line of `log.jsonl`. Logs written before a setting was stored use the `legacy` value of that setting, i.e. the behaviour of the version that wrote them. Results go to `results/validation_<original run name>_<timestamp>/`.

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
- `analyze` reads `tree.jsonl` of a finished `search` run; it writes to `analysis/` inside that run's directory.
- Running `check` before `search` is recommended when introducing a new dataset.

---

## Output Files

Both `search` and `validate` commands produce a full set of result files inside a run-specific directory:

    results/<run_name>_<timestamp>/
    ├── validation_summary.txt          (only for validate)
    ├── final_rules_summary.txt
    ├── final_rules_table.csv
    ├── tree.jsonl                      (only for search)
    ├── representative_rules_table.tsv
    ├── log.jsonl
    ├── full_tree.dot
    ├── full_tree.svg
    ├── stop_calibration.jsonl          (only with --stop-mode log)
    └── front_plots/

`check` is console-only and does not create a result directory.


### Description

- `validation_summary.txt`  
  **Produced only by the `validate` command.**  
  Main validation report. Includes:
  - ROC p-values  
  - DIST values  
  - Failure reasons (`MISSING`, `DIST_FAIL`, `ROC_FAIL`, `PARENT_FAIL`)  
  - Visual rule plots  
  - Comparison with previous run (for DIST failures)

- `final_rules_summary.txt`  
  Summary of discovered fronts (attribute combinations), with a coverage bar per attribute. With online epochs the bars are coloured by epoch (ANSI codes, with a legend at the top; see Multimodality).

- `final_rules_table.csv`  
  Tabular export of fronts (attribute combinations) and their metrics. The `plots` column carries the same coloured bars.

- `representative_rules_table.tsv`  
  Selected subset of representative rules from final fronts (with an `epoch` column when online epochs are on).

- `stop_calibration.jsonl`  
  Only with `--stop-mode log`: per evolution and generation, the stop criterion's statistic and convergence data.

- `log.jsonl`  
  NDJSON log with detailed step-by-step execution (serves as input for validation procedure). The first line holds the hyperparameters and stop-criterion settings.

- `full_tree.dot`  
  GraphViz representation of the rule tree.

- `full_tree.svg`  
  Rendered tree visualization (generated automatically if GraphViz is available). With online epochs the bars are coloured by epoch, with a legend under the title.

- `front_plots/`  
  HTML files with Pareto front visualizations for each rule (marker shape by epoch with online epochs).

- `tree.jsonl`  
  Machine-readable, full-precision export of the retained rule tree and the rules on
  every node's Pareto front (written by `search` only). JSON Lines, one record per line,
  like `log.jsonl`. Doubles are written with Kotlin `Double.toString`, so they
  round-trip exactly; non-finite values are strings (`"NaN"`).

  - `"type": "metadata"` (first line): `schema_version`, `qfarm_commit`, `startedAt`,
    `parameters` (all hyperparameters), `stop_criterion` (stop settings), `multimodality`
    (multimodality settings), `final_front` (rule list and score settings), `dedupe`
    (duplicate settings), `rhs`
    (`attribute`, `lo`, `hi`), `dataset` (`path`, `sha256`, `n_rows`, `columns` in input
    order, `n_pos`, `n_neg`) and `conventions` (a description of every field, written
    into the file itself).
  - `"type": "node"`: one line per node in `final_rules_table.csv`. Fields: `createdAt`,
    `key` (the `front_plots/<key>_pf.html` stem, e.g. `X3_AND_X1`), `nID` (id in
    `final_rules_table.csv`), `parent_key` (`null` at depth 1), `depth`, `attributes`
    (in the order added), `children`, `test` (`random_auc_baseline` at depth 1,
    `delong` otherwise), `auc`, `parent_auc`, `delong` (`z`, `p_one_sided`,
    `p_two_sided`, `var_parent`, `var_child`, `covariance`), `random_auc_p`,
    `random_auc_p_adjusted`, `delta_area`, `total_area`, `n_rules`, `rules`,
    `evolution` (the node's full evolution: `phase`, `population_size`,
    `max_generations`, `generations`, `seconds`, `evolve_seconds`, `stop_mode`,
    `stop_generation`, `dedupe_final_removed`, `dedupe_replaced`, `dedupe_seconds`),
    `n_rules_at_stop` / `rules_at_stop` (stop-criterion analysis mode only, otherwise
    `null`), `final_front` (score, K, quotas, lasso penalty, duplicates, fit status,
    seconds; `null` with `--final-front all --roc-score count`), `rules_not_selected`
    (rules a selection mode did not report, with a reason), `cheap_candidates` (the cheap
    evaluations when the node was expanded: `attribute`, `cheap_auc`, `epochs`,
    `selected`), and `multimodality` (`null` with
    `--multimodality off`): `mode`, `epochs_run`, `epochs_kept`, `cap_hit`,
    `auc_best_lower_bound`, `epochs` (per epoch: `epoch`, `generations`,
    `stop_generation`, `front_rules`, `accepted_rules`, `kept`, `auc_gain`) and
    `coverage_tests` (per test: `after_epoch`, `go`, `p_value`, `observed`, `null_max`,
    `unexplained_positives`, `regions`, `skipped`, `space`, `bins`, `box` = the region
    the next epoch is seeded in, per attribute).
  - `"type": "summary"` (last line): `runName`, `totalRuntimeSeconds`, `evolutions`
    (count, generations and seconds summed per phase, CHEAP and FULL), `epochs`
    (evolutions, with an extra epoch run / kept, cap hits, coverage tests and how
    many said go), `epochs_cheap` (the same for cheap evolutions),
    `root_cheap_candidates` (the cheap evaluations of the root's children), `timings`
    (seconds and calls per part of the run, summed over threads: `STAGE.*`, `CHEAP.*`,
    `FULL.*`, `FIT.*`, `COVERAGE.*`, `BASELINE.total`, `OUTPUT.*`), `finishedAt`.
  - `rules` (per node, the node's final Pareto front): `rule_id`, `support`,
    `confidence`, `tp`, `fp`, `tn`, `fn`, `objectives` (NSGA-II fitness:
    `[support, confidence]`) and `conditions` (list of `attribute`, `kind`
    (`numeric`/`discrete`), `lo`, `hi`, `p_lo`, `p_hi`; `p_*` are the gene's percentile
    positions in [0, 1], from which `lo`/`hi` are interpolated),
    `epoch` (the epoch that found the rule; only with `--multimodality log/epochs`) and
    `weight` (the rule's logistic weight; with `--roc-score fitted` or `lasso`).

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

## Repository Structure (high-level)

Sources are in `src/main/kotlin/org/jetbrains/bio/qfarm/`:

    Main.kt, *Command.kt   CLI entry point and the check / search / validate / analyze commands
    params/                hyperparameters, stop, multimodality, final-front and duplicate settings
    core/                  genes, chromosomes, mutation, support constraint
    evolution/             NSGA-II runs, rule-tree search (search/), stop criterion (stopping/),
                           online epochs and coverage test (coverage/), rule list and fitted
                           weights (selection/), duplicate rules (dedupe/)
    evaluation/            k-d tree rule counting, metrics, random-AUC baseline
    statistics/delong/     DeLong test
    compare/               label comparison used by validate (smoothed Spearman, KS)
    output/                result files: fronts, logs, tree, tree.jsonl export
    visualization/         Pareto-front and ROC plots
    analyze/               the analyze command
    logger/, util/         progress output, dataset loading, timers, helpers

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

