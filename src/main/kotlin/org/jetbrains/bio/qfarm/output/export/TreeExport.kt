package org.jetbrains.bio.qfarm.output.export

import io.jenetics.Phenotype
import io.jenetics.ext.moea.Vec
import io.jenetics.util.ISeq
import kotlinx.serialization.json.*
import org.jetbrains.bio.qfarm.columnNames
import org.jetbrains.bio.qfarm.core.AttributeGene
import org.jetbrains.bio.qfarm.core.RuleSideChromosome
import org.jetbrains.bio.qfarm.datasetWithHeader
import org.jetbrains.bio.qfarm.discreteInfo
import org.jetbrains.bio.qfarm.evaluation.fronts.toPFSeries
import org.jetbrains.bio.qfarm.evolution.EvolutionStats
import org.jetbrains.bio.qfarm.evolution.EvolutionTotals
import org.jetbrains.bio.qfarm.output.logs.RuleStep
import org.jetbrains.bio.qfarm.output.fronts.buildExportRows
import org.jetbrains.bio.qfarm.output.tree.RuleTreeNode
import org.jetbrains.bio.qfarm.params.hp
import org.jetbrains.bio.qfarm.params.stopParams
import org.jetbrains.bio.qfarm.rightAttrIndex
import org.jetbrains.bio.qfarm.rightGene
import org.jetbrains.bio.qfarm.statistics.delong.DeLongResult
import org.jetbrains.bio.qfarm.visualization.attrsToFileName
import java.io.File
import java.security.MessageDigest
import java.time.Instant

const val TREE_JSON_SCHEMA_VERSION = 12

/** Node key: same stem as the front_plots/<key>_pf.html files. */
private fun nodeKey(path: List<Int>): String = attrsToFileName(path)

/** Doubles are written via Double.toString (exact round-trip); non-finite values as strings. */
private fun num(d: Double?): JsonPrimitive =
    if (d == null || d.isFinite()) JsonPrimitive(d) else JsonPrimitive(d.toString())

private fun pathOf(node: RuleTreeNode): List<Int> =
    generateSequence(node) { it.parent }.mapNotNull { it.additionAttrIndex }.toList().reversed()

/**
 * Writes the retained rule tree as JSON Lines, like log.jsonl: one "metadata" line,
 * one "node" line per retained node (with the full Pareto front), one "summary" line.
 */
