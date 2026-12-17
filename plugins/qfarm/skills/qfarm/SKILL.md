---
name: qfarm
description: Mine quantitative association rules (A∈[a1,a2] ∧ B∈[b1,b2] → target∈[t1,t2]) from a CSV/TSV with the QFARM engine (qfarm.jar) run locally with java, and validate them on a second dataset. Use when the user asks which feature ranges explain high/low values of a numeric column, wants QFARM rules, wants to tune QFARM parameters, or wants to validate a QFARM run.
---

# QFARM via the local jar

QFARM fixes a numeric target column and a range (e.g. its top 10%). NSGA-II then grows a tree of
rules whose antecedent ranges best separate in-range rows from the rest, and keeps only nodes that
significantly improve on their parent. Everything runs locally; no data leaves the machine.

## 1. Get the jar

Needs **Java 21 or newer**. Older Java fails at startup with `LinkageError` /
`UnsupportedClassVersionError`. `graphviz` (`dot`) is optional; it is only used for `full_tree.svg`.

```bash
mkdir -p ~/.qfarm && cd ~/.qfarm
curl -fL -o qfarm.jar \
  "https://teamcity.jetbrains.com/guestAuth/app/rest/builds/buildType:BioLabs_QFarm,number:32/artifacts/content/qfarm-0.1.32.jar"
shasum -a 256 qfarm.jar   # 0.1.32: 9769ae1d009a2ce29330af63f45f85fcfd2d4e7af2795623cab5826bdb7d6630
# Wrapper script. The locale flags stop the text reports printing 0,95 for 0.95.
printf '#!/bin/sh\nexec java -Duser.language=en -Duser.country=US $QFARM_JAVA_OPTS -jar "$HOME/.qfarm/qfarm.jar" "$@"\n' > qfarm
chmod +x qfarm
```

To get a newer build from `main`, find the latest build number and artifact name, then use them in the URL above:
`curl -s -H 'Accept: application/json' 'https://teamcity.jetbrains.com/guestAuth/app/rest/builds/buildType:BioLabs_QFarm,status:SUCCESS,count:1?fields=number,artifacts(file(name))'`.
These instructions were verified on 0.1.32. On a newer build, check `java -jar qfarm.jar search --help`.

## 2. Run it

The engine writes to `./results/<name>_<timestamp>/`. Pass `--out <dir>` to `search` or `validate`
to write the run folder into another directory.

**a. Check first, always** (takes seconds):
```bash
~/.qfarm/qfarm check --data data.csv --rhs y --rhs-range-percentile 90,100
```
- It prints per-column quantiles, the resolved target range, `Positive labels: k / n` and
  `STATUS: READY|WARNING|ERROR`.
- Do not search on `ERROR`. `WARNING` is searchable.
- **Remove columns that are not real predictors before the search**: sample or patient IDs, row
  indices (e.g. `Unnamed: 0` from pandas), dates of entry, and leaky proxies of the target (a column
  derived from it, such as an age group when the target is age). Pass them to `--excl-cols`. `check`
  warns about ID-like columns (name `id` / `*_id` / `*ID`, or whole numbers that differ in every
  row), but only you can spot a leaky proxy: read the column list. An ID left in can give rules that
  look significant and even validate.
- **If positive labels are 0 or n, do not search.** A range matching no rows, or every row, leaves
  no AUC to compute; `check` reports it as an `ERROR` and `search` stops with the same message.
- **Read `Positive labels: k / n` and tell the user when the smaller class is small** (`check` warns
  below 20 rows). With few positives the tests have little power: real attributes are missed, and an
  empty or small tree does not mean there is no signal. Suggest more rows or a wider target range
  before searching. The same holds for a validation dataset.
- The target range is closed (`lo ≤ y ≤ hi`). On a target with many ties, `90,100` can label far more
  than 10% of rows, because every row equal to the cut-off value is included. Read `k / n`.
