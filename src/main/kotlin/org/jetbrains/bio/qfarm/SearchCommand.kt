package org.jetbrains.bio.qfarm

import org.jetbrains.bio.qfarm.params.hp
import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.parameters.options.*
import com.github.ajalt.clikt.parameters.types.*
import org.jetbrains.bio.qfarm.params.RocComparisonMode
import org.jetbrains.bio.qfarm.params.stopParams
import org.jetbrains.bio.qfarm.params.MultimodalityMode
import org.jetbrains.bio.qfarm.params.multimodalityParams
import org.jetbrains.bio.qfarm.params.finalFrontParams
import org.jetbrains.bio.qfarm.params.dedupeParams
import org.jetbrains.bio.qfarm.params.FinalFrontMode
import org.jetbrains.bio.qfarm.params.FinalKRule
import org.jetbrains.bio.qfarm.params.EpochSplit
import org.jetbrains.bio.qfarm.params.RocScore
import org.jetbrains.bio.qfarm.util.parseAbsoluteRange
import org.jetbrains.bio.qfarm.util.parsePercentileRange


class SearchCommand : CliktCommand(name = "search") {

    override fun commandHelp(context: Context): String = """
        Mine quantitative association rules from a CSV dataset.

        The right-hand-side target interval must be specified using exactly
        one of --rhs-range or --rhs-range-percentile.

        Parameters not explicitly supplied use the defaults configured in
        HyperParameters.
    """.trimIndent()

    override fun commandHelpEpilog(context: Context): String = """
        Range formats:

          --rhs-range:
            4.0,8.0
            4.0..8.0
            MIN,8.0
            4.0,MAX
            MIN,MAX
    
          --rhs-range-percentile:
            80,100
            80..100
            [80,100]

        In zsh, bracket expressions should be quoted:

          --rhs-range-percentile "[80,100]"

        ROC comparison modes:

          c   Child front only
          cp  Child and parent fronts
          m   Pareto front of the combined child and parent solutions

        Minimal example:

          java -jar qfarm.jar search \
            --data data.csv \
            --rhs y \
            --rhs-range-percentile 90,100

        Full example:

          java -jar qfarm.jar search \
            --data data/friedman.csv \
            --rhs y \
            --rhs-range-percentile 80,100 \
            --name KB-friedman \
            --seed 42 \
            --min-support 1 \
            --max-support 500 \
            --max-children 3 \
            --max-depth 5 \
            --max-first-children 5 \
            --alpha-threshold 0.01 \
            --evo-cheap-pop 200 \
            --evo-cheap-gen 100 \
            --evo-full-pop 500 \
            --evo-full-gen 500 \
            --prob-mutation 0.75 \
            --std-mutation 0.02 \
            --rand-auc-cols 1000 \
            --stop-window 40 \
            --stop-std-limit 0.02 \
            --stop-std-per-pop 7

        Defaults (--profile v2): online epochs in full and cheap evolutions
        (after each epoch a coverage test decides whether another epoch runs
        on the positives the rules do not explain yet), rows scored by fitted
        rule weights, copies of a rule removed, child-only comparison, max
        width 1.0. --profile legacy restores the settings of earlier versions.

        Stop criterion: each evolution (cheap and full) ends once the
        standard deviation of d over the last --stop-window generations is
        at most max(--stop-std-limit, --stop-std-per-pop / population),
        or at most --stop-std-fixed for every population; --evo-*-gen stays
        the cap.
    """.trimIndent()

    // =====================================================================
    // Required dataset options
    // =====================================================================

    private val dataPath by option(
        "--data",
        metavar = "PATH",
        help = "Path to the input CSV dataset."
    ).required()

    private val rhsName by option(
        "--rhs",
        metavar = "COLUMN",
        help = "Name of the right-hand-side target column in the dataset."
    ).required()

    // =====================================================================
    // RHS range options
    // Exactly one must be supplied.
    // =====================================================================