fun writeTreeJsonl(
    root: RuleTreeNode,
    file: File,
    startedAt: Instant,
    runtimeSeconds: Double,
    /** Row ids of the nodes, as in final_rules_table.csv (second value of [buildExportRows]). */
    idToNode: Map<Int, RuleTreeNode>,
    /** validate only: name of the validated run (metadata "validation_of"); nodes then carry a "validation" object. */
    validationOf: String? = null,
    /** validate --skip-failed-children: attributes of the rules not re-evolved (summary "skipped_parent_fail"). */
    skippedParentFail: List<List<String>>? = null
) {
    val labels = datasetWithHeader.labels
    val nPos = labels.count { it == 1 }
    val nIdOf = idToNode.entries.associate { (id, n) -> n to id }
    val dataPath = hp.dataPath

    val metadata = buildJsonObject {
        put("type", "metadata")
        put("schema_version", TREE_JSON_SCHEMA_VERSION)
        // from the running jar's manifest (stamped at build time), not from the folder the run starts in
        put("qfarm_version", org.jetbrains.bio.qfarm.util.BuildInfo.version)
        put("qfarm_commit", org.jetbrains.bio.qfarm.util.BuildInfo.commit)
        put("qfarm_dirty", org.jetbrains.bio.qfarm.util.BuildInfo.dirty?.let { JsonPrimitive(it) } ?: JsonNull)
        put("startedAt", startedAt.toString())
        if (validationOf != null) put("validation_of", validationOf)
        put("parameters", Json { encodeDefaults = true }.encodeToJsonElement(hp))
        put("stop_criterion", Json { encodeDefaults = true }.encodeToJsonElement(stopParams))
        put("multimodality", Json { encodeDefaults = true }.encodeToJsonElement(org.jetbrains.bio.qfarm.params.multimodalityParams))
        put("final_front", Json { encodeDefaults = true }.encodeToJsonElement(org.jetbrains.bio.qfarm.params.finalFrontParams))
        put("dedupe", Json { encodeDefaults = true }.encodeToJsonElement(org.jetbrains.bio.qfarm.params.dedupeParams))
        put("cheap_scan", Json { encodeDefaults = true }.encodeToJsonElement(org.jetbrains.bio.qfarm.params.cheapScanParams))
        put("rhs", buildJsonObject {
            put("attribute", columnNames[rightAttrIndex])
            put("lo", num(rightGene.lowerBound))
            put("hi", num(rightGene.upperBound))
            // the request behind lo / hi when it was applied to this data (search; validate --rhs-from recompute)
            org.jetbrains.bio.qfarm.params.rhsSpec?.let { put("given", "${it.option} ${it.value}") }
        })
        put("dataset", buildJsonObject {
            put("path", dataPath)
            put("sha256", dataPath?.let { sha256(File(it)) })
            put("n_rows", labels.size)
            put("columns", JsonArray(columnNames.map(::JsonPrimitive)))
            put("n_pos", nPos)
            put("n_neg", labels.size - nPos)
        })
        put("conventions", buildJsonObject {
            put("interval", "closed: lo <= x <= hi (rule conditions and rhs label)")
            put("score_tolerance", num(1e-6))
            if (validationOf != null) put("validation", "validate only: node.validation.status = OK, MISSING:<attributes>, " +
                    "ROC_FAIL, DIST_FAIL (distance >= distance_threshold) or PARENT_FAIL (a failed ancestor); distance = " +
                    "smoothed-Spearman distance to the validated run's rule; metadata.validation_of = the validated run")
            put("nan", "rows with NaN RHS are dropped at load; NaN in an LHS attribute used by a rule aborts the run")
            put("roc_scores", "per-row score over the rule set given by parameters.rocComparison: metadata.final_front.score " +
                    "COUNT = number of covering rules; GAIN = confidence of the covering rule with the smallest support (base " +
                    "rate if none); FITTED = sum of node.rules[].weight of the covering rules (MERGE / CHILD_PLUS_PARENT: " +
                    "weights refitted on the combined rules)")
            put(
                "dedupe",
                "metadata.dedupe (--dedupe; ROWS = rules selecting the same rows are reduced to one, OFF = all kept): " +
                        "node.evolution.dedupe_final_removed = rules removed from the full evolution's final front as " +
                        "duplicates (the earliest epoch, fewest conditions, best Wilson lower bound is kept)."
            )
            put(
                "final_front",
                "node.final_front (FULL evolutions with metadata.final_front.score other than COUNT; null otherwise): score, " +
                        "intercept of the fit. node.rules[].weight: non-negative logistic weight of the rule (score FITTED). " +
                        "fit_converged / fit_kkt: whether the weight fit reached the optimum (largest projected-gradient " +
                        "component); fit_fallback: the fitted score ranked the training rows worse than the count score of the " +
                        "same rules by more than fitFallbackGap, so all weights were set to 1 (the count score). fit_rules: rules " +
                        "of the fit; with parameters.rocComparison MERGE / CHILD_PLUS_PARENT the fit (and intercept, status) is " +
                        "the one on the parent + child (merged) rules that scores the rows, node.rules[].weight is each node " +
                        "rule's weight in it (null when the merge dropped the rule) and the parent rules' weights are not listed."
            )
            put(
                "evolution",
                "node.evolution: the FULL evolution that produced the node's front. max_generations is the cap of " +
                        "every epoch (each online epoch is a run with its own cap and stop criterion); generations is the " +
                        "total over the epochs_run epochs, so it can exceed max_generations (at most epochs_run x " +
                        "max_generations); stop_generation is the generation of epoch 1 on which the " +
                        "criterion fired (null if never). seconds: wall-clock time of the evolution (evolutions run in " +
                        "parallel); evolve_seconds: Jenetics engine time only. " +
                        "summary.evolutions: the same summed per phase over all evolutions of the run, retained or not."
            )
            put(
                "epochs",
                "node.rules[].epoch: the online epoch that found the rule; node.rules is the union of the kept epochs (rules " +
                        "of epochs 2+ are not dominated-filtered against epoch 1 under raw counts; with MERGE and in node labels " +
                        "the parent's and the child's epoch-1 rules are Pareto-merged and the epoch 2+ rules of both are added " +
                        "as they are). summary.epochs / summary.epochs_cheap: epoch counts of the full and of the cheap evolutions."
            )
            put(
                "cheap",
                "node.cheap: how the cheap phase ranked this addition among the candidates of its parent. phase: " +
                        "metadata.cheap_scan.phase (EVOLUTION = cheap evolution, SCAN = exact box scan); auc: its cheap AUC " +
                        "(the --cheap-score of the cheap rules or boxes); rank: its rank among candidates (1 = best); " +
                        "seconds: wall time of its cheap evolution or scan (they run in parallel); epochs_run / epochs_kept: " +
                        "its cheap online epochs. SCAN only: boxes = the kept boxes (epoch, support, positives, lo/hi per " +
                        "attribute in node attribute order), they seed the full evolution when metadata.cheap_scan.seeds; " +
                        "boxes_evaluated = boxes offered to the Pareto sets." +
                        " summary.cheap_scans: count and summed seconds of the scans of the run."
            )
            put(
                "stop_criterion",
                "metadata.stop_criterion: settings of the criterion named in stop_criterion.criterion. crowding-stability " +
                        "(Rudenko and Schoenauer 2004): d(l) = largest finite crowding distance among the distinct " +
                        "non-dominated (support, confidence) points of generation l; fires when the standard deviation of " +
                        "d over the last windowLength generations is at most the limit, from minGenerations on. " +
                        "limit = max(maxStdDev, limitPerIndividual / population), per evolution with its own population."
            )
        })
    }

    file.bufferedWriter().use { w ->
        fun line(o: JsonObject) = w.appendLine(Json.encodeToString(JsonObject.serializer(), o))

        line(metadata)

        // node lines in depth-first order; built in parallel (the front metrics are the costly part), written in order
        val nodes = ArrayList<RuleTreeNode>()
        fun visit(node: RuleTreeNode) {
            if (node.additionAttrIndex != null && node.steps.isNotEmpty()) nodes += node
            node.children.forEach(::visit)
        }
        visit(root)
        // in chunks, so that only a few hundred node lines (each with a full front) are held in memory at a time
        for (chunk in nodes.chunked(256)) {
            val encoded = chunk.parallelStream().map { node ->
                Json.encodeToString(JsonObject.serializer(), nodeJson(node, pathOf(node), node.steps.last(), nIdOf[node]))
            }.toList()
            for (s in encoded) w.appendLine(s)
        }

        line(buildJsonObject {
            put("type", "summary")
            put("runName", hp.runName)
            put("totalRuntimeSeconds", num(runtimeSeconds))
            put("evolutions", buildJsonObject {
                for ((phase, t) in EvolutionTotals.snapshot()) put(phase.name, buildJsonObject {
                    put("count", t.evolutions)
                    put("generations", t.generations)
                    put("seconds", num(t.seconds))
                    put("evolve_seconds", num(t.evolveSeconds))
                })
            })
            put("epochs", buildJsonObject {
                for ((k, v) in org.jetbrains.bio.qfarm.evolution.coverage.EpochTotals.snapshot()) put(k, v)
            })
            put("epochs_cheap", buildJsonObject {
                for ((k, v) in org.jetbrains.bio.qfarm.evolution.coverage.CheapEpochTotals.snapshot()) put(k, v)
            })
            put("cheap_scans", org.jetbrains.bio.qfarm.evolution.search.ScanTotals.snapshot().let { (count, sec) ->
                buildJsonObject { put("count", count); put("seconds", num(sec)) }
            })
            if (skippedParentFail != null)
                put("skipped_parent_fail", JsonArray(skippedParentFail.map { a -> JsonArray(a.map(::JsonPrimitive)) }))
            put("finishedAt", Instant.now().toString())
        })
    }
}