- Input can be `.csv`, `.tsv`, `.csv.gz` or `.tsv.gz`.
- Non-numeric columns are ignored, and a text token such as `NA` makes its whole column non-numeric.
  `check` warns about each such column, with the first bad value and its data row.
- A missing value in a predictor column is an `ERROR` in `check` (with `--rhs`), and `search` stops on
  it before the search starts, naming the columns and the first rows. Drop those rows, or
  `--excl-cols` the columns. Rows with a missing target are dropped automatically.

**b. Search.** Use these defaults unless the user asks otherwise. Always pass the second line:
`--max-first-children` and `--max-children` override the engine's own defaults.
```bash
~/.qfarm/qfarm search --data data.csv --rhs y --rhs-range-percentile 90,100 --name myrun \
  --max-depth 2 --max-first-children 3 --max-children 3 \
  > myrun.console.log 2>&1
```
Runs take seconds to hours. Run long ones in the background and read progress from the console log
(`grep -E 'Progress|Time left' myrun.console.log | tail -2`). To cap resources, set e.g.
`QFARM_JAVA_OPTS="-Xmx8g -XX:ActiveProcessorCount=4"`.

**c. Validate** the rules on another dataset:
```bash
~/.qfarm/qfarm validate --data validation.csv --rules results/myrun_<ts>/log.jsonl > myrun.val.log 2>&1
```
- Output goes to `results/validation_myrun_<ts>/validation_summary.txt`.
- All settings of the original run are restored from `log.jsonl`. Settings that an older log lacks
  take the current defaults, so validating an older run uses the current method.
- Pass `log.jsonl`, **not** `tree.jsonl`. On a `tree.jsonl` the engine stops with
  `Cannot read …/tree.jsonl: this is a tree.jsonl; validate needs the run's log.jsonl: …/log.jsonl`.
  Jars up to 0.1.32 print a Kotlin serialization error instead.
- The validation CSV must contain the target column and **every column that appears in a rule**,
  as numeric columns. Otherwise `validate` stops and names the columns. Either fix the columns, or
  re-run the search with `--excl-cols` set to the columns the validation set lacks.
- By default the target range and the support limits are the search's absolute values. When the
  validation data is distributed differently or has a different size, pass `--rhs-from recompute`
  (the search's percentile or `MIN`/`MAX` request is applied to the validation data) and
  `--support-from scale` (support limits keep the same share of the rows).
- Each node's verdict is in the `status` and `dist` columns of the validation run's
  `final_rules_table.csv` and in its `tree.jsonl`; no need to parse `validation_summary.txt`.
- See §4 for what validation actually tests; it is **not** a re-scoring of the original intervals.

## 3. How the engine works (the mental model behind every parameter)

Knowing these seven facts makes the parameters predictable.

1. **A rule is a box in quantile space.** Each condition is stored as a quantile interval
   `[pLeft, pRight]` of its column (0 = min, 1 = max) and mapped to real values by interpolating the
   sorted column. So "width" always means *share of rows on that column*, not units of the column.
   Columns with ≤16 distinct values are treated as discrete. A bound that falls inside a run of tied
   values covers the whole run, so a narrow quantile interval can still select, say, 40% of the rows.
2. **Every evolution optimises one fixed attribute set.** NSGA-II maximises two objectives:
   **support** (rows matching the antecedent, whatever their target) and **confidence** (share of those
   rows inside the target range). The result is a Pareto front, from broad, impure rules to narrow,
   pure ones. A node in the tree is that whole front (over all its epochs, fact 7), not a single rule.
3. **Mutation is the only variation operator; there is no crossover.** Each interval's centre moves
   by `N(0, std-mutation)` in quantile units, and its width is scaled by `1 + N(0, 0.2)` (fixed),
   clipped to `max-width`. A child evolution is **seeded with the parent's front** (the parent's
   intervals plus a random interval for the new attribute), padded with random rules. The parent's
   intervals keep mutating, so a child's range on a parent attribute can differ from the parent's.