    private val rhsRangeArg by option(
        "--rhs-range",
        metavar = "LOW,HIGH",
        help = """
            Absolute numerical range of the RHS target. Accepts LOW,HIGH or
            LOW..HIGH. MIN and MAX may be used for unbounded endpoints.
            Cannot be combined with --rhs-range-percentile.
        """.trimIndent()
    )

    private val rhsPctArg by option(
        "--rhs-range-percentile",
        metavar = "LOW,HIGH",
        help = """
            Percentile range of the RHS target, with both values in [0,100].
            Accepts LOW,HIGH or LOW..HIGH. Cannot be combined with --rhs-range.
        """.trimIndent()
    )

    // =====================================================================
    // Output
    // =====================================================================

    private val runNameOpt by option(
        "--name",
        metavar = "NAME",
        help = "Name of the run and its results directory. Default: ${hp.runName}."
    )

    private val seedOpt by option(
        "--seed",
        metavar = "LONG",
        help = """
        Seed for the random number generators. The evolutions run on
        several threads, so two runs with the same seed and configuration
        can still give slightly different trees.
        Default: ${hp.seed}.
    """.trimIndent()
    ).long()

    // =====================================================================
    // Dataset columns
    // =====================================================================

    private val exclColsOpt by option(
        "--excl-cols",
        metavar = "COL1,COL2,...",
        help = """
            Comma-separated columns to exclude from rule antecedents.
            The RHS column is handled separately.
        """.trimIndent()
    )

    // =====================================================================
    // Rule constraints
    // =====================================================================

    private val minSupportOpt by option(
        "--min-support",
        metavar = "COUNT",
        help = """
            Minimum number of dataset records that must satisfy a rule.
            Default: ${hp.minSupport}.
        """.trimIndent()
    ).int()

    private val maxSupportOpt by option(
        "--max-support",
        metavar = "COUNT",
        help = """
            Maximum number of dataset records that a rule may cover.
            Default: ${hp.maxSupport}.
        """.trimIndent()
    ).int()

    private val maxWidthOpt by option(
        "--max-width",
        metavar = "VALUE",
        help = """
            Maximum normalized percentile-width allowed for continuous attribute
            intervals. Default: 1.0 (--profile legacy: ${hp.maxWidth}).
        """.trimIndent()
    ).double()

    // =====================================================================
    // Rule-tree construction
    // =====================================================================

    private val maxDepthOpt by option(
        "--max-depth",
        metavar = "COUNT",
        help = """
            Maximum number of attributes in a rule antecedent.
            Default: ${hp.maxDepth}.
        """.trimIndent()
    ).int()

    private val maxChildrenOpt by option(
        "--max-children",
        metavar = "COUNT",
        help = """
            Maximum number of children generated for an internal rule-tree
            node. Default: ${hp.maxChildren}.
        """.trimIndent()
    ).int()

    private val maxFirstChildrenOpt by option(
        "--max-first-children",
        metavar = "COUNT",
        help = """
            Maximum number of children generated from the root node.
            Default: ${hp.maxFirstChildren}.
        """.trimIndent()
    ).int()

    // =====================================================================
    // Evolution parameters
    // =====================================================================

    private val evoCheapPopOpt by option(
        "--evo-cheap-pop",
        metavar = "COUNT",
        help = """
            Population size used during the initial cheap evolution phase.
            Use 150 for wide datasets (thousands of columns), where cheap
            evolutions dominate the run time. Keep it at 150 or more: the
            stop rule is not safe for smaller populations.
            Default: ${hp.popSizeCheap}.
        """.trimIndent()
    ).int()

    private val evoCheapGenOpt by option(
        "--evo-cheap-gen",
        metavar = "COUNT",
        help = """
            Number of generations in the initial cheap evolution phase.
            Default: ${hp.maxGenCheap}.
        """.trimIndent()
    ).int()