private fun nodeJson(
    node: RuleTreeNode,
    path: List<Int>,
    step: RuleStep,
    nId: Int?
): JsonObject = buildJsonObject {
    val meta = step.meta
    val deLong = meta["deLong"] as? DeLongResult
    val front = step.scoredFront.front

    put("type", "node")
    put("createdAt", step.createdAt.toString())
    put("key", nodeKey(path))
    put("nID", nId)
    put("parent_key", if (path.size > 1) nodeKey(path.dropLast(1)) else null)
    put("depth", path.size)
    put("attributes", JsonArray(path.map { JsonPrimitive(columnNames[it]) }))
    put("children", JsonArray(node.children.map { JsonPrimitive(nodeKey(path + it.additionAttrIndex!!)) }))
    put("test", if (path.size == 1) "random_auc_baseline" else "delong")
    put("auc", num(meta["auc"] as? Double))
    put("parent_auc", num(deLong?.auc1))
    put("delong", deLong?.let { d ->
        buildJsonObject {
            put("z", num(d.zScore))
            put("p_one_sided", num(d.pOneSided))
            put("p_two_sided", num(d.pTwoSided))
            put("var_parent", num(d.variance1))
            put("var_child", num(d.variance2))
            put("covariance", num(d.covariance))
        }
    } ?: JsonNull)
    put("test_auc", num(meta["testAuc"] as? Double))
    put("random_auc_p", num(meta["randomAucP"] as? Double))
    put("random_auc_p_adjusted", num(meta["randomAucAdjustedP"] as? Double))
    put("cheap", (meta["cheap"] as? org.jetbrains.bio.qfarm.evolution.search.CheapCandidate)?.let { c -> cheapJson(c, meta) } ?: JsonNull)
    if (meta.containsKey("failure")) {                       // validate: the node's verdict
        val v = org.jetbrains.bio.qfarm.output.validate.verdictOf(node)
        put("validation", buildJsonObject {
            put("status", v.status)
            put("distance", num(v.distance))
            put("distance_threshold", num(meta["distributionThreshold"] as? Double))
        })
    }
    val ruleEpochs = step.scoredFront.evolution?.ruleEpochs?.takeIf { it.size == front.size() }

    put("n_rules", front.size())
    put("evolution", step.scoredFront.evolution?.let(::evolutionJson) ?: JsonNull)
    val sel = step.scoredFront.selection
    put("rules", rulesJson(front, ruleEpochs, sel?.weights?.takeIf { it.size == front.size() }))
    put("final_front", sel?.let { s -> buildJsonObject {
        put("score", org.jetbrains.bio.qfarm.params.finalFrontParams.score.name)
        put("intercept", num(s.intercept))
        put("fit_converged", s.fitConverged?.let { JsonPrimitive(it) } ?: JsonNull)
        put("fit_kkt", num(s.fitKkt))
        put("fit_fallback", s.fitFallback)
        put("fit_rules", s.fitRules?.let { JsonPrimitive(it) } ?: JsonNull)
    } } ?: JsonNull)
}