4. **Tree growth is a beam search.** For each node being expanded (every node shallower than
   `max-depth`):
   1. A **cheap** evolution runs for *every* remaining column.
   2. The top-k by AUC (`--cheap-score`, by default the fitted score of fact 6) are kept, with k = `max-first-children` at the root and `max-children` elsewhere.
   3. Each kept column gets a **full** evolution.
   4. A significance filter runs; the survivors become children, which are explored in descending AUC.
   - `max-children` is a cap on **candidates tested**, not a target: a node often has fewer children.
   - Screening ranks by raw AUC, not by gain over the parent. A strong column the parent doesn't
     need can take a beam slot and then fail the test.
5. **Siblings exclude each other (set enumeration).** Once child A is explored, A is unavailable to
   every later sibling and its subtree, so `{A,B}` appears only under A and never under B. If an
   attribute is missing under a node, an earlier sibling (or ancestor sibling) may already have
   used it. Do not read that as "no interaction".
6. **A node's AUC comes from fitted rule weights.** After the evolution, rules that select exactly
   the same rows are reduced to one (`--dedupe rows`). Every remaining rule gets a non-negative
   weight from a logistic regression on the rule indicators (`--roc-score fitted`). A row's score is
   the sum of the weights of the rules covering it, and AUC ranks rows by that score against the
   target labels. So a node gains nothing from having more or duplicated rules, only from rules that
   separate better. Often about half the rules get weight 0. Exception: the depth-1 test against
   random columns scores rows by the number of covering rules (`--level1-score count`), which keeps
   power for weak single attributes.
7. **Every evolution runs online epochs.** One front of nested boxes usually covers one region of
   positives, so it misses the other end of a U-shaped attribute or a second blob. After each epoch:
   1. A coverage test asks whether a significant region of positives is still unexplained.
   2. If so, the unexplained positives are up-weighted and the worst third of the population is
      replaced by rules inside that region. The same population then continues as a new epoch.
   3. The epoch's rules count only if their confidence (Wilson lower bound) beats the base rate, and
      the epoch is kept only if it raises the node's AUC by at least 0.005.
   - The cap is `--max-epochs` (4) for full evolutions and `--max-epochs-cheap` (2) for cheap ones.
     Nodes with more than 3 attributes run one epoch.
   - Each rule records its `epoch`. A node can therefore hold two separate ranges of one attribute,
     and the coverage bars are coloured by epoch (§4).

**Cost.** Expansions = root + all nodes shallower than `max-depth`. For depth 2 that is `1 + F`
expansions (F = surviving root children, ≤ `max-first-children`). Each expansion costs roughly
`(#columns) × cheap + k × full`. Every extra depth level multiplies the number of expansions by up
to `max-children`. On wide data (thousands of columns), cheap evolutions dominate the runtime. On
narrow data, full evolutions dominate. Evolutions run in parallel across columns. Each extra epoch
continues an evolution under the stop criterion. On wide data where the coverage test often fires,
cheap epochs can double the cheap phase; `--max-epochs-cheap 1` turns them off.

### 3.1 Target definition

| Flag | Default | Intuition |
|---|---|---|
| `--rhs` | — | Target column (numeric). |
| `--rhs-range-percentile` | — | `lo,hi`, numbers 0–100; fractions work (`90.5,100`). `90,100` = "top 10%". The quantile is converted to an absolute value once, and that value is what gets stored and reused by `validate` (`validate --rhs-from recompute` takes the quantile of the validation data instead). |
| `--rhs-range` | — | Absolute range `lo,hi`. `MIN`/`MAX` stand for the column's extremes, e.g. `4.0,MAX`. Use it when the threshold has a meaning in the domain, for example a fixed limit. Give exactly one of the two range flags. |
| `--excl-cols` | — | Comma-separated columns kept out of rules: IDs, row indices, leaky proxies of the target (a column derived from y finds a trivial perfect rule and crowds out everything else), and columns the validation set lacks. |
| `--name` | `test_run` | Prefix of the results directory. A `/` creates subfolders: `tuning/run1` writes to `results/tuning/run1_<ts>/`. |
| `--seed` | 42 | Seeds every evolution (derived from seed + attribute set) and the null. Evolutions are parallel, so the same seed can still give slightly different trees. To judge stability, re-run with 2–3 seeds rather than trusting one tree. |

