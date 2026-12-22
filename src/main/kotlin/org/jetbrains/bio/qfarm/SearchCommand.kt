package org.jetbrains.bio.qfarm

import org.jetbrains.bio.qfarm.params.outputParams
import org.jetbrains.bio.qfarm.params.hp
import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.parameters.options.*
import com.github.ajalt.clikt.parameters.types.*
import org.jetbrains.bio.qfarm.params.RocComparisonMode
import org.jetbrains.bio.qfarm.params.stopParams
import org.jetbrains.bio.qfarm.params.multimodalityParams
import org.jetbrains.bio.qfarm.params.finalFrontParams
import org.jetbrains.bio.qfarm.params.dedupeParams
import org.jetbrains.bio.qfarm.params.cheapScanParams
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

        Every evolution runs online epochs: after each epoch a coverage test
        decides whether another epoch runs on the positives the rules do not
        explain yet. Rows are scored by fitted rule weights (--roc-score),
        copies of a rule are removed (--dedupe), and a child is compared with
        its parent on its own rules (--roc-comp c).

        Stop criterion: each evolution (cheap and full) ends once the
        standard deviation of d over the last --stop-window generations is
        at most max(--stop-std-limit, --stop-std-per-pop / population),
        or at most --stop-std-fixed for every population; --evo-*-gen stays
        the cap of every run (each online epoch is a run of its own).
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
            intervals, greater than 0.0001 and at most 1. Default: ${hp.maxWidth}.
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
            Maximum generations of a cheap evolution run, per online epoch
            (at most --max-epochs-cheap x COUNT in total). Default: ${hp.maxGenCheap}.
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
            Maximum generations of a full evolution run, per online epoch
            (at most --max-epochs x COUNT in total). Default: ${hp.maxGenFull}.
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

    private val maxEpochsCheapOpt by option(
        "--max-epochs-cheap", metavar = "COUNT",
        help = "Cap on the epochs of a cheap evolution. Default: ${multimodalityParams.cheapMaxEpochs}."
    ).int().restrictTo(min = 1)

    private val cheapPhaseOpt by option(
        "--cheap-phase",
        metavar = "PHASE",
        help = """
            How the cheap phase ranks the candidate additions. evolution
            (default): a short evolution per candidate. scan: an exact scan of
            windows (depth 1) and boxes (depth 2+, grid plus windows inside
            the parent's rules), with the same cheap epochs; the boxes seed the
            full evolution.
        """.trimIndent()
    ).choice("evolution", "scan")

    private val scanParentRulesOpt by option(
        "--scan-parent-rules", metavar = "COUNT",
        help = "With --cheap-phase scan, depth 2+: parent rules whose rows are scanned for windows of the new " +
                "attribute; 0 = grid boxes only. Default: ${cheapScanParams.parentRules}."
    ).int().restrictTo(min = 0)

    private val scanMaxBoxesOpt by option(
        "--scan-max-boxes", metavar = "COUNT",
        help = "With --cheap-phase scan, boxes kept per scan epoch, evenly spread over the Pareto staircase. " +
                "Default: ${cheapScanParams.maxBoxes}."
    ).int().restrictTo(min = 2)

    private val scanWindowSizesOpt by option(
        "--scan-window-sizes", metavar = "COUNT",
        help = "With --cheap-phase scan: window sizes tried from min to max support, the best window per size " +
                "(depth 1, and windows inside parent rules). 0 = --evo-full-pop. Default: 0."
    ).int().restrictTo(min = 0)

    private val scanGridRowsPerCellOpt by option(
        "--scan-grid-rows-per-cell", metavar = "ROWS",
        help = "With --cheap-phase scan, depth 2+: grid bins per attribute = (rows / ROWS)^(1/depth), at most " +
                "--scan-grid-max-bins. Default: ${cheapScanParams.rowsPerCell}."
    ).int().restrictTo(min = 1)

    private val scanGridMaxBinsOpt by option(
        "--scan-grid-max-bins", metavar = "BINS",
        help = "With --cheap-phase scan, depth 2+: most grid bins per attribute. Default: ${cheapScanParams.maxBins}."
    ).int().restrictTo(min = 2)

    private val scanSeedsOpt by option(
        "--scan-seeds", metavar = "on|off",
        help = "With --cheap-phase scan, the scan boxes seed the full evolution. Default: on."
    ).choice("on", "off")

    private val cheapScoreOpt by option(
        "--cheap-score",
        metavar = "SCORE",
        help = """
            How cheap candidates are ranked. same (default): the --roc-score of
            the full evolutions. count: number of covering rules.
        """.trimIndent()
    ).choice("count", "same")

    private val level1ScoreOpt by option(
        "--level1-score",
        metavar = "SCORE",
        help = """
            Score of the level-1 random-AUC test. count (default): number of
            covering rules (with a count baseline), which has more power for
            weak single attributes. same: --roc-score.
        """.trimIndent()
    ).choice("count", "same")

    private val fitRidgeOpt by option(
        "--fit-ridge", metavar = "VALUE",
        help = "Ridge of the logistic fit of --roc-score fitted. Default: ${finalFrontParams.fitRidge}."
    ).double().restrictTo(min = 0.0)

    private val maxEpochsOpt by option(
        "--max-epochs",
        metavar = "COUNT",
        help = """
            Cap on the number of epochs of one full evolution.
            Default: ${multimodalityParams.maxEpochs}.
        """.trimIndent()
    ).int().restrictTo(min = 1)

    // =====================================================================
    // Duplicate rules
    // =====================================================================

    private val dedupeOpt by option(
        "--dedupe",
        metavar = "KIND",
        help = """
            Duplicate rules of a full evolution's final front, removed once
            after the evolution. rows (default): rules that select exactly the
            same rows are reduced to one (earliest epoch, fewest conditions, best
            Wilson lower bound). off: keep all.
        """.trimIndent()
    ).choice("off", "rows")

    private val dedupeCheapOpt by option(
        "--dedupe-cheap",
        metavar = "on|off",
        help = """
            Also remove duplicate rules (--dedupe) from the final fronts of
            cheap evolutions, before they are scored and ranked. on (default);
            off: cheap fronts are kept as they are (earlier versions).
        """.trimIndent()
    ).choice("on", "off")

    private val rocScoreOpt by option(
        "--roc-score",
        metavar = "SCORE",
        help = """
            How rows are scored from a node's rules for ROC, AUC and DeLong.
            fitted (default): logistic weights of the rules. count: number of
            covering rules. gain: confidence of the most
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
            m = merged Pareto front. Default: ${rocModeCode(hp.rocComparison)}.
            cp: the child's score includes the parent's rules, so DeLong
            p-values are too small (noise attributes pass easily); see README.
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

    private val outOpt by option(
        "--out",
        metavar = "DIR",
        help = """
            Folder in which the run folder is created: <dir>/<--name>_<timestamp>/.
            Created if it does not exist. Default: results (in the current
            folder).
        """.trimIndent()
    )

    private val svgMaxNodesOpt by option(
        "--svg-max-nodes",
        metavar = "COUNT",
        help = """
            Draw full_tree.dot / full_tree.svg only for trees with at most COUNT
            nodes (Graphviz is very slow on large trees, and the picture cannot
            be read anyway). 0 = never, -1 = always. All other outputs are
            written for any size. Default: ${outputParams.svgMaxNodes}.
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

        // rule genes draw a width in [1e-4, --max-width) on the 0..1 percentile scale
        maxWidthOpt?.let { w ->
            if (!(w > 1e-4 && w <= 1.0)) {
                throw UsageError("--max-width must be greater than 0.0001 and at most 1 (got $w).")
            }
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

        // a bad value is a usage error (the parsers' messages say what is wrong), not a stack trace
        fun <T> usage(option: String, parse: () -> T): T = try {
            parse()
        } catch (e: IllegalArgumentException) {
            throw UsageError(e.message ?: "Invalid value.", option)
        } catch (e: IllegalStateException) {
            throw UsageError(e.message ?: "Invalid value.", option)
        }

        if (hasRange) {
            rhsRange =
                usage("--rhs-range") { parseAbsoluteRange(rhsRangeArg!!) }

            rhsPercentiles = null
        } else {
            val (pLo, pHi) =
                usage("--rhs-range-percentile") { parsePercentileRange(rhsPctArg!!) }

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
            maxWidth = maxWidthOpt ?: hp.maxWidth,
            rocComparison =
                parseRocComparisonMode(rocComparisonOpt)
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

        if (hp.rocComparison == RocComparisonMode.CHILD && hp.maxWidth < 1.0) {
            println("[warning] --max-width ${hp.maxWidth} < 1: with --roc-comp c every child rule must cut the new attribute, " +
                    "so children can rank below their parent for reasons unrelated to it (use --max-width 1.0)")
        }
        multimodalityParams = multimodalityParams.copy(
            cheapMaxEpochs = maxEpochsCheapOpt ?: multimodalityParams.cheapMaxEpochs,
            maxEpochs = maxEpochsOpt ?: multimodalityParams.maxEpochs
        )

        cheapScanParams = cheapScanParams.copy(
            phase = when (cheapPhaseOpt) {
                "scan" -> org.jetbrains.bio.qfarm.params.CheapPhase.SCAN
                "evolution" -> org.jetbrains.bio.qfarm.params.CheapPhase.EVOLUTION
                else -> cheapScanParams.phase
            },
            parentRules = scanParentRulesOpt ?: cheapScanParams.parentRules,
            maxBoxes = scanMaxBoxesOpt ?: cheapScanParams.maxBoxes,
            windowSizes = scanWindowSizesOpt ?: cheapScanParams.windowSizes,
            rowsPerCell = scanGridRowsPerCellOpt ?: cheapScanParams.rowsPerCell,
            maxBins = scanGridMaxBinsOpt ?: cheapScanParams.maxBins,
            seeds = when (scanSeedsOpt) { "on" -> true; "off" -> false; else -> cheapScanParams.seeds }
        )

        outputParams = outputParams.copy(
            svgMaxNodes = svgMaxNodesOpt ?: outputParams.svgMaxNodes,
            outDir = outOpt ?: outputParams.outDir
        )

        dedupeParams = dedupeParams.copy(
            key = when (dedupeOpt) {
                "rows" -> org.jetbrains.bio.qfarm.params.DedupeKey.ROWS
                "off" -> org.jetbrains.bio.qfarm.params.DedupeKey.OFF
                else -> dedupeParams.key
            },
            cheap = when (dedupeCheapOpt) {
                "on" -> true
                "off" -> false
                else -> dedupeParams.cheap
            }
        )

        finalFrontParams = finalFrontParams.copy(
            score = when (rocScoreOpt) {
                "gain" -> RocScore.GAIN
                "fitted" -> RocScore.FITTED
                "count" -> RocScore.COUNT
                else -> finalFrontParams.score
            },
            fitRidge = fitRidgeOpt ?: finalFrontParams.fitRidge,
            level1Count = when (level1ScoreOpt) {
                "count" -> true
                "same" -> false
                else -> finalFrontParams.level1Count
            },
            cheapScore = when (cheapScoreOpt) {
                "same" -> true
                "count" -> false
                else -> finalFrontParams.cheapScore
            },
        )

        initializeRandomGenerator()

        // stored in log.jsonl (validate --rhs-from recompute) and used for the RHS summary line (#39, #48, #89)
        org.jetbrains.bio.qfarm.params.rhsSpec =
            if (hasRange) org.jetbrains.bio.qfarm.params.RhsSpec(org.jetbrains.bio.qfarm.params.RhsSpec.RANGE_OPTION, rhsRangeArg!!.trim())
            else org.jetbrains.bio.qfarm.params.RhsSpec(org.jetbrains.bio.qfarm.params.RhsSpec.PERCENTILE_OPTION, rhsPctArg!!.trim())

        initEnvironment(
            dataPath = dataPath,
            rhsName = rhsName,
            rhsRange = rhsRange,
            rhsPercentiles = rhsPercentiles
        )
        initSearchProgress()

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