    private val evoFullPopOpt by option(
        "--evo-full-pop",
        metavar = "COUNT",
        help = """
            Population size used during the full evolution phase.
            Default: ${hp.popSizeFull}.
        """.trimIndent()
    ).int()

    private val evoFullGenOpt by option(
        "--evo-full-gen",
        metavar = "COUNT",
        help = """
            Number of generations in the full evolution phase.
            Default: ${hp.maxGenFull}.
        """.trimIndent()
    ).int()

    // =====================================================================
    // Stop criterion (Rudenko and Schoenauer 2004)
    // =====================================================================

    private val stopWindowOpt by option(
        "--stop-window",
        metavar = "COUNT",
        help = """
            Stop criterion window L: number of consecutive generations over
            which d (the largest crowding distance on the first front) must
            be stable. An evolution cannot stop before generation L.
            Default: ${stopParams.windowLength}.
        """.trimIndent()
    ).int().restrictTo(min = 2)

    private val stopStdLimitOpt by option(
        "--stop-std-limit",
        metavar = "VALUE",
        help = """
            Fixed part and lower bound of the stop limit. An evolution stops
            once the standard deviation of d over the window is at most
            max(stop-std-limit, stop-std-per-pop / population).
            Default: ${stopParams.maxStdDev}.
        """.trimIndent()
    ).double().restrictTo(min = 0.0)

    private val stopStdPerPopOpt by option(
        "--stop-std-per-pop",
        metavar = "VALUE",
        help = """
            Population-scaled part of the stop limit (see --stop-std-limit).
            Each evolution, cheap or full, uses its own population. With the
            defaults the limit is 0.035 at population 200, 0.023 at 300 and
            0.02 from 350 up.
            Default: ${stopParams.limitPerIndividual}.
        """.trimIndent()
    ).double().restrictTo(min = 0.0)

    private val stopStdFixedOpt by option(
        "--stop-std-fixed",
        metavar = "VALUE",
        help = """
            Use one fixed stop limit for every population instead of the
            formula: stop once the standard deviation of d over the window
            is at most VALUE. Cannot be combined with --stop-std-limit or
            --stop-std-per-pop.
        """.trimIndent()
    ).double().restrictTo(min = 0.0)

    // =====================================================================
    // Multimodality: online epochs of the full evolution
    // =====================================================================

    private val multimodalityOpt by option(
        "--multimodality",
        metavar = "MODE",
        help = """
            What the full evolution does about regions its first front leaves
            uncovered. off: one epoch (--profile legacy). log: one epoch, then
            the coverage test runs once and its decision is written to tree.jsonl
            (analysis only). epochs (default): after each epoch the coverage test
            decides whether the unexplained positives still form a region; if so
            the same population continues on re-weighted positives, seeded inside
            that region (at most --max-epochs epochs).
        """.trimIndent()
    ).choice("off", "log", "epochs")

    private val coverageTestOpt by option(
        "--coverage-test",
        metavar = "KIND",
        help = """
            Test that decides whether another epoch runs (with --multimodality
            log or epochs). frontfit: regions with clearly more positives than
            the rule set predicts there (default). levelsets: elevated regions
            among the rows the rules do not explain.
        """.trimIndent()
    ).choice("levelsets", "frontfit")

    private val highDimTestOpt by option(
        "--high-dim-test",
        metavar = "KIND",
        help = """
            How the coverage test treats nodes with 3 or more attributes (with
            --multimodality log or epochs). skip: normal grid up to 3 attributes,
            no test above (default). coarse: a coarser grid at any depth.
            projected: a 2-D space at any depth, the new attribute x the
            parent's prediction.
        """.trimIndent()
    ).choice("skip", "coarse", "projected")

    private val multimodalityCheapOpt by option(
        "--multimodality-cheap",
        metavar = "MODE",
        help = """
            epochs (default): cheap evolutions also run online epochs (with
            --multimodality epochs), at most --max-epochs-cheap, so attributes
            with several regions rank better. off: one epoch (--profile legacy).
        """.trimIndent()
    ).choice("off", "epochs")