Size of the positive class: AUC and DeLong need enough positives. With fewer than ~30 positive rows
the tests are noisy and depth-2 nodes rarely pass. Widen the range (e.g. `80,100`) rather than deepen
the tree. Asking for "low values" is just `0,10`.

### 3.2 Rule shape constraints

| Flag | Default | Intuition |
|---|---|---|
| `--max-width` | 1.0 | Largest share of a column's rows one condition may span (quantile width). **1.0**: a condition may become the full range, i.e. effectively drop out. The child front can then contain parent-like rules, which makes the parent comparison fair, but you must filter rules whose ranges are near-full (see "Representative rules"). **< 1.0**: every attribute of a node is forced to be really constrained. One-sided conditions broader than the width can't be expressed: at 0.8, `X ≤ 85th pct` is impossible. Below depth 1, children can then rank below their parent for reasons unrelated to the new attribute, so the tree gets fewer children (the engine prints a warning under `--roc-comp c`). Use 0.3–0.5 when the user wants narrow "sweet spot" ranges, preferably at `--max-depth 1`. Discrete columns can exceed the width because of ties (fact 1). |
| `--min-support` | 1 | Fewest rows a rule's antecedent may match. **The most useful overfitting guard.** At 1, the pure end of each front is a handful of rows with confidence 1.0, and these inflate AUC on the search set and fail validation. A sensible floor is ~1–2% of n, or ≥ 10–20 rows. It also narrows the random-AUC null, which keeps the comparison fair. |
| `--max-support` | 1 000 000 | Most rows a rule's antecedent may match. Lower it (e.g. 2–5 × #positives) to drop the broad, low-confidence end of the front and focus on enriched pockets. |

Support is an **absolute row count**. When the validation set has a different size, use
`validate --support-from scale` (same share of the rows) or pass `--min-support`/`--max-support`
(it otherwise reuses the search values).

### 3.3 Tree size and significance

| Flag | Default | Intuition |
|---|---|---|
| `--max-depth` | 2 | Max conditions per rule. 1 = single-feature ranges only (fast, good first pass on wide data). 2 = pairwise. 3+ = only with lots of rows (thousands) and few columns: each level splits the positives further, and the cost multiplies by up to `max-children`. |
| `--max-first-children` | 3 (engine 4) | Root beam: how many single features get a full evolution and a test. Raise it (5–10) when the user wants a broad survey of which features matter. It also multiplies the depth-1 Bonferroni factor (below). |
| `--max-children` | 3 (engine 1) | Beam below the root: refinements tested per node. 1 gives a single greedy chain per root feature. 3–5 explores alternatives. |
| `--alpha-threshold` | 0.05 | Significance level for keeping a node. **Depth 1**: empirical p against the random-column null (count scores, fact 6), **Bonferroni × `max-first-children`** (the candidates actually tested, not all columns). **Depth ≥ 2**: raw one-sided DeLong p (child AUC > parent AUC), **no multiplicity correction**. On large n, DeLong detects tiny AUC gains, so lower alpha (0.01–0.001) to keep only meaningful refinements. |
| `--roc-comp` | `c` | Which rules score the child's rows when it is compared with its parent. **`c`**: the child's own rules alone must out-rank the parent's. The child is seeded with the parent's front and, at `--max-width 1.0`, can keep parent-like rules, so the test asks whether the new attribute adds ranking power. Recommended. **`cp`**: the parent's and child's rules are scored together (weights refitted). Lenient: any extra informative feature stacked on the parent passes. **`m`**: Pareto front of the merged parent+child epoch-1 rules, plus the epoch-2+ rules of both. In the engine authors' study it let noise attributes into the tree. |
| `--rand-auc-cols` | 1000 | Size of the depth-1 null. Each null draw shuffles the labels and takes the **best possible window of consecutive rows for every support size**, i.e. an ideal interval optimiser on a pure-noise column, then scores that front like a real one. So the null is optimistic (conservative per column). The smallest adjusted p is `max-first-children / (rand-auc-cols + 1)`. Keep `rand-auc-cols ≥ max-first-children / alpha`, or the tree is **empty by construction** (e.g. F=5, α=0.01 ⇒ ≥ 500). It is cheap; don't cut it below ~100. |

