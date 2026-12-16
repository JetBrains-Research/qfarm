package org.jetbrains.bio.qfarm

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.parameters.options.*
import com.github.ajalt.clikt.parameters.types.choice
import com.github.ajalt.clikt.parameters.types.double
import com.github.ajalt.clikt.parameters.types.int
import com.github.ajalt.clikt.parameters.types.long
import org.jetbrains.bio.qfarm.analyze.*
import java.io.File
import kotlin.system.exitProcess

class AnalyzeCommand : CliktCommand(name = "analyze") {

    override fun commandHelp(context: Context): String = """
        Analyze a finished search: per-row node scores, pairwise agreement between nodes,
        agreement against its independence null (with heatmaps), and row and node clustering.

        Input is the tree.jsonl of a run and the dataset the run was built on.
        "positive" / "negative" rows are those inside / outside the run's RHS range.
    """.trimIndent()

    override fun commandHelpEpilog(context: Context): String = """
        Example:

          java -jar qfarm.jar analyze \
            --tree results/my_run/tree.jsonl \
            --data data.csv \
            --flag-top-frac 0.1 \
            --heatmap-metric spearman

        Results are written to <run dir>/analysis unless --out is given.
    """.trimIndent()

    private val treePath by option("--tree", metavar = "PATH", help = "tree.jsonl of a search run.").required()
    private val dataPath by option("--data", metavar = "PATH", help = "Dataset the run was built on.").required()
    private val outOpt by option("--out", metavar = "DIR", help = "Output directory. Default: <run dir>/analysis.")

    // flagging
    private val flagScoreMin by option(
        "--flag-score-min", metavar = "COUNT",
        help = "A row is flagged by a node if its score >= COUNT (used when --flag-top-frac is 0). Default: 1."
    ).int().default(1)
    private val flagTopFrac by option(
        "--flag-top-frac", metavar = "FRACTION",
        help = "Flag the top FRACTION of all rows per node (ties included); 0 = use --flag-score-min. Default: 0.1."
    ).double().default(0.1)

    // null calibration
    private val heatmapMetric by option("--heatmap-metric", help = "Metric shown in the heatmaps. Default: spearman.")
        .choice("spearman", "kendall_tau_b", "kappa", "jaccard").default("spearman")
    private val fdr by option("--fdr", metavar = "Q", help = "FDR level (Benjamini-Hochberg, per class). Default: 0.05.")
        .double().default(0.05)
    private val leavesOnly by option("--leaves-only", help = "Null calibration on leaf nodes only.").flag()

    // clustering
    private val nodeMetric by option("--node-metric", help = "Node distance: spearman (raw scores) or jaccard (flags). Default: spearman.")
        .choice("spearman", "jaccard").default("spearman")
    private val nodeLinkage by option("--node-linkage", help = "Default: average.").choice("average", "ward").default("average")
    private val nodeBootstraps by option("--node-bootstraps", metavar = "COUNT", help = "Default: 200.").int().default(200)
    private val rowClassOpt by option("--row-class", help = "Rows to cluster. Default: positive.")
        .choice("positive", "negative", "both", "none")
    private val rowTransformOpt by option("--row-transform", help = "Score transform before row clustering. Default: log1p_z.")
        .choice("log1p_z", "z", "rank_z")
    private val rowLinkageOpt by option("--row-linkage", help = "Default: ward.").choice("ward", "average")
    private val rowBootstrapsOpt by option("--row-bootstraps", metavar = "COUNT", help = "Default: 50.").int()
    private val rowFloat by option("--row-float",
        help = "Store the row-to-row distances as 4-byte floats instead of 8-byte doubles. Halves the memory of row " +
               "clustering; distances keep about 7 significant digits, so in rare near-ties the clusters can differ " +
               "slightly from the default. Default: off.").flag()
    private val rowMax by option("--row-max", metavar = "COUNT",
        help = "If a class has more than COUNT rows, cluster a random sample of COUNT of them (seeded by --seed); the " +
               "row cluster files then list only the sampled rows. Bounds the memory: about COUNT^2 * 8 bytes " +
               "(* 4 with --row-float). 0 = all rows. Default: 0.").int().default(0)