    private val maxEpochsCheapOpt by option(
        "--max-epochs-cheap", metavar = "COUNT",
        help = "Cap on the epochs of a cheap evolution. Default: ${multimodalityParams.cheapMaxEpochs}."
    ).int().restrictTo(min = 1)

    private val cheapScoreOpt by option(
        "--cheap-score",
        metavar = "SCORE",
        help = """
            How cheap candidates are ranked. same (default): the --roc-score of
            the full evolutions. count: number of covering rules (--profile legacy).
        """.trimIndent()
    ).choice("count", "same")

    private val level1ScoreOpt by option(
        "--level1-score",
        metavar = "SCORE",
        help = """
            Score of the level-1 random-AUC test. count (default): number of
            covering rules (with a count baseline), which has more power for
            weak single attributes. same: --roc-score (--profile legacy).
        """.trimIndent()
    ).choice("count", "same")

    private val fitRidgeOpt by option(
        "--fit-ridge", metavar = "VALUE",
        help = "Ridge of the logistic fit of --roc-score fitted. Default: ${finalFrontParams.fitRidge}."
    ).double().restrictTo(min = 0.0)

    private val profileOpt by option(
        "--profile",
        metavar = "NAME",
        help = """
            Sets several options at once; options given explicitly win.
            v2 (default): --multimodality epochs --multimodality-cheap epochs
            --cheap-score same --final-front all --roc-score fitted --dedupe rows
            --roc-comp c --level1-score count --max-width 1.0.
            legacy: the settings of earlier versions: --multimodality off
            --multimodality-cheap off --cheap-score count --final-front all
            --roc-score count, no duplicate removal, --roc-comp cp --level1-score
            same --max-width 0.8.
        """.trimIndent()
    ).choice("v2", "legacy")

    private val maxEpochsOpt by option(
        "--max-epochs",
        metavar = "COUNT",
        help = """
            Cap on the number of epochs of one full evolution with
            --multimodality epochs. Default: ${multimodalityParams.maxEpochs}.
        """.trimIndent()
    ).int().restrictTo(min = 1)

    // =====================================================================
    // Final rule list per node (reported rules and ROC score)
    // =====================================================================

    private val finalFrontOpt by option(
        "--final-front",
        metavar = "MODE",
        help = """
            Which rules of a full evolution a node reports (they drive ROC/AUC,
            DeLong, MERGE, front distance, labels, plots, tree.jsonl; children
            are still seeded with all rules). all: every rule (default). thin:
            per epoch, the rules of its Pareto front that cover the largest
            (support, confidence) area, K in total. lasso: L1 logistic
            regression on the rules with non-negative weights, K rules. 
            lasso-signed: the same with weights of any sign (RuleFit).
        """.trimIndent()
    ).choice("all", "thin", "lasso", "lasso-signed")

    private val finalKOpt by option(
        "--final-k",
        metavar = "K",
        help = "Number of reported rules with --final-k-rule fixed. Default: ${finalFrontParams.k}."
    ).int().restrictTo(min = 2)

    private val finalKRuleOpt by option(
        "--final-k-rule",
        metavar = "RULE",
        help = """
            How K is chosen per node. fixed: --final-k (default). front: a
            fraction (--final-k-factor, default ${finalFrontParams.kFrontFraction}) of the node's epoch-1 front.
            population: a fraction (default ${finalFrontParams.kPerPopulation}) of the population.
            rows: factor (default ${finalFrontParams.kPerSqrtRows}) x sqrt(rows).
        """.trimIndent()
    ).choice("fixed", "front", "population", "rows")

    private val finalKFactorOpt by option(
        "--final-k-factor",
        metavar = "VALUE",
        help = "Factor of --final-k-rule front, population or rows."
    ).double().restrictTo(min = 0.0)