Caveat on depth 1: screening picks the best of *all* columns, but the correction only counts the
few tested. On very wide data with weak signal, depth-1 p-values are therefore optimistic. The
exhaustive-window null partly offsets this. Trust validation more than in-sample p.

### 3.4 Evolution effort

| Flag | Default | Intuition |
|---|---|---|
| `--evo-cheap-pop` / `--evo-cheap-gen` | 200 / 100 | Screening evolution, run for every remaining column at every expanded node. Only its AUC ranking matters, so it can be rough. Pop must be ≥150 (the early stop is unsafe below that). Use 150 on very wide data, where this phase dominates. |
| `--evo-full-pop` / `--evo-full-gen` | 500 / 500 | Thorough evolution for the beam. Its front becomes the node and seeds the children. A bigger pop gives a denser front (more rules, smoother coverage bars). Raise it for depth ≥ 3 or many columns per rule; 300 is fine for quick runs. |
| `--stop-window` | 40 | Each evolution stops once *d* (the largest crowding distance on its first front, i.e. the biggest gap along the front) has been stable for this many generations, so `*-gen` values are only caps. It is also the minimum number of generations. Smaller = faster, less converged. |
| `--stop-std-limit` / `--stop-std-per-pop` | 0.02 / 7.0 | Stop when std(*d*) over the window ≤ max(limit, per_pop / pop): 0.035 at pop 200, 0.023 at 300, 0.02 from 350. Larger = earlier stop. |
| `--stop-std-fixed` | — | One fixed tolerance instead of the formula. Cannot be combined with the two above. |
| `--prob-mutation` | 0.75 | Chance an interval is perturbed in an offspring. It is high because mutation is the only operator. Rarely changed. |
| `--std-mutation` | 0.02 | Step size of an interval's centre, in quantile units (0.02 = shift by ~2% of rows). Raise it (0.05) on noisy, rugged data where fronts look stuck. Lower it (0.01) on large n when you want finely placed bounds. |

`tree.jsonl` reports per node how many generations each evolution ran. If many evolutions hit the
`*-gen` cap instead of stopping early, raise the cap or the population.

| Flag | Default | Intuition |
|---|---|---|
| `--max-epochs` | 4 | Cap on epochs per full evolution (fact 7). 1 = one front per node, as in older versions. |
| `--max-epochs-cheap` | 2 | Cap on epochs per cheap evolution. Lets attributes whose positives sit in several regions rank better in screening. Use 1 on wide data when the cheap phase is slow. |

The `summary` line of `tree.jsonl` counts epochs run, kept and cap hits (`epochs`, `epochs_cheap`).

### 3.5 Row scores and duplicate rules

Rarely changed; the defaults are the engine's recommended method.

| Flag | Default | Intuition |
|---|---|---|
| `--roc-score` | `fitted` | Row score for AUC, DeLong and the parent comparison. `fitted`: sum of the logistic weights of the covering rules (fact 6). `count`: number of covering rules (rewards nodes for merely having more rules). `gain`: confidence of the most specific covering rule. |
| `--fit-ridge` | 0.001 | Ridge of the logistic fit. |
| `--level1-score` | `count` | Score of the depth-1 random-AUC test. `same` uses `--roc-score`; it loses weak single attributes on noisy data. |
| `--cheap-score` | `same` | How cheap candidates are ranked: `same` (`--roc-score`) or `count`. |
| `--dedupe` | `rows` | Rules of a full front that select exactly the same rows are reduced to one (earliest epoch, then fewest conditions, then best Wilson bound). `off` keeps all. |
| `--svg-max-nodes` | 2000 | `full_tree.dot`/`.svg` are drawn only for trees up to this many nodes. 0 = never, -1 = always. Also a `validate` flag. |

