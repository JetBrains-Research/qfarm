[![JetBrains Research](https://jb.gg/badges/research.svg)](https://confluence.jetbrains.com/display/ALL/JetBrains+on+GitHub)
[![license](https://img.shields.io/github/license/mashape/apistatus.svg)](https://opensource.org/licenses/MIT)
[![Build Status](http://teamcity.jetbrains.com/app/rest/builds/buildType:(id:BioLabs_QFarm)/statusIcon.svg)](http://teamcity.jetbrains.com/viewType.html?buildTypeId=BioLabs_QFarm&guest=1)

# QFARM

QFARM finds ranges of feature values that explain when a numeric target falls into a chosen range.
It mines quantitative association rules of this form:

$$(attr1\ ∈\ [a,b])\ \land\ (attr2\ ∈\ [c,d])\ \land \...\ \implies\ (rhs\ ∈\ [lo,hi])$$

QFARM is a research tool. It grows a tree of rules by depth-first search. For each node of the tree,
a multi-objective genetic algorithm evolves a Pareto front of rules. The algorithm is NSGA-II from
the Jenetics library. QFARM writes the rule tree, the fronts, a Graphviz picture and JSON logs. It can
also re-test a rule tree on a second dataset.

---

## Using QFARM from an AI agent

> **AI agents:** before you run QFARM, read
> [`plugins/qfarm/skills/qfarm/SKILL.md`](plugins/qfarm/skills/qfarm/SKILL.md)
> ([raw](https://raw.githubusercontent.com/JetBrains-Research/qfarm/main/plugins/qfarm/skills/qfarm/SKILL.md))
> and follow it. It explains how to get a pinned `qfarm.jar` and how to run `check`, `search` and
> `validate`. It also explains each parameter and how to read the results.

The skill is a plain Markdown file. Any agent that can read files and run shell commands can use it.
Agents that support the `SKILL.md` format can load it as a skill.

**Claude Code:** this repository is also a plugin marketplace. Install the skill with:

```
/plugin install qfarm --marketplace JetBrains-Research/qfarm
```

On older Claude Code versions, first run `/plugin marketplace add JetBrains-Research/qfarm`. Then run
`/plugin install qfarm@qfarm`.

---

## Get QFARM

QFARM needs **Java 21 or newer**. [Graphviz](https://graphviz.org/) (`dot`) is optional: QFARM uses
it only to draw `full_tree.svg` (see [Tree picture](#tree-picture)).

You can get the JAR in two ways:

- **Prebuilt:** download a JAR from the artifacts of the
  [TeamCity build](http://teamcity.jetbrains.com/viewType.html?buildTypeId=BioLabs_QFarm&guest=1).
  Guest access is enough.
- **From source:** run `./gradlew shadowJar` in the project root. The JAR is
  `build/libs/qfarm-0.1.build.jar`. Rebuild it after every change to the source code.

The examples below call the JAR `qfarm.jar`.

---

## Quick start

1. Check the dataset and the target range:

   ```bash
   java -jar qfarm.jar check --data data.csv --rhs y --rhs-range-percentile 90,100
   ```

   Continue only if the status is `READY` or `WARNING`. Read the two
   [warnings that block `search`](#warnings-that-block-search).

2. Mine the rules:

   ```bash
   java -jar qfarm.jar search --data data.csv --rhs y --rhs-range-percentile 90,100 --name my_run
   ```

   The results are in `results/my_run_<timestamp>/`.

3. Re-test the rules on a second dataset:

   ```bash
   java -jar qfarm.jar validate --data validation.csv --rules results/my_run_<timestamp>/log.jsonl
   ```

   The report is `results/validation_my_run_<timestamp>/validation_summary.txt`.

---

## Commands

The general syntax is `java -jar qfarm.jar <command> [options]`. Add `--help` after a command to see
all its options.

| Command | What it does | Where it writes |
|---|---|---|
| `check` | Inspects a dataset and an optional target range. It runs no evolution. | The console only |
| `search` | Mines the rule tree. | `results/<name>_<timestamp>/` |
| `validate` | Re-tests the rule tree of a `search` run on another dataset. | `results/validation_<name>_<timestamp>/` |
| `analyze` | Post-processes a finished `search` run: node scores, agreement between nodes, clustering. | `<run dir>/analysis/` |

---

## Datasets and the target range

QFARM reads `.csv`, `.csv.gz`, `.tsv` and `.tsv.gz` files. The options and the outputs call the
target column the RHS, for "right-hand side" of the rule. QFARM drops rows with a missing RHS value
when it loads the file.

`check` and `search` take the target range with one of two options:

| Option | Values | Formats |
|---|---|---|
| `--rhs-range` | Absolute values. `MIN` and `MAX` stand for the column's extremes in the loaded dataset. For `validate`, see [Target range and support limits](#target-range-and-support-limits). | `4.0,8.0`, `4.0..8.0`, `[4.0,8.0]`, `MIN,8.0`, `4.0,MAX`, `MIN,MAX` |
| `--rhs-range-percentile` | Two numbers from 0 to 100. Fractions such as `90.5` are allowed. `MIN` and `MAX` are not accepted: use `0` and `100`. | `80,100`, `80..100`, `[80,100]` |

Both ranges are closed: a row is inside the range when `lo <= y <= hi`. QFARM converts a percentile
range to absolute values once. On a target with many tied values, the range can therefore label more
rows than the percentages suggest. Check `Positive labels` in the `check` output.

`final_rules_summary.txt` and `validation_summary.txt` show the range the way it was given. A
percentile range looks like `y ∈ [80%, 100%], i.e. [15.01, 25.64]`. An absolute range looks like
`y ∈ [15, 30], i.e. 80% to 100% of this dataset`.

In zsh, quote a range in brackets: `--rhs-range-percentile "[90,100]"`.

`--excl-cols` takes a comma-separated list of columns, for example `--excl-cols id,timestamp`.
These columns never appear in a rule. The RHS column is handled separately.

---

## check

Run `check` before the first `search` on a new dataset. It inspects the dataset without running the
evolution, the rule-tree search, the random-AUC baseline or the validation.

```bash
java -jar qfarm.jar check \
  --data <path/to.csv> \
  [--rhs <column>] \
  [--rhs-range <lo,hi> | --rhs-range-percentile <pLo,pHi>] \
  [--excl-cols <col1,col2,...>]
```

| Option | Meaning |
|---|---|
| `--data` | Required. The dataset. |
| `--rhs` | The target column. Without it, `check` tests the dataset only. |
| `--rhs-range`, `--rhs-range-percentile` | The target range (see [Datasets and the target range](#datasets-and-the-target-range)). Give at most one of the two, and only together with `--rhs`. |
| `--excl-cols` | The columns to leave out. |

For example, this command checks an absolute target range:

```bash
java -jar qfarm.jar check --data data.csv --rhs y --rhs-range 4.0,MAX
```

### What `check` reports

- the dataset structure and a preprocessing summary;
- descriptive statistics and quantiles of each numeric column;
- the RHS check and the label distribution, when `--rhs` is given;
- data quality issues, for example missing values, constant columns, non-finite values, dropped
  columns and columns that look like identifiers;
- the discrete columns;
- the status: `READY`, `WARNING` or `ERROR`.

The quantiles of all numeric columns form one compact table:

```text
    q0.1     q1       q5       q10      q25       q50       q75      q90       q95       q99       q99.9
X0  0.00604  0.01169  0.05527  0.10411  0.23344   0.45456   0.73049  0.88469   0.94563   0.97998   0.99622
X1  0.00147  0.00997  0.05431  0.09963  0.22817   0.50404   0.75227  0.90727   0.9557    0.99126   0.99862
X2  0.00079  0.00918  0.04154  0.09366  0.2374    0.50555   0.73657  0.89818   0.94302   0.98122   0.99724
```

`check` shortens a long column name: it keeps the start and the end and puts `...` in the middle.
Numbers have at most five decimal places.

### Status

| Status | Last lines of the report | Meaning |
|---|---|---|
| `READY` | `Dataset is ready for QFARM.` | `check` found no problems. |
| `WARNING` | `Dataset is usable, but potential issues were detected.` | The dataset is usable, but `check` found possible issues: missing values, constant columns, unusual RHS coverage, the issues in [Warnings](#warnings), or other non-blocking properties. |
| `ERROR` | `Dataset/configuration is not ready for QFARM.` | The dataset or the options are not usable, and `check` exits with a non-zero status. Causes: the dataset cannot be parsed, it has no usable numeric column, the RHS column does not exist, the RHS range is invalid, both range options are given, or a value is `Infinity` or `-Infinity`. With `--rhs`, the causes in [Errors that stop `search`](#errors-that-stop-search) are errors too. |

### Warnings

| Warning | Meaning |
|---|---|
| A column is dropped | QFARM drops a column that has any cell that is not a number or empty, for example `NA`, `null`, `inf` or text. The warning names the first such value and its data row. `search` and `validate` list these columns under "Ignored columns" in the same way. |
| A column looks like an identifier | Its name is `id`, ends in `_id` or `ID`, or it holds whole numbers that differ in every row, in at least 20 rows. An identifier used as a predictor can give false rules. Leave it out with `--excl-cols`. `check` does not test the RHS column. |
| The smaller class has fewer than 20 rows | The smaller class is the positives or the negatives. With so few rows the tests have little power. Real attributes can be missed, so a small or empty tree does not mean that there is no signal. |

### Errors that stop `search`

`search` and `validate` stop on these two problems with a message and a non-zero exit status:

- **A missing or infinite value in a predictor column.** They stop before the random-AUC baseline
  and name the columns and the first data rows. Drop those rows, or leave the columns out with
  `--excl-cols`. Rows with a missing RHS value are dropped automatically.
- **An RHS range that contains no row or every row.** The AUC needs both classes. Choose a range
  where `Positive labels` is above 0 and below the row count.

---

## search

```bash
java -jar qfarm.jar search \
  --data <path/to.csv> \
  --rhs <column> \
  --rhs-range <lo,hi> | --rhs-range-percentile <pLo,pHi> \
  [options]
```

`--data`, `--rhs` and one range option are required. Every other option has a default. The defaults
are in these classes:

| Settings | Class |
|---|---|
| Most options | `HyperParameters` |
| Stop criterion | `StopCriterionParams` |
| Online epochs | `MultimodalityParams` |
| Row scores | `FinalFrontParams` |
| Duplicate rules | `DedupeParams` |
| Cheap phase | `CheapScanParams` |

### How a search runs

Each node of the rule tree is a set of attributes, with the Pareto front of rules on them. To find the
children of a node, QFARM first runs a short *cheap* evolution for each candidate attribute. It then
runs a *full* evolution for the best candidates and tests them for significance. By default, a
search does these four things:

- every evolution runs online epochs (see [Online epochs](#online-epochs));
- rows are scored by fitted rule weights (see [Row scores](#row-scores));
- copies of a rule are removed (see [Duplicate rules](#duplicate-rules));
- a child is compared with its parent on the child's own rules (`--roc-comp c`, see
  [Significance](#significance)).

### Run name and outputs

| Option | Default | Meaning |
|---|---|---|
| `--name` | `test_run` | The name of the run. Results go to `results/<name>_<yyyyMMdd_HHmmss>/`. A `/` in the name creates subfolders: `--name tuning/friedman` writes to `results/tuning/friedman_<timestamp>/`. |
| `--out` | `results` | The folder in which QFARM creates the run folder: `<out>/<name>_<yyyyMMdd_HHmmss>/`. QFARM creates the folder if it does not exist. A relative path is relative to the current folder. |
| `--seed` | 42 | The seed of the random number generators. The evolutions run on several threads, so two runs with the same seed can still give slightly different trees. |
| `--svg-max-nodes` | 2000 | The largest tree, root included, for which QFARM draws `full_tree.dot` and `full_tree.svg`. `0` never draws, `-1` always draws. See [Tree picture](#tree-picture). |

### Rule constraints and tree size

| Option | Default | Meaning |
|---|---|---|
| `--excl-cols` | none | Columns that never appear in a rule. |
| `--min-support` | 1 | The fewest records that a rule must match. |
| `--max-support` | 1000000 | The most records that a rule may match. |
| `--max-width` | 1.0 | The largest normalized width of an interval on a continuous attribute: greater than 0.0001 and at most 1. A value below 1 together with `--roc-comp c` prints a warning: every child rule must then cut the new attribute. |
| `--max-depth` | 2 | The most attributes in the antecedent of a rule. |
| `--max-children` | 1 | The most children of an internal node. |
| `--max-first-children` | 4 | The most children of the root. |

### Evolution

| Option | Default | Meaning |
|---|---|---|
| `--evo-cheap-pop` | 200 | The population of a cheap evolution. Use 150 for datasets with thousands of columns, where cheap evolutions take most of the run time. Do not go below 150: the stop criterion is not safe for smaller populations. |
| `--evo-cheap-gen` | 100 | The most generations of a cheap evolution. |
| `--evo-full-pop` | 500 | The population of a full evolution. |
| `--evo-full-gen` | 500 | The most generations of a full evolution. |
| `--prob-mutation` | 0.75 | The probability that mutation changes a gene. |
| `--std-mutation` | 0.02 | The standard deviation of the mutation step. |

The generation options are caps of one run. The stop criterion usually ends a run earlier. Every
online epoch is a run of its own, with its own cap and stop criterion. So a full evolution runs at
most `--max-epochs` times `--evo-full-gen` generations, and a cheap one at most `--max-epochs-cheap`
times `--evo-cheap-gen`. `tree.jsonl` reports the cap per epoch (`max_generations`), the total over
the epochs (`generations`) and the number of epochs (`epochs_run`).

No rule is replaced for its age. QFARM sets the age limit of the Jenetics library
(`maximalPhenotypeAge`, default 70) to the generation cap of the run.

### Stop criterion

The criterion is from Rudenko and Schoenauer (2004). In every generation, d is the largest crowding
distance among the individuals of the first front. An evolution run, that is one online epoch, stops once the standard deviation of
d over the last `--stop-window` generations is at most this limit:

```text
limit = max(stop-std-limit, stop-std-per-pop / population)
```

The population is the evolution's own, cheap or full. With the defaults, the limit is 0.035 at
population 200, 0.023 at 300 and 0.02 from 350 up.

| Option | Default | Meaning |
|---|---|---|
| `--stop-window` | 40 | Window L: the number of consecutive generations over which d must be stable. An evolution cannot stop before generation L. |
| `--stop-std-limit` | 0.02 | The fixed part and lower bound of the limit. |
| `--stop-std-per-pop` | 7 | The population-scaled part of the limit. |
| `--stop-std-fixed` | none | One fixed limit for every population instead of the formula, for example `0.03`. Cannot be combined with the two options above. |

### Online epochs

One front of nested boxes often covers only one region of positives. It misses, for example, the
positives at the other end of a U-shaped attribute, or a second cluster of positives. Therefore every
evolution, full and cheap, runs online epochs. After each epoch, a coverage test runs. If the test
finds positives that the rules do not explain yet, another epoch runs:

1. The coverage test asks whether a significant region of positives is left.
   - QFARM predicts each row by the confidence of the most specific accepted rule that covers it. A
     row that no rule covers gets the base rate.
   - QFARM puts the rows on a grid of equal-count percentile cells, 4 to 20 per attribute. A cell is
     flagged when its positives exceed the prediction by more than 1.645 standard deviations and its
     rate beats the base rate.
   - The test statistic is the excess of the largest connected flagged region. It must beat the
     statistic of each of 19 label sets drawn from the predictions.
   - A graded edge that a wide rule already predicts is not flagged.
2. If such a region is left, QFARM re-weights the positives by `(1 - explained)^2`. Here `explained`
   is the Wilson lower bound of the confidence of the best accepted rule that covers the row,
   relative to the best rule.
3. Rules inside that region replace the worst third of the population. The same population
   continues as a new epoch, under the stop criterion.
4. QFARM re-evaluates the epoch's rules on the raw counts. It accepts a rule only if the rule's
   Wilson lower bound, with z = 1.645, beats the base rate.
5. QFARM keeps the epoch only if it raises the node's AUC by at least 0.005. A dropped epoch also
   ends the loop.

Nodes with more than 3 attributes skip the coverage test and run one epoch.

| Option | Default | Meaning |
|---|---|---|
| `--max-epochs` | 4 | The most epochs of a full evolution. |
| `--max-epochs-cheap` | 2 | The most epochs of a cheap evolution. These epochs help attributes whose positives sit in several regions to rank better among the cheap candidates. `1` gives one epoch, and the coverage test still runs once. |

Cheap epochs can double the time of the cheap phase on wide real data where the test often fires.
For example, the test fired in 1% of the cheap evolutions on one wide real dataset and in 70% on
another.
[Epochs in the outputs](#epochs-in-the-outputs) shows how to see the epochs in the results.

### Cheap phase

By default, the cheap phase runs one cheap evolution per candidate attribute. With
`--cheap-phase scan`, an exact scan of boxes replaces these evolutions. Default runs do not use the
scan. To use it, add `--cheap-phase scan` to the `search` command.

The scan looks for boxes on the candidate's attributes. A box is a rule: one interval per
attribute.

- At depth 1, the boxes are windows of rows along the attribute. The scan finds the window with the
  most positives for each window size. A window never splits equal values.
- At depth 2 and deeper, the boxes come from two sources. The first source is every box of a grid
  of percentile bins over the attributes. The second source is windows of the new attribute inside
  the rows of up to `--scan-parent-rules` rules of the parent.
- The scan keeps the box with the most positives for each support. It then keeps the Pareto set by
  support and confidence, and at most `--scan-max-boxes` boxes of it, evenly spread.
- The cheap online epochs then run on the boxes, with the same coverage test, weights, acceptance
  and cap (`--max-epochs-cheap`) as in a cheap evolution. A later epoch scans again with the
  weighted positives.
- QFARM scores the boxes like the rules of a cheap front, with `--cheap-score` and `--roc-comp`, and
  ranks the candidates by this AUC.
- With `--scan-seeds on`, the boxes of a candidate seed the first population of its full evolution.
  They take at most a third of the population, after the parent's rules.

| Option | Default | Meaning |
|---|---|---|
| `--cheap-phase` | `evolution` | `evolution`: one cheap evolution per candidate. `scan`: the box scan. |
| `--scan-parent-rules` | 8 | With `scan`, at depth 2 and deeper: the number of parent rules whose rows are scanned for windows of the new attribute. The rules are spread evenly over the parent's supports. `0` uses the grid only. |
| `--scan-max-boxes` | 40 | With `scan`: the most boxes per scan epoch. |
| `--scan-window-sizes` | 0 | With `scan`: the number of window sizes tried, from the smallest to the largest support. The scan keeps the best window of each size. It applies at depth 1 and to the windows inside parent rules. `0` uses `--evo-full-pop` (500). |
| `--scan-grid-rows-per-cell` | 8 | With `scan`, at depth 2 and deeper: the grid has (rows / this value) to the power 1/depth bins per attribute, at least 2 and at most `--scan-grid-max-bins`. |
| `--scan-grid-max-bins` | 20 | With `scan`, at depth 2 and deeper: the most grid bins per attribute. |
| `--scan-seeds` | `on` | With `scan`: `on` seeds the full evolution with the boxes. `off` seeds it with the parent's rules only. |

`validate` does not run a cheap phase, so these options do not change it.

### Row scores

A node reports every rule of its full evolution, after copies are removed. Each row gets a score
from the rules that cover it. The score drives the ROC curve and the AUC, the DeLong test, the merged
front of `--roc-comp m`, the front distance and the level-1 test. Level 1 means the children of the
root.

By default, every rule gets a non-negative weight from a logistic regression on the rule indicators.
A row's score is the sum of the weights of the rules that cover it. The older `count` score
rewarded nodes for having more rules or duplicated rules. With it, children that add a useless
attribute passed the parent comparison.

| Option | Default | Meaning |
|---|---|---|
| `--roc-score` | `fitted` | `fitted`: the sum of the weights of the covering rules. Under `m` and `cp`, the weights are refitted on the combined rules. `count`: the number of covering rules. `gain`: the confidence of the most specific covering rule, or the base rate if no rule covers the row. `gain` is the prediction of the coverage test. |
| `--fit-ridge` | 0.001 | The ridge of the logistic fit. |
| `--level1-score` | `count` | The score of the level-1 random-AUC test. `count`: the number of covering rules, against a count baseline. `same`: the `--roc-score`. With `fitted`, the baseline refits the weights on every shuffle, so both sides carry the same in-sample optimism. |
| `--cheap-score` | `same` | How cheap candidates are ranked. `same`: the `--roc-score`, on all rules of the cheap front. `count`: the number of covering rules. |

`count` is the default of `--level1-score` because its null distribution is tighter. With it, weak
single attributes keep their power. With the fitted score, they were lost on noisy data. Only the
test uses this score. The node's reported `auc` is always the AUC of its `--roc-score` score, which
its children are compared against. `tree.jsonl` keeps the tested AUC in `test_auc`.

The fit starts with coordinate descent and ends with projected Newton steps. It stops when the
largest projected gradient is below 1e-9. A node can fall back to the count score. It does so when
the fitted score ranks the training rows worse than the count score by more than 0.005 AUC. `tree.jsonl` records the
fit status of each node (see [tree.jsonl](#treejsonl)).

### Duplicate rules

| Option | Default | Meaning |
|---|---|---|
| `--dedupe` | `rows` | `rows`: rules of a full front that select exactly the same rows are reduced to one, once, after the evolution. QFARM keeps the rule of the earliest epoch, then the one with the fewest conditions, then the one with the best Wilson lower bound. `off`: keep all rules, also on cheap fronts. |
| `--dedupe-cheap` | `on` | `on`: the final fronts of cheap evolutions are reduced the same way, before QFARM scores and ranks them. With count scores, every copy of a rule would count again. `off`: cheap fronts are kept as they are, as in versions before this option. |

### Significance

QFARM keeps a node only if it passes a significance test:

- A node at depth 1 is tested against the random-AUC baseline. Its p-value is adjusted for the
  number of depth-1 tests.
- A deeper node is tested with a one-sided DeLong test against its parent.

| Option | Default | Meaning |
|---|---|---|
| `--alpha-threshold` | 0.05 | The significance level. |
| `--roc-comp` | `c` | Which rules score a child's rows when QFARM compares the child with its parent. `c`: the child's rules only. `cp`: the child's and the parent's rules. `m`: the Pareto front of the child's and the parent's rules. |
| `--rand-auc-cols` | 1000 | The number of random columns in the level-1 empirical AUC baseline. |

With `c`, the child's rules alone must beat the parent's rules. In the authors' study, `m` let noise
attributes into the tree.

Do not rely on the p-values under `cp`. With `cp`, the child's score comes from the parent's and the
child's rules together, a model that contains the parent's. On the rows it was fitted on, this model
almost never scores below the parent. DeLong treats both scores as fixed, so the p-values are too
small and noise attributes pass easily. Use `c` when the p-values matter.

### Settings in the logs

QFARM writes all settings of a run to the metadata line of `log.jsonl` and to `tree.jsonl`.
`validate` restores them from `log.jsonl`.

### Full example

This command sets every `search` option to its default value. The exceptions are the required
options and `--excl-cols`. For an absolute range, use `--rhs-range LO,HI` instead of
`--rhs-range-percentile`. For a fixed stop limit, use `--stop-std-fixed VALUE` instead of
`--stop-std-limit` and `--stop-std-per-pop`.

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
  --cheap-phase evolution \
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

## validate

`validate` re-tests the rule tree of a `search` run on another dataset.

```bash
java -jar qfarm.jar validate \
  --data <path/to.csv> \
  --rules <path/to/log.jsonl>
```

| Option | Default | Meaning |
|---|---|---|
| `--data` | required | The validation dataset. |
| `--rules` | required | The `log.jsonl` of a `search` run. `tree.jsonl` does not work here. |
| `--seed` | the seed of the original run | The seed of the random number generators. |
| `--rhs-from` | `search` | How the target range is set on the validation dataset: `search` or `recompute`. See [Target range and support limits](#target-range-and-support-limits). |
| `--support-from` | `search` | How the support limits are set on the validation dataset: `search` or `scale`. See [Target range and support limits](#target-range-and-support-limits). |
| `--min-support`, `--max-support` | from `--support-from` | Support limits as absolute row counts. When given, they are used as they are, with either `--support-from`. |
| `--spearman-threshold` | 0.2 | The largest allowed `dist` (see below). A node at or above it gets the status `DIST_FAIL`, and its children `PARENT_FAIL`. No node is removed from the results. The value stored in the original `log.jsonl` is not used. |
| `--skip-failed-children` | off | Do not re-run the evolution for a node whose parent or an earlier ancestor failed. Such a node gets `PARENT_FAIL` anyway, so this saves time. Skipped nodes have no AUC, `dist` or plots and are not in the tree outputs. `validation_summary.txt` lists them at the end, and the `tree.jsonl` summary counts them (`skipped_parent_fail`). |
| `--out` | `results` | The folder in which QFARM creates the run folder: `<out>/validation_<name>_<timestamp>/`. |
| `--svg-max-nodes` | 2000 | As for `search`. |

`validate` restores all other settings of the original run from the metadata line of `log.jsonl`.
It ignores settings that the log does not contain or that no longer exist, and uses the current
defaults instead. So it re-runs logs of earlier versions with the current method.

The validation dataset must contain the RHS column and every column that a rule uses. Otherwise
`validate` aborts with `Unknown attribute <name>`. If QFARM drops such a column, for example for an
`NA` cell, `validate` stops and names the column and the reason.

A search that found no rules gives the message "nothing to validate" and exit status 0.

### Target range and support limits

By default, `validate` applies the search's target range and support limits as absolute values.

| Option | Value | Effect |
|---|---|---|
| `--rhs-from` | `search` | The search's absolute bounds are applied as they are. With `--rhs-range-percentile 80,100`, that is the value range of the top 20% of the search data, which can be a different share of the new data. With `--rhs-range 30,MAX`, `MAX` is the largest target value of the search data, so larger targets in the new data count as negatives. |
| `--rhs-from` | `recompute` | The search's own request is applied again to the new data. `--rhs-range-percentile 80,100` takes the top 20% of the new data. `MIN` and `MAX` stand for the extremes of the new data. Plain numbers stay as they are. |
| `--support-from` | `search` | The search's `--min-support` and `--max-support` row counts are applied as they are. |
| `--support-from` | `scale` | The search's counts are multiplied by the ratio of validation rows to search rows, and rounded. For example, `--min-support 30` on 600 search rows becomes 15 on 300 validation rows. A maximum of at least the search's row count means "no limit" and stays. |

Use `--rhs-from search` to test the same target values. Use `recompute` to test the same target
definition, for example "the top 20%", on data with a different target distribution. `recompute`
and `scale` need a `log.jsonl` that records how the range was given and the search's row count. With
the log of an older version, they stop with a message.

### What validation tests

Validation does not re-score the original intervals. For every node, it re-runs the evolution for
the same attribute set on the new dataset, with the target range from `--rhs-from`. It then repeats the significance test of the node (see
[Significance](#significance)). Finally it measures how far the new intervals lie from the original
ones; this distance is `dist`.

A node is `OK` when its attribute combination is significant again and its ranges sit in roughly
the same place. The other statuses are `MISSING`, `DIST_FAIL`, `ROC_FAIL` and `PARENT_FAIL`.

At depth 1, the p-value is adjusted with Bonferroni for the number of depth-1 nodes validated. These
are the tests that actually run on the new data. `search` divides by the number of depth-1
candidates that it evolved, so the two adjusted p-values can differ for the same AUC. Below depth 1,
the one-sided DeLong p-value against the parent is not adjusted.

### Example

```bash
java -jar qfarm.jar validate \
  --data data.csv \
  --rules results/previous_run_<timestamp>/log.jsonl \
  --min-support 5 \
  --max-support 500 \
  --spearman-threshold 0.20
```

---

## analyze

`analyze` post-processes a finished `search` or `validate` run. It reads the run's `tree.jsonl` and
the dataset that the run used. A tree without nodes gives the message "nothing to analyze". `analyze`
computes five things:

1. **Scores.** For every node, the score of each row is the number of the node's own rules that
   cover it. The intervals are closed, with exact bounds. `analyze` recounts the TP and FP of every
   rule and checks them against `tree.jsonl`. The node AUC in `node_check.csv` (`auc_node_rules`)
   uses the node's own score, so it matches the stored `auc`. With `--roc-score fitted` and
   `--roc-comp c`, that is the sum of the rules' `weight`s, otherwise the count. `auc_score` says
   which one, and `auc_count` is always the count AUC.
2. **Pairwise agreement** between all pairs of nodes, per class. The positive class is inside the
   RHS range, the negative class outside. Agreement is measured at two operating points:
   `score >= --flag-score-min`, and the top `--flag-top-frac` of rows. The metrics are Jaccard,
   positive and negative specific agreement, disagreement, Cohen's kappa, Yule's Q, double fault,
   McNemar p, Kendall tau-b and Spearman.
3. **Null calibration.** Each metric is compared with its independence null. The null is exact
   hypergeometric for Jaccard and kappa, and analytic for Spearman and Kendall. `analyze` computes
   Benjamini-Hochberg q-values per class and draws heatmaps of `--heatmap-metric`.
4. **Row clustering.** The rows of `--row-class` are clustered hierarchically on their
   transformed node scores. k is chosen by silhouette. Small clusters become outliers, and Hennig's
   bootstrap measures stability.
5. **Node clustering** per class, on `1 - Spearman` or on Jaccard distance. `analyze` reports the
   cophenetic correlation, bootstrap co-clustering and the ARI.

```bash
java -jar qfarm.jar analyze \
  --tree results/<run_name>/tree.jsonl \
  --data data.csv
```

The dataset must be the one that the run used. `analyze` checks this by the class counts. A
different file hash gives only a warning. Results go to `results/<run_name>/analysis/`, unless you
give `--out DIR`.

Earlier versions named `--row-class`, `--row-transform`, `--row-linkage` and `--row-bootstraps`
`--donor-class`, `--donor-transform`, `--donor-linkage` and `--donor-bootstraps`. The old names
still work.

| Option | Default | Meaning |
|---|---|---|
| `--flag-score-min` | `1` | A node flags a row if the row's score is at least this. |
| `--flag-top-frac` | `0.1` | Flag the top fraction of all rows per node, ties included. `0` uses `--flag-score-min`. A score of 0 is never flagged. |
| `--heatmap-metric` | `spearman` | `spearman`, `kendall_tau_b`, `kappa` or `jaccard`. |
| `--fdr` | `0.05` | The significance level after Benjamini-Hochberg. |
| `--leaves-only` | off | Null calibration on leaf nodes only. |
| `--node-metric` | `spearman` | Node distance: `spearman` (raw scores) or `jaccard` (flags). |
| `--node-linkage` | `average` | The linkage of node clustering: `average` or `ward`. |
| `--node-bootstraps` | `200` | Bootstrap resamples of the rows for node clustering. |
| `--row-class` | `positive` | The class whose rows are clustered: `positive`, `negative`, `both` or `none`. |
| `--row-transform` | `log1p_z` | `log1p_z`, `z` or `rank_z`, applied per node before row clustering. |
| `--row-linkage` | `ward` | The linkage of row clustering: `ward` or `average`. |
| `--row-bootstraps` | `50` | Bootstraps for the stability of the row clusters. |
| `--row-float` | off | Store the row distances as 4-byte floats instead of 8-byte doubles. This halves the memory. The distances keep about 7 significant digits, so in rare near-ties the clusters can differ slightly. |
| `--row-max` | `0` (all) | If a class has more rows than this, cluster a random sample of this many, seeded by `--seed`. The row cluster files then list only the sampled rows. |
| `--min-cluster-size`, `--min-cluster-frac` | `20`, `0.02` | Row clusters smaller than `max(size, frac * n)` become outliers (cluster 0). |
| `--k-min`, `--k-max`, `--k` | `2`, `8`, none | The range of cluster counts to try, or a fixed k. |
| `--seed` | `0` | The seed for the bootstraps. |

Row clustering keeps half a row-by-row distance matrix in memory, plus one working copy while it
clusters. That is about `8 bytes * n^2` in total, or `4 bytes * n^2` with `--row-float`. For 20,000
rows it is about 3.2 GB. If the Java heap is too small, `analyze` skips row clustering of that class
with a message and runs the rest. Use `--row-max`, `--row-float` or a larger heap
(`java -Xmx8g -jar ...`).

```
analysis/
├── scores/scores.csv, rule_check.csv, node_check.csv
├── pairwise_agreement.csv
├── flag_rates.csv, null_calibrated.csv
├── <metric>_heatmaps.png / .svg
└── clustering/
    ├── row_k_selection_<class>.csv, row_clusters_<class>.csv,
    │   row_cluster_profiles_<class>.csv / .png / .svg
    └── node_distance_<class>_<metric>.csv, node_coclustering_<class>_<metric>.csv,
        node_clusters_<metric>.csv, cluster_summary_<metric>.csv,
        node_dendrogram_<class>_<metric>.png / .svg
```

---

## Output files

`search` and `validate` write their results to a directory of the run. `check` writes nothing.

```
results/<run_name>_<timestamp>/
├── validation_summary.txt          (validate only)
├── final_rules_summary.txt
├── final_rules_table.csv
├── tree.jsonl
├── representative_rules_table.tsv
├── log.jsonl
├── full_tree.dot                   (trees up to --svg-max-nodes nodes)
├── full_tree.svg                   (trees up to --svg-max-nodes nodes, needs Graphviz)
└── front_plots/
```

| File | Content |
|---|---|
| `validation_summary.txt` | The main validation report: the ROC p-value, `dist` and status of each node, the coverage bars, and a comparison with the original run for `DIST_FAIL` nodes. |
| `final_rules_summary.txt` | The tree of nodes, each an attribute combination, with its p-value (see [Significance](#significance)), its AUC and a coverage bar per attribute. |
| `final_rules_table.csv` | The nodes and their metrics as a table. The `plots` column holds the coverage bars. For `validate`, two columns follow `auc`: `status`, the node's verdict as in `validation_summary.txt`, and `dist`. Both are empty on the `START` row. |
| `representative_rules_table.tsv` | A selection of representative rules from the fronts of the leaf nodes only, with an `epoch` column. A node with children is not in this file, even when it is significant or validated `OK`. Every node is in `final_rules_table.csv` and `tree.jsonl`. `pValue` to `covariance` are the node's DeLong test against its parent. The last columns, `nodeAuc`, `randomAucP` and `randomAucPAdjusted`, are filled only for depth-1 nodes. A missing value is an empty cell. |
| `log.jsonl` | A JSON Lines log of each step. The first line holds the settings of the run. `validate` reads this file. |
| `tree.jsonl` | A machine-readable export of the rule tree and all rules. See [tree.jsonl](#treejsonl). |
| `full_tree.dot`, `full_tree.svg` | The rule tree as a Graphviz graph and as a picture. See [Tree picture](#tree-picture). |
| `front_plots/` | One HTML plot of the Pareto front per node. |

### Epochs in the outputs

- **Coverage bars** in `final_rules_summary.txt`, `final_rules_table.csv` and `full_tree.svg`: each
  attribute has one bar. Each bin is coloured by the epoch whose rules cover it: epoch 1 blue, 2 red,
  3 green, 4 orange. Rules of several epochs blend their colours by share, so half epoch 1 and half
  epoch 2 is purple. `final_rules_summary.txt` and `full_tree.svg` start with a colour legend.
- **Text files** use 256-colour ANSI codes. Read them with `cat` or `less -R`. An editor shows the raw
  codes, unless an ANSI plugin with 256-colour support is installed. The labels in `log.jsonl` stay
  plain, because `validate` reads them.
- **Front plots** (`front_plots/*_pf.html`) show the epoch by the marker shape: circle 1, triangle 2,
  square 3, diamond 4. The tooltip also shows the `epoch`.
- **Rules** carry their epoch in `representative_rules_table.tsv` and in `tree.jsonl`.

### Tree picture

QFARM draws `full_tree.dot` and `full_tree.svg` only when the tree has at most `--svg-max-nodes`
nodes. Graphviz takes very long on large trees, and the picture cannot be read anyway. Above the
limit, QFARM leaves out both files with a message and writes all other outputs.

QFARM draws the picture last, after all other result files. If Graphviz is missing or fails, QFARM
still writes `full_tree.dot` and skips `full_tree.svg` with a warning. Draw it later with
`dot -Tsvg full_tree.dot -o full_tree.svg`. The epoch colours are then missing.

The root is blue and a node that is not significant is red. Significant nodes go from light to
orange by their AUC. The tooltip of a node shows its AUC and p-value.

### tree.jsonl

`tree.jsonl` holds the retained rule tree and the rules on every node's Pareto front, at full
precision. `search` and `validate` write it. It is JSON Lines, one record per line, like `log.jsonl`.
Doubles are written with Kotlin `Double.toString`, so they round-trip exactly. Non-finite values are
strings, for example `"NaN"`. The schema version is 12. Schema 12 added `cheap` to the nodes,
`cheap_scan` to the metadata and `cheap_scans` to the summary. Schema 11 dropped `delta_area` and
`total_area`, added `test_auc`, and reports the `--roc-score` AUC as `auc` at depth 1 too.

**Metadata record** (`"type": "metadata"`, the first line):

| Field | Content |
|---|---|
| `schema_version`, `startedAt` | The version of the file and the start time. |
| `qfarm_version`, `qfarm_commit`, `qfarm_dirty` | The version and build number of the jar, the git commit it was built from, and whether it was built with uncommitted changes. QFARM reads them from the running jar. They are `null` when the jar was built without git, or when QFARM runs from class folders. |
| `validation_of` | The name of the validated run. Only `validate` writes it. |
| `parameters` | All hyperparameters. |
| `stop_criterion`, `multimodality`, `final_front`, `dedupe`, `cheap_scan` | The settings of the stop criterion, the online epochs, the row scores, the duplicate rules and the cheap phase. |
| `rhs` | `attribute`, `lo`, `hi`, and `given`: the `--rhs-range` or `--rhs-range-percentile` request behind them, when that request was applied to this dataset. |
| `dataset` | `path`, `sha256`, `n_rows`, `columns` in input order, `n_pos`, `n_neg`. |
| `conventions` | A description of every field, written into the file itself. |

**Node record** (`"type": "node"`, one line per node in `final_rules_table.csv`):

| Field | Content |
|---|---|
| `key` | The stem of `front_plots/<key>_pf.html`, for example `X3_AND_X1`: the sanitized attribute names joined by `_AND_`. Some keys get a readable prefix plus `_` and a 12-character hash of the exact names, for example `a_b_AND_q1_5ad3bfbf2750`. This happens when the key is longer than 200 characters, or when a name sanitizes to nothing or to the name of another column, ignoring case (`a b` and `a_b`). Match nodes by `key` and `parent_key`, or by `attributes`. Do not rebuild keys from names. |
| `nID` | The id in `final_rules_table.csv`. |
| `parent_key` | The parent's key. `null` at depth 1. |
| `depth`, `attributes`, `children` | The attributes are in the order they were added. |
| `test` | `random_auc_baseline` at depth 1, `delong` otherwise. |
| `auc`, `parent_auc` | The AUC of the node's `--roc-score` score, at every depth, and of its parent. |
| `delong` | `z`, `p_one_sided`, `p_two_sided`, `var_parent`, `var_child`, `covariance`. |
| `test_auc` | Depth 1: the AUC that the random-baseline test used (see `--level1-score`). |
| `random_auc_p`, `random_auc_p_adjusted` | The p-values of the level-1 test. |
| `n_rules`, `createdAt` | |
| `evolution` | The node's full evolution: `phase`, `population_size`, `max_generations` (cap per epoch), `generations` (total over the epochs), `epochs_run`, `seconds`, `evolve_seconds`, `stop_generation` (epoch 1), `dedupe_final_removed`. |
| `final_front` | The score, the intercept and the fit status: `fit_converged`, `fit_kkt`, `fit_fallback`. `null` with `--roc-score count`. |
| `validation` | Only `validate` writes it: `status`, `distance` and `distance_threshold`. The status is the verdict as in `final_rules_table.csv`. |
| `cheap` | How the cheap phase ranked the node's attribute among its siblings: `phase`, `auc`, `rank` (1 is best), `candidates`, `seconds`, `epochs_run`, `epochs_kept`. With `--cheap-phase scan` also `boxes` (each with `epoch`, `support`, `positives`, and `lo` and `hi` per attribute) and `boxes_evaluated`. |
| `rules` | The node's final Pareto front (see below). |

**Rule** (an item of `rules`):

| Field | Content |
|---|---|
| `rule_id`, `support`, `confidence`, `tp`, `fp`, `tn`, `fn` | |
| `objectives` | The NSGA-II fitness, `[support, confidence]`. |
| `conditions` | A list of `attribute`, `kind` (`numeric` or `discrete`), `lo`, `hi`, `p_lo`, `p_hi`. `p_lo` and `p_hi` are the gene's percentile positions in [0, 1]. QFARM interpolates `lo` and `hi` from them. |
| `epoch` | The epoch that found the rule. |
| `weight` | The rule's logistic weight, with `--roc-score fitted`. |

**Summary record** (`"type": "summary"`, the last line):

| Field | Content |
|---|---|
| `runName`, `totalRuntimeSeconds`, `finishedAt` | |
| `evolutions` | The count, generations and seconds, summed per phase, CHEAP and FULL. |
| `epochs` | For full evolutions: how many ran an extra epoch and kept it, the cap hits, the coverage tests and how many of them said go. |
| `epochs_cheap` | The same for cheap evolutions, or for the cheap scans with `--cheap-phase scan`. |
| `cheap_scans` | The count and the summed seconds of the cheap scans. |

**Conventions.** Rule conditions and the RHS label use closed intervals: `lo <= x <= hi`. QFARM drops
rows with a NaN RHS when it loads the dataset. ROC curves are not stored. You can rebuild them from
the rules:

- A node's ROC score for a row depends on `final_front.score`. `FITTED` is the sum of the `weight` of
  the rules that cover the row. `COUNT` is the number of these rules. `GAIN` is the confidence of the
  covering rule with the smallest support. A `1e-6` tolerance applies on the bounds.
- Which rules count depends on `parameters.rocComparison`. `CHILD` uses the node's rules.
  `CHILD_PLUS_PARENT` adds the parent's rules. `MERGE` uses the Pareto front of both.
- Under `MERGE` with online epochs, only the epoch-1 rules of the parent and the child are merged
  into one Pareto front. The epoch-2-and-later rules of both are added unfiltered, because they cover
  other regions. Node labels are built the same way.

---

## Development

### Run without rebuilding the JAR

Add the `application` plugin to `build.gradle.kts`:

```kotlin
plugins {
    application
}

application {
    mainClass = "org.jetbrains.bio.qfarm.MainKt"
}
```

Then run a command through Gradle:

```bash
./gradlew run --args="check --data data.csv"
./gradlew run --args="search --data data.csv --rhs y --rhs-range 21.4..30.0"
./gradlew run --args="validate --data data.csv --rules results/previous_run/log.jsonl"
```

### Tests

```bash
./gradlew test
```

### Repository structure

The sources are in `src/main/kotlin/org/jetbrains/bio/qfarm/`:

```
Main.kt, *Command.kt   CLI entry point and the check / search / validate / analyze commands
params/                hyperparameters, stop, multimodality, row-score and duplicate settings
core/                  genes, chromosomes, mutation, support constraint
evolution/             NSGA-II runs, rule-tree search (search/), stop criterion (stopping/),
                       online epochs and coverage test (coverage/), row scores and fitted
                       weights (selection/), duplicate rules (dedupe/)
evaluation/            k-d tree rule counting, metrics, random-AUC baseline, cheap box scan (scan/)
statistics/delong/     DeLong test
compare/               label comparison used by validate (smoothed Spearman)
output/                result files: fronts, logs, tree, tree.jsonl export
visualization/         Pareto-front and ROC plots
analyze/               the analyze command
logger/, util/         progress output, dataset loading, helpers
```

Runs and analyses of earlier versions are on the branch `feature/multimodality-solution-WIP`. They
include the old settings, the rejected options and the stop-criterion logging.

### Contributing

1. Fork this repository.
2. Create a feature branch: `git checkout -b feature/my-feature`.
3. Commit your work.
4. Push your branch: `git push origin feature/my-feature`.
5. Open a pull request.

---

## License

MIT, see [LICENSE](LICENSE).