    private val finalSplitOpt by option(
        "--final-split",
        metavar = "SPLIT",
        help = """
            How --final-front thin splits K between epochs. size: in
            proportion to each epoch's Pareto front (default). equal: equally.
            gain: in proportion to each epoch's AUC contribution.
        """.trimIndent()
    ).choice("size", "equal", "gain")

    // =====================================================================
    // Duplicate rules
    // =====================================================================

    private val dedupeOpt by option(
        "--dedupe",
        metavar = "KIND",
        help = """
            Which rules count as duplicates in full evolutions. Default: rows
            (--profile legacy: none removed with --final-front all, same covered
            rows with thin/lasso). off: keep all (also inside thin/lasso). bounds: same
            attributes and bounds in values. percentiles: same bounds in
            percentiles. rounded: percentile bounds equal after rounding to
            --dedupe-round. rows: same covered rows. metrics: same support and
            confidence. near: covered rows overlapping by Jaccard at least
            --dedupe-jaccard.
        """.trimIndent()
    ).choice("off", "bounds", "percentiles", "rounded", "rows", "metrics", "near")

    private val dedupeWhenOpt by option(
        "--dedupe-when",
        metavar = "WHEN",
        help = """
            final: clean only the final front of each full evolution (default).
            generation: also replace duplicates in the population at the start
            of every generation (see --dedupe-replace).
        """.trimIndent()
    ).choice("final", "generation")

    private val dedupeReplaceOpt by option(
        "--dedupe-replace",
        metavar = "HOW",
        help = "With --dedupe-when generation: mutate (default) the duplicate, or replace it by a random rule."
    ).choice("mutate", "random")

    private val dedupeJaccardOpt by option(
        "--dedupe-jaccard", metavar = "VALUE", help = "Jaccard threshold of --dedupe near. Default: ${dedupeParams.jaccard}."
    ).double().restrictTo(0.5, 1.0)

    private val dedupeRoundOpt by option(
        "--dedupe-round", metavar = "STEP", help = "Percentile grid of --dedupe rounded. Default: ${dedupeParams.roundStep}."
    ).double().restrictTo(min = 1e-6, max = 0.49)

    private val logDuplicatesOpt by option(
        "--log-duplicates",
        help = "With --stop-mode log: also count duplicates in the population every generation (costly on large data)."
    ).flag()

    private val stopModeOpt by option(
        "--stop-mode",
        metavar = "MODE",
        help = """
            stop: evolutions end when the stop criterion fires (default). log:
            they run to the generation cap; the criterion and per-generation
            convergence data are written to stop_calibration.jsonl (analysis).
            off: no criterion.
        """.trimIndent()
    ).choice("stop", "log", "off")

    private val finalProtectOpt by option(
        "--final-protect",
        metavar = "COUNT",
        help = """
            With --final-front thin: the rules with the best Wilson lower bound
            of each epoch that are always kept; the hypervolume chooses the
            rest. Default: ${finalFrontParams.thinProtect} (pure hypervolume).
        """.trimIndent()
    ).int().restrictTo(min = 0)

    private val rocScoreOpt by option(
        "--roc-score",
        metavar = "SCORE",
        help = """
            How rows are scored from the reported rules for ROC, AUC and DeLong.
            fitted (default): logistic weights of the rules. count: number of
            covering rules (--profile legacy). gain: confidence of the most
            specific covering rule.
        """.trimIndent()
    ).choice("count", "gain", "fitted")

    // =====================================================================
    // Mutation parameters
    // =====================================================================

    private val probMutationOpt by option(
        "--prob-mutation",
        metavar = "PROBABILITY",
        help = """
            Probability of applying mutation during evolution.
            Expected range: [0,1]. Default: ${hp.probabilityMutation}.
        """.trimIndent()
    ).double()