### 3.6 Validate-only flags

| Flag | Default | Intuition |
|---|---|---|
| `--min-support` / `--max-support` | from the run | Override the stored support limits. Scale them to the validation set's size. |
| `--spearman-threshold` | 0.2 | Max allowed `dist` (see §4). 0.2 ⇔ the coverage-bar shapes must correlate at ρ ≳ 0.6. Higher = more lenient. |
| `--seed` | from the run | Seed for the re-evolution. |

### 3.7 Recipes

- **Slow search?** Lower `max-children`, `max-first-children` and `max-depth` first, then
  `evo-full-pop`/`-gen` or `stop-window`. On thousands of columns, use `--evo-cheap-pop 150` and
  `--max-epochs-cheap 1`, start
  with `--max-depth 1` to find the relevant features, then re-run at depth 2 with the irrelevant
  columns `--excl-cols`'d.
- **Empty tree?**
  - Check `rand-auc-cols ≥ max-first-children / alpha`.
  - Check positives (`check`).
  - Then raise alpha or widen the target range.
  - Look at the console log's `FILTERED OUT … p=` lines to see how close candidates came.
- **Too many children, mostly additive?** Make sure `--roc-comp` is `c`, lower `--alpha-threshold`,
  and raise `--min-support`.
- **Few or no children although depth-2 effects are expected?** Check `--max-width` is 1.0 (see the
  warning in the console log).
- **Tiny, perfect rules that don't validate?** Raise `--min-support`.
- **Ranges too wide to be useful?** Lower `--max-width` (0.3–0.5) and/or `--max-support`.

## 4. Reading results

In `results/<name>_<ts>/`:
- `final_rules_summary.txt`: **show this tree to the user first, verbatim.**
  - Each node is an attribute set, and its rules form a Pareto front trading support against
    confidence, so a node is not one rule.
  - `AUC` scores the whole front: a row's score is the sum of the fitted weights of the rules
    covering it (fact 6). Under `cp`/`m`, a child's AUC also includes the parent's rules.
  - `p` is the DeLong test against the parent, or, at depth 1, the Bonferroni-adjusted test against
    random columns.
  - The sparklines show where the front's intervals concentrate (20 bins over the column's rows).
    Each bin is coloured by the epoch whose rules cover it (legend at the top of the file; blue =
    epoch 1, red = 2, green = 3, orange = 4, mixed shares blend). The colours are 256-colour ANSI
    codes: read the file with `cat` or `less -R`, or strip them (see below) to show it as plain text.
- `representative_rules_table.tsv`: the engine's own sample of front rules, **for leaf nodes only**
  (a node with children is not in it; use `tree.jsonl` or `final_rules_table.csv` for every node). It
  has readable ranges, support, confidence, lift, TP/FP/TN/FN and `epoch`, and is grouped by `attributes`.
- `tree.jsonl`: the full fronts. Each `"type":"node"` line has `key`, `nID`, `depth`, `parent_key`,
  `attributes`, `rules[]` and `final_front` (intercept and fit status; `fit_fallback: true` means
  the node fell back to count scores). Each rule has `tp`, `fp`, `tn`, `fn`, `support`,
  `confidence`, `epoch`, `weight` (its fitted weight) and `conditions[]`, each condition being
  `{attribute, kind, lo, hi, p_lo, p_hi}`. `kind` is `discrete` (column with ≤16 distinct values)
  or `numeric`; `p_*` are the quantile bounds. Intervals are closed for both kinds. A condition is
  left out when its attribute is unconstrained.
