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

const val TREE_JSON_SCHEMA_VERSION = 7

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
fun writeTreeJsonl(root: RuleTreeNode, file: File, startedAt: Instant, runtimeSeconds: Double) {
    val labels = datasetWithHeader.labels
    val nPos = labels.count { it == 1 }
    val nIdOf = buildExportRows(root, columnNames).second.entries.associate { (id, n) -> n to id }
    val dataPath = hp.dataPath

    val metadata = buildJsonObject {
        put("type", "metadata")
        put("schema_version", TREE_JSON_SCHEMA_VERSION)
        put("qfarm_commit", gitCommit())
        put("startedAt", startedAt.toString())
        put("parameters", Json { encodeDefaults = true }.encodeToJsonElement(hp))
        put("stop_criterion", Json { encodeDefaults = true }.encodeToJsonElement(stopParams))
        put("multimodality", Json { encodeDefaults = true }.encodeToJsonElement(org.jetbrains.bio.qfarm.params.multimodalityParams))
        put("final_front", Json { encodeDefaults = true }.encodeToJsonElement(org.jetbrains.bio.qfarm.params.finalFrontParams))
        put("dedupe", Json { encodeDefaults = true }.encodeToJsonElement(org.jetbrains.bio.qfarm.params.dedupeParams))
        put("rhs", buildJsonObject {
            put("attribute", columnNames[rightAttrIndex])
            put("lo", num(rightGene.lowerBound))
            put("hi", num(rightGene.upperBound))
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
            put("nan", "rows with NaN RHS are dropped at load; NaN in an LHS attribute used by a rule aborts the run")
            put("roc_scores", "per-row score over the rule set given by parameters.rocComparison: metadata.final_front.score " +
                    "COUNT = number of covering rules; GAIN = confidence of the covering rule with the smallest support (base " +
                    "rate if none); FITTED = sum of node.rules[].weight of the covering rules (MERGE / CHILD_PLUS_PARENT: " +
                    "weights refitted on the combined rules)")
            put(
                "dedupe",
                "metadata.dedupe (--dedupe; key null = as before): node.evolution.dedupe_final_removed = rules removed from the " +
                        "full evolution's final front as duplicates (the earliest epoch, fewest conditions, best Wilson lower bound " +
                        "is kept); dedupe_replaced = duplicates replaced in the population over all generations " +
                        "(--dedupe-when generation), dedupe_seconds = the time that took (part of seconds)."
            )
            put(
                "final_front",
                "node.final_front (FULL evolutions with metadata.final_front.mode other than ALL or score other than COUNT; " +
                        "null otherwise): node.rules are the reported rules (they drive ROC, DeLong, MERGE, front distance, " +
                        "labels and plots); node.rules_not_selected are the other rules of the evolution with a reason; " +
                        "children were seeded with both. k = target number of rules; quotas = THIN rules per epoch; " +
                        "lambda = LASSO penalty of the selection; duplicates = rules with the same covered rows as a " +
                        "simpler rule. node.rules[].weight: logistic weight of the rule (LASSO modes or score FITTED). " +
                        "fit_converged / fit_kkt: whether the weight fit reached the optimum (largest projected-gradient " +
                        "component); fit_fallback: the fitted score ranked the training rows worse than the count score of the " +
                        "same rules by more than fitFallbackGap, so all weights were set to 1 (the count score)."
            )
            put(
                "evolution",
                "node.evolution: the FULL evolution that produced the node's front. generations < max_generations " +
                        "only when the stop criterion ended it (stop_mode STOP); stop_generation is the first generation " +
                        "the criterion fired (null if never or OFF). seconds: wall-clock time of the evolution (evolutions " +
                        "run in parallel); evolve_seconds: Jenetics engine time only, without stop-criterion logging. " +
                        "summary.evolutions: the same summed per phase over all evolutions of the run, retained or not."
            )
            put(
                "rules_at_stop",
                "node.rules_at_stop: LOG_ONLY only, the Pareto front at evolution.stop_generation, i.e. the rules an " +
                        "early stop would report, same format as node.rules (node.rules is then the front after " +
                        "max_generations). null in STOP (node.rules already is the front at the stop), in OFF, and when " +
                        "the criterion never fired."
            )
            put(
                "multimodality",
                "node.multimodality (FULL evolutions with metadata.multimodality.mode LOG_ONLY or EPOCHS, null with OFF): " +
                        "epochs[] = one entry per epoch run (epoch 1 = the evolution as before; kept = false when its rules " +
                        "raised auc_best_lower_bound by less than minAucGain and were dropped); coverage_tests[] = the test " +
                        "after epoch after_epoch (go: the unexplained positives still form a significant region; box: that " +
                        "region in percentiles per attribute; p_value = (1 + shuffles at least as large) / (1 + shuffles)). " +
                        "auc_best_lower_bound: AUC of the node's rules with rows scored by the best Wilson lower bound of the " +
                        "covering rules. node.rules[].epoch: the epoch that found the rule; node.rules is the union of the " +
                        "kept epochs (rules of epochs 2+ are not dominated-filtered against epoch 1 under raw counts; with MERGE " +
                        "and in node labels the parent's and the child's epoch-1 rules are Pareto-merged and the epoch 2+ rules " +
                        "of both are added as they are)."
            )
            put(
                "cheap_candidates",
                "node.cheap_candidates: the cheap evolutions run when the node was expanded (its candidate children), best " +
                        "cheap AUC first: attribute, cheap_auc (rows scored by metadata.final_front.score when cheapScore is " +
                        "true, else by the count of covering rules), epochs (more than 1 only with metadata.multimodality.cheap), " +
                        "selected (became a child candidate for the full evolution). summary.root_cheap_candidates: the same " +
                        "for the root. summary.epochs_cheap: epoch counts of all cheap evolutions, like summary.epochs for the full ones."
            )
            put(
                "timings",
                "summary.timings: seconds and calls per part of the run, summed over calls and threads (evolutions run in " +
                        "parallel, so sums can exceed totalRuntimeSeconds). STAGE.* = wall clock of the run stages; CHEAP.* and " +
                        "FULL.* = parts of the evolutions of that phase (epoch1.engine, epochs.*, dedupe.*, " +
                        "final_front_selection_fit, scores, oracle_build, stop_monitor, delong, ...); FIT.* = parts of the " +
                        "weight fit; COVERAGE.* = the coverage test; BASELINE.total = the level-1 random baseline; OUTPUT.* = " +
                        "writing the result files."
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

        fun visit(node: RuleTreeNode) {
            val step = node.steps.lastOrNull()
            if (node.additionAttrIndex != null && step != null) line(nodeJson(node, pathOf(node), step, nIdOf[node]))
            node.children.forEach(::visit)
        }
        visit(root)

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
            put("root_cheap_candidates", cheapJson(emptyList()))
            // time per part of the run (summed over calls and threads), see util/Timings
            put("timings", buildJsonObject {
                for ((k, v) in org.jetbrains.bio.qfarm.util.Timings.snapshot()) put(k, buildJsonObject {
                    put("seconds", num(v.first)); put("calls", v.second)
                })
            })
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
    put("random_auc_p", num(meta["randomAucP"] as? Double))
    put("random_auc_p_adjusted", num(meta["randomAucAdjustedP"] as? Double))
    put("delta_area", num(meta["deltaArea"] as? Double))
    put("total_area", num(meta["totalArea"] as? Double))
    val stopFront = step.scoredFront.evolution?.stopFront
    val ruleEpochs = step.scoredFront.evolution?.ruleEpochs?.takeIf { it.size == front.size() }

    put("n_rules", front.size())
    put("n_rules_at_stop", stopFront?.size())
    put("evolution", step.scoredFront.evolution?.let(::evolutionJson) ?: JsonNull)
    put("multimodality", step.scoredFront.evolution?.epochs?.let { epochsJson(it, path) } ?: JsonNull)
    put("cheap_candidates", cheapJson(path))
    val sel = step.scoredFront.selection
    put("rules", rulesJson(front, ruleEpochs, sel?.weights?.takeIf { it.size == front.size() }))
    put("rules_at_stop", stopFront?.let { rulesJson(it) } ?: JsonNull)
    put("final_front", sel?.let { s -> buildJsonObject {
        put("mode", s.mode.name)
        put("score", org.jetbrains.bio.qfarm.params.finalFrontParams.score.name)
        put("k", s.k)
        put("n_all", s.front.size() + s.dropped.size())
        put("n_reported", s.front.size())
        put("duplicates", s.duplicates)
        put("quotas", s.quotas?.let { q -> JsonArray(q.map(::JsonPrimitive)) } ?: JsonNull)
        put("lambda", num(s.lambda))
        put("protected", s.protectedCount)
        put("intercept", num(s.intercept))
        put("seconds", num(s.seconds))
        put("fit_converged", s.fitConverged?.let { JsonPrimitive(it) } ?: JsonNull)
        put("fit_kkt", num(s.fitKkt))
        put("fit_fallback", s.fitFallback)
    } } ?: JsonNull)
    put("rules_not_selected", sel?.let { s ->
        val arr = rulesJson(s.dropped, s.droppedEpochs)
        JsonArray(arr.mapIndexed { i, r -> JsonObject(r.jsonObject + ("reason" to JsonPrimitive(s.droppedReasons[i]))) })
    } ?: JsonNull)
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
                if (weights != null) put("weight", num(weights[i]))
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

private fun epochsJson(s: org.jetbrains.bio.qfarm.evolution.coverage.EpochsSummary, path: List<Int>): JsonObject = buildJsonObject {
    put("mode", s.mode.name)
    put("epochs_run", s.epochsRun)
    put("epochs_kept", s.epochsKept)
    put("cap_hit", s.capHit)
    put("auc_best_lower_bound", num(s.aucBestLowerBound))
    put("epochs", buildJsonArray {
        for (e in s.epochs) add(buildJsonObject {
            put("epoch", e.epoch)
            put("generations", e.generations)
            put("stop_generation", e.stopGeneration)
            put("front_rules", e.frontRules)
            put("accepted_rules", e.acceptedRules)
            put("kept", e.kept)
            put("auc_gain", num(e.aucGain))
        })
    })
    put("coverage_tests", buildJsonArray {
        for (t in s.tests) add(buildJsonObject {
            val r = t.result
            put("after_epoch", t.afterEpoch)
            put("go", r.go)
            put("p_value", num(r.pValue))
            put("observed", num(r.observed))
            put("null_max", num(r.nullMax))
            put("unexplained_positives", r.unexplainedPositives)
            put("regions", r.regions)
            put("skipped", r.skipped)
            put("space", r.space)
            put("bins", r.bins)
            put("box", r.box?.let { box ->
                buildJsonObject {
                    for ((j, b) in box.withIndex()) if (j < path.size) put(columnNames[path[j]], JsonArray(listOf(num(b.first), num(b.second))))
                }
            } ?: JsonNull)
        })
    })
}

/** Cheap candidates evaluated when the node of [path] was expanded (its possible children), best cheap AUC first. */
private fun cheapJson(path: List<Int>): JsonElement =
    org.jetbrains.bio.qfarm.evolution.search.CheapLog.of(path)?.let { list ->
        JsonArray(list.map { (cand, selected) -> buildJsonObject {
            put("attribute", columnNames[cand.attr]); put("cheap_auc", num(cand.auc)); put("epochs", cand.epochs); put("selected", selected)
        } })
    } ?: JsonNull

private fun evolutionJson(e: EvolutionStats): JsonObject = buildJsonObject {
    put("phase", e.phase.name)
    put("population_size", e.populationSize)
    put("max_generations", e.maxGenerations)
    put("generations", e.generations)
    put("seconds", num(e.seconds))
    put("evolve_seconds", num(e.evolveSeconds))
    put("stop_mode", e.stopMode.name)
    put("stop_generation", e.stopGeneration)
    put("dedupe_replaced", e.dedupeReplaced)
    put("dedupe_seconds", num(e.dedupeSeconds))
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

private fun gitCommit(): String? = runCatching {
    val p = ProcessBuilder("git", "rev-parse", "HEAD").redirectErrorStream(true).start()
    p.inputStream.bufferedReader().readText().trim().takeIf { p.waitFor() == 0 }
}.getOrNull()