    private val stdMutationOpt by option(
        "--std-mutation",
        metavar = "VALUE",
        help = """
            Standard deviation controlling mutation magnitude.
            Default: ${hp.stdMutation}.
        """.trimIndent()
    ).double()

    // =====================================================================
    // Statistical validation
    // =====================================================================

    private val alphaThresholdOpt by option(
        "--alpha-threshold",
        metavar = "VALUE",
        help = """
            Statistical significance threshold used during rule validation.
            Default: ${hp.alphaThreshold}.
        """.trimIndent()
    ).double()

    private val rocComparisonOpt by option(
        "--roc-comp",
        metavar = "MODE",
        help = """
            ROC comparison mode: c = child only, cp = child plus parent,
            m = merged Pareto front. Default: c (--profile legacy: ${rocModeCode(hp.rocComparison)}).
        """.trimIndent()
    )

    private val randomAucBaselineColumnsOpt by option(
        "--rand-auc-cols",
        metavar = "COUNT",
        help = """
            Number of random columns used to construct the level-1 empirical
            AUC baseline. Default: ${hp.randomAucBaselineColumns}.
        """.trimIndent()
    ).int()

    override fun run() {
        // ===== VALIDATION =====
        val hasRange = rhsRangeArg != null
        val hasPct = rhsPctArg != null

        if (!hasRange && !hasPct) {
            throw UsageError(
                "Missing RHS range: provide exactly one of " +
                        "--rhs-range or --rhs-range-percentile."
            )
        }

        if (hasRange && hasPct) {
            throw UsageError(
                "The options --rhs-range and --rhs-range-percentile are " +
                        "mutually exclusive; provide only one."
            )
        }

        if (stopStdFixedOpt != null && (stopStdLimitOpt != null || stopStdPerPopOpt != null)) {
            throw UsageError(
                "--stop-std-fixed cannot be combined with --stop-std-limit " +
                        "or --stop-std-per-pop; use either the fixed limit or the formula."
            )
        }

        // ===== PARSING =====
        val rhsRange: Pair<Double?, Double?>?
        val rhsPercentiles: Pair<Double, Double>?

        if (hasRange) {
            rhsRange =
                parseAbsoluteRange(rhsRangeArg!!)

            rhsPercentiles = null
        } else {
            val (pLo, pHi) =
                parsePercentileRange(rhsPctArg!!)

            rhsPercentiles =
                (pLo / 100.0) to
                        (pHi / 100.0)

            rhsRange = null
        }

        val excludedColumnsOpt: List<String>? =
            exclColsOpt
                ?.split(',')
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }

        // ===== UPDATE GLOBAL CONFIG =====
        // --profile v2 is the default; legacy keeps the settings of earlier versions (the defaults of the params classes,
        // which validate also uses for logs written before these settings existed)
        val v2 = (profileOpt ?: "v2") == "v2"
        hp = hp.copy(
            minSupport = minSupportOpt ?: hp.minSupport,
            maxSupport = maxSupportOpt ?: hp.maxSupport,

            maxDepth = maxDepthOpt ?: hp.maxDepth,
            maxChildren = maxChildrenOpt ?: hp.maxChildren,
            maxFirstChildren = maxFirstChildrenOpt ?: hp.maxFirstChildren,

            popSizeCheap = evoCheapPopOpt ?: hp.popSizeCheap,
            maxGenCheap = evoCheapGenOpt ?: hp.maxGenCheap,
            popSizeFull = evoFullPopOpt ?: hp.popSizeFull,
            maxGenFull = evoFullGenOpt ?: hp.maxGenFull,

            probabilityMutation =
                probMutationOpt ?: hp.probabilityMutation,
            stdMutation = stdMutationOpt ?: hp.stdMutation,

            alphaThreshold =
                alphaThresholdOpt ?: hp.alphaThreshold,
            maxWidth = maxWidthOpt ?: (if (v2) 1.0 else hp.maxWidth),
            rocComparison =
                parseRocComparisonMode(rocComparisonOpt ?: (if (v2) "c" else null))
                    ?: hp.rocComparison,
            randomAucBaselineColumns =
                randomAucBaselineColumnsOpt
                    ?: hp.randomAucBaselineColumns,

            excludedColumns =
                excludedColumnsOpt ?: hp.excludedColumns,
            runName = runNameOpt ?: hp.runName,
            seed = seedOpt ?: hp.seed,

            dataPath = dataPath,
            rightAttribute = rhsName
        )