- Other files: `final_rules_table.csv` (nodes with ids and parents), `log.jsonl` (the input for
  `validate`), `full_tree.svg` and `front_plots/` (large interactive HTML, marker shape by epoch).
  `full_tree.svg` is drawn only for trees up to `--svg-max-nodes` nodes, and only with Graphviz.
  Without Graphviz, draw it later with `dot -Tsvg full_tree.dot -o full_tree.svg`.

**Representative rules.** Users often want one concrete rule per node rather than a whole front. If
Python is at hand, `tree.jsonl` makes this easy. Two common choices:
- the rule with the highest **Youden index** (TPR − FPR): a balanced rule;
- the rule with the highest **Wilson lower bound** of the confidence: a precise rule, penalised for
  small support. It tends to favour small, pure rules.

Rules with `weight` > 0 are the ones that drive the node's score. When a node has rules from several
epochs, they usually describe separate regions, so give one rule per epoch rather than one per node.
Prefer rules that really constrain all of the node's attributes (`p_hi − p_lo` well below 1). A rule
whose interval for an attribute spans nearly its whole range belongs, in effect, to a shallower node.
This happens with `--max-width 1.0`. On `kind: "discrete"` conditions, don't judge width by
`p_hi − p_lo`: a bound inside a run of tied values covers the whole run, so a narrow quantile
interval can select most of the rows. Count the rows with `lo ≤ x ≤ hi` instead, and present the
condition as the levels it keeps.

**Interactions (optional).** This is only worth doing when the tree is large and the same attributes
reappear under many different parents. A small tree is best presented as it is.

A child passes DeLong even when its new attribute N is simply another good, independent predictor
stacked onto the parent P, because rules on {P, N} rank rows better than rules on P alone. Many children of a
large tree are additive in this sense, and filtering them out leaves the genuine interactions. Ways
to check:
- **Stratified odds ratios:** does N enrich the target as much outside P's rule as inside it?
  Woolf's or Breslow–Day's test compares the two.
- **Logistic regression** on the indicators of P, of N and of their product: test the product term
  with a likelihood-ratio test.
- **An additive baseline:** compare the child's AUC with that of P's and N's own depth-1 fronts
  combined, e.g. by summing their row scores.
- **A cheap heuristic:** an attribute that is a strong depth-1 node and is added under many unrelated
  parents is probably additive.

Remember fact 5: the absence of `{B,A}` under B says nothing, because it was only tried under A.

Bear in mind that the intervals were fitted to the search data, so in-sample tests are optimistic,
especially for small or very pure rules. Claims are most credible when the effect also holds on the
validation dataset, and when no cell of the table is nearly empty.

**Validation.** For every node, `validate` **re-runs the evolution** for the same attribute set on
the validation data. It uses the original run's hyperparameters, seed, stop, epoch, score and duplicate settings and, by
default, its **absolute** target range (not a re-computed percentile, so a shifted validation
distribution changes the positive rate; `--rhs-from recompute` re-computes it). It then re-tests the node the same way as in the search: depth 1 against a fresh
random null, with Bonferroni × the number of depth-1 nodes, and deeper nodes with DeLong against the
re-fitted parent. Statuses:
- `OK`: significant again, and the re-fitted ranges sit where the original ones did.
- `MISSING:<attr>`: the re-fitted front no longer constrains that attribute.
- `ROC_FAIL`: not significant on the validation data.
- `DIST_FAIL`: significant, but the ranges moved. `dist` = (1 − ρ)/2, where ρ is the Spearman
  correlation of the smoothed 20-bin coverage bars (old vs new), worst attribute. It must be below
  `--spearman-threshold`.
- `PARENT_FAIL`: the node's parent did not validate.

So `OK` means "this attribute combination and roughly these ranges replicate", **not** "the exact
original intervals hold". To test the exact intervals, apply the conditions from `tree.jsonl` to the
validation CSV yourself and compute confidence/lift. The summary contains ANSI colours: strip them
with `sed 's/\x1b\[[0-9;]*m//g'`.