    // old names of the first four options above, kept so that existing scripts still run
    private val oldClass by option("--donor-class", hidden = true).choice("positive", "negative", "both", "none")
    private val oldTransform by option("--donor-transform", hidden = true).choice("log1p_z", "z", "rank_z")
    private val oldLinkage by option("--donor-linkage", hidden = true).choice("ward", "average")
    private val oldBootstraps by option("--donor-bootstraps", hidden = true).int()

    private val rowClass get() = rowClassOpt ?: oldClass ?: "positive"
    private val rowTransform get() = rowTransformOpt ?: oldTransform ?: "log1p_z"
    private val rowLinkage get() = rowLinkageOpt ?: oldLinkage ?: "ward"
    private val rowBootstraps get() = rowBootstrapsOpt ?: oldBootstraps ?: 50

    private val minClusterSize by option("--min-cluster-size", metavar = "COUNT",
        help = "Row clusters smaller than max(COUNT, FRAC * n) are outliers (cluster 0). Default: 20.").int().default(20)
    private val minClusterFrac by option("--min-cluster-frac", metavar = "FRAC", help = "Default: 0.02.").double().default(0.02)
    private val kMin by option("--k-min", help = "Smallest number of clusters tried. Default: 2.").int().default(2)
    private val kMax by option("--k-max", help = "Largest number of clusters tried. Default: 8.").int().default(8)
    private val kFixed by option("--k", help = "Force the number of clusters (rows and nodes).").int()
    private val seed by option("--seed", help = "Seed for the bootstraps. Default: 0.").long().default(0)

    override fun run() {
        // PNG export starts an AWT event thread that never stops, so exit explicitly
        System.setProperty("java.awt.headless", "true")
        try {
            analyze()
        } catch (e: IllegalArgumentException) {
            // a bad input (missing file, wrong data, malformed tree) is a one-line error, not a stack trace
            System.err.println("Error: ${e.message ?: e}")
            exitProcess(1)
        } catch (e: Throwable) {
            e.printStackTrace()
            exitProcess(1)
        }
        exitProcess(0)
    }

    private fun analyze() {
        val treeFile = File(treePath)
        require(treeFile.isFile) { "$treePath does not exist or is not a file." }
        val out = outOpt?.let(::File) ?: File(treeFile.absoluteFile.parentFile, "analysis")
        val topFrac = flagTopFrac.takeIf { it > 0 }

        val run = loadTreeJsonl(treeFile)
        if (run.nodes.isEmpty()) {
            // a search that found no rules is a normal result: nothing to analyze, exit 0, no analysis folder (as validate, #43)
            println("The search found no rules ($treePath has no nodes); nothing to analyze.")
            return
        }
        out.mkdirs()
        println("${run.nodes.size} nodes from $treeFile")
        val sc = computeScores(run, dataPath, out)
        if (sc.nodes.size < 2) {
            println("Fewer than 2 nodes: nothing to compare.")
            return
        }

        classViews(sc).let { views ->      // shared by both agreement phases, released before the clustering
            pairwiseAgreement(sc, flagScoreMin, topFrac, out, views)
            nullCalibration(sc, flagScoreMin, topFrac, fdr, leavesOnly, heatmapMetric, out, views)
        }

        val rowParams = ClusterParams(kMin..kMax, kFixed, rowBootstraps, seed)
        val classes = when (rowClass) {
            "both" -> listOf("positive", "negative")
            "none" -> emptyList()
            else -> listOf(rowClass)
        }
        for (cls in classes) {
            clusterRows(sc, cls, rowTransform, rowLinkage, minClusterSize, minClusterFrac,
                flagScoreMin, topFrac, rowParams, out, floatDistances = rowFloat, maxRows = rowMax)
        }
        clusterNodes(sc, nodeMetric, nodeLinkage, flagScoreMin, topFrac, ClusterParams(kMin..kMax, kFixed, nodeBootstraps, seed), out)

        println("analysis written to ${out.path}")
    }
}