        val window = stopWindowOpt ?: stopParams.windowLength
        stopParams = stopParams.copy(
            windowLength = window,
            // the criterion needs a full window anyway; keep the earliest stop equal to it
            minGenerations = window,
            // fixed limit = formula with no population part: max(VALUE, 0 / population) = VALUE
            maxStdDev = stopStdFixedOpt ?: stopStdLimitOpt ?: stopParams.maxStdDev,
            limitPerIndividual =
                if (stopStdFixedOpt != null) 0.0
                else stopStdPerPopOpt ?: stopParams.limitPerIndividual
        )

        if (v2 && hp.maxWidth < 1.0) {
            println("[profile v2] --max-width ${hp.maxWidth} < 1: with --roc-comp c every child rule must cut the new attribute, " +
                    "so children can rank below their parent for reasons unrelated to it (use --max-width 1.0)")
        }
        multimodalityParams = multimodalityParams.copy(
            mode = when (multimodalityOpt ?: (if (v2) "epochs" else null)) {
                "log" -> MultimodalityMode.LOG_ONLY
                "epochs" -> MultimodalityMode.EPOCHS
                "off" -> MultimodalityMode.OFF
                else -> multimodalityParams.mode
            },
            cheap = when (multimodalityCheapOpt ?: (if (v2) "epochs" else null)) {
                "epochs" -> true
                "off" -> false
                else -> multimodalityParams.cheap
            },
            cheapMaxEpochs = maxEpochsCheapOpt ?: multimodalityParams.cheapMaxEpochs,
            maxEpochs = maxEpochsOpt ?: multimodalityParams.maxEpochs,
            highDimTest = when (highDimTestOpt) {
                "coarse" -> org.jetbrains.bio.qfarm.params.HighDimTest.COARSE
                "projected" -> org.jetbrains.bio.qfarm.params.HighDimTest.PROJECTED
                "skip" -> org.jetbrains.bio.qfarm.params.HighDimTest.SKIP
                else -> multimodalityParams.highDimTest
            },
            coverageTest = when (coverageTestOpt) {
                "frontfit" -> org.jetbrains.bio.qfarm.params.CoverageTestKind.FRONT_FIT
                "levelsets" -> org.jetbrains.bio.qfarm.params.CoverageTestKind.LEVEL_SETS
                else -> multimodalityParams.coverageTest
            }
        )

        dedupeParams = dedupeParams.copy(
            key = when (val k = dedupeOpt ?: (if (v2) "rows" else null)) {
                null -> dedupeParams.key
                else -> org.jetbrains.bio.qfarm.params.DedupeKey.valueOf(k.uppercase())
            },
            whenTo = when (dedupeWhenOpt) {
                "generation" -> org.jetbrains.bio.qfarm.params.DedupeWhen.GENERATION
                "final" -> org.jetbrains.bio.qfarm.params.DedupeWhen.FINAL
                else -> dedupeParams.whenTo
            },
            replace = when (dedupeReplaceOpt) {
                "random" -> org.jetbrains.bio.qfarm.params.DedupeReplace.RANDOM
                "mutate" -> org.jetbrains.bio.qfarm.params.DedupeReplace.MUTATE
                else -> dedupeParams.replace
            },
            jaccard = dedupeJaccardOpt ?: dedupeParams.jaccard,
            logDuplicates = logDuplicatesOpt || dedupeParams.logDuplicates,
            roundStep = dedupeRoundOpt ?: dedupeParams.roundStep,
        )
        stopModeOpt?.let { m ->
            stopParams = stopParams.copy(mode = when (m) {
                "log" -> org.jetbrains.bio.qfarm.params.StopMode.LOG_ONLY
                "off" -> org.jetbrains.bio.qfarm.params.StopMode.OFF
                else -> org.jetbrains.bio.qfarm.params.StopMode.STOP
            })
        }