/** The rules of a Pareto front, with their confusion counts on the dataset. */
private fun rulesJson(
    front: ISeq<Phenotype<AttributeGene, Vec<DoubleArray>>>,
    epochs: IntArray? = null,
    weights: DoubleArray? = null,
): JsonArray {
    if (front.isEmpty) return JsonArray(emptyList())

    val metrics = toPFSeries(front, "Child", datasetWithHeader).metrics!!
    return buildJsonArray {
        for ((i, pt) in front.withIndex()) {
            val m = metrics[i]
            val fitness = pt.fitness().data()
            val lhs = pt.genotype()[0] as RuleSideChromosome
            add(buildJsonObject {
                put("rule_id", i)
                put("support", m.tp + m.fp)
                put("confidence", num(fitness[1]))
                put("tp", m.tp)
                put("fp", m.fp)
                put("tn", m.tn)
                put("fn", m.fn)
                put("objectives", JsonArray(fitness.map(::num)))
                if (epochs != null) put("epoch", epochs[i])
                if (weights != null) put("weight", if (weights[i].isNaN()) JsonNull else num(weights[i]))
                put("conditions", buildJsonArray {
                    for (g in lhs) if (g != null && !g.isDefault) add(buildJsonObject {
                        put("attribute", columnNames[g.attributeIndex])
                        put("kind", if (discreteInfo.isDiscrete[g.attributeIndex]) "discrete" else "numeric")
                        put("lo", num(g.lowerBound))
                        put("hi", num(g.upperBound))
                        put("p_lo", num(g.pLeft))
                        put("p_hi", num(g.pRight))
                    })
                })
            })
        }
    }
}

private fun evolutionJson(e: EvolutionStats): JsonObject = buildJsonObject {
    put("phase", e.phase.name)
    put("population_size", e.populationSize)
    put("max_generations", e.maxGenerations)
    put("generations", e.generations)
    put("epochs_run", e.epochs?.epochsRun ?: 1)
    put("seconds", num(e.seconds))
    put("evolve_seconds", num(e.evolveSeconds))
    put("stop_generation", e.stopGeneration)
    put("dedupe_final_removed", e.dedupeFinalRemoved)
}

fun sha256(file: File): String? = runCatching {
    val md = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { s ->
        val buf = ByteArray(1 shl 16)
        while (true) {
            val n = s.read(buf)
            if (n < 0) break
            md.update(buf, 0, n)
        }
    }
    md.digest().joinToString("") { "%02x".format(it) }
}.getOrNull()

/** node.cheap: the cheap phase's result for the node's addition (see conventions.cheap). */
private fun cheapJson(c: org.jetbrains.bio.qfarm.evolution.search.CheapCandidate, meta: Map<String, Any?>): JsonObject = buildJsonObject {
    put("phase", org.jetbrains.bio.qfarm.params.cheapScanParams.phase.name)
    put("auc", num(c.auc))
    put("rank", meta["cheapRank"] as? Int)
    put("candidates", meta["cheapCandidates"] as? Int)
    put("seconds", num(c.seconds))
    put("epochs_run", c.epochs?.epochsRun)
    put("epochs_kept", c.epochs?.epochsKept)
    if (org.jetbrains.bio.qfarm.params.cheapScanParams.scan) {
        put("boxes_evaluated", c.boxesEvaluated)
        put("boxes", buildJsonArray {
            for (b in c.boxes) add(buildJsonObject {
                put("epoch", b.epoch)
                put("support", b.support)
                put("positives", b.positives)
                put("lo", JsonArray(b.lo.map { num(it) }))
                put("hi", JsonArray(b.hi.map { num(it) }))
            })
        })
    }
}