        finalFrontParams = run {
            val kRule = when (finalKRuleOpt) {
                "front" -> FinalKRule.FRONT
                "population" -> FinalKRule.POPULATION
                "rows" -> FinalKRule.ROWS
                "fixed" -> FinalKRule.FIXED
                else -> finalFrontParams.kRule
            }
            val f = finalKFactorOpt
            finalFrontParams.copy(
                mode = when (finalFrontOpt) {
                    "thin" -> FinalFrontMode.THIN
                    "lasso" -> FinalFrontMode.LASSO
                    "lasso-signed" -> FinalFrontMode.LASSO_SIGNED
                    "all" -> FinalFrontMode.ALL
                    else -> finalFrontParams.mode
                },
                score = when (rocScoreOpt ?: (if (v2) "fitted" else null)) {
                    "gain" -> RocScore.GAIN
                    "fitted" -> RocScore.FITTED
                    "count" -> RocScore.COUNT
                    else -> finalFrontParams.score
                },
                kRule = kRule,
                k = finalKOpt ?: finalFrontParams.k,
                kFrontFraction = if (f != null && kRule == FinalKRule.FRONT) f else finalFrontParams.kFrontFraction,
                kPerPopulation = if (f != null && kRule == FinalKRule.POPULATION) f else finalFrontParams.kPerPopulation,
                kPerSqrtRows = if (f != null && kRule == FinalKRule.ROWS) f else finalFrontParams.kPerSqrtRows,
                thinProtect = finalProtectOpt ?: finalFrontParams.thinProtect,
                fitRidge = fitRidgeOpt ?: finalFrontParams.fitRidge,
                level1Count = when (level1ScoreOpt ?: (if (v2) "count" else null)) {
                    "count" -> true
                    "same" -> false
                    else -> finalFrontParams.level1Count
                },
                cheapScore = when (cheapScoreOpt ?: (if (v2) "same" else null)) {
                    "same" -> true
                    "count" -> false
                    else -> finalFrontParams.cheapScore
                },
                split = when (finalSplitOpt) {
                    "equal" -> EpochSplit.EQUAL
                    "gain" -> EpochSplit.GAIN
                    "size" -> EpochSplit.SIZE
                    else -> finalFrontParams.split
                },
            )
        }

        initializeRandomGenerator()

        initEnvironment(
            dataPath = dataPath,
            rhsName = rhsName,
            rhsRange = rhsRange,
            rhsPercentiles = rhsPercentiles
        )

        runSearch()
    }

    private fun rocModeCode(mode: RocComparisonMode): String =
        when (mode) {
            RocComparisonMode.CHILD -> "c"
            RocComparisonMode.CHILD_PLUS_PARENT -> "cp"
            RocComparisonMode.MERGE -> "m"
        }

    private fun parseRocComparisonMode(
        value: String?
    ): RocComparisonMode? =
        when (value?.lowercase()) {
            null -> null

            "c", "child" ->
                RocComparisonMode.CHILD

            "cp",
            "child-parent",
            "child-plus-parent",
            "child+parent",
            "both" ->
                RocComparisonMode.CHILD_PLUS_PARENT

            "m", "merge" ->
                RocComparisonMode.MERGE

            else -> throw UsageError(
                "Invalid --roc-comp value '$value'. Use one of:\n" +
                        "  c   child only\n" +
                        "  cp  child plus parent\n" +
                        "  m   merged Pareto front"
            )
        }
}
