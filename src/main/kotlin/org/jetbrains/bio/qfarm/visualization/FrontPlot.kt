package org.jetbrains.bio.qfarm.visualization

import org.jetbrains.bio.qfarm.params.RESET
import org.jetbrains.bio.qfarm.params.YELLOW
import org.jetbrains.bio.qfarm.datasetWithHeader
import org.jetbrains.bio.qfarm.evaluation.random.RandomAucBaseline
import org.jetbrains.bio.qfarm.evolution.ScoredFront
import org.jetbrains.bio.qfarm.evaluation.fronts.toPFSeries
import org.jetbrains.bio.qfarm.statistics.delong.AUC
import org.jetbrains.bio.qfarm.statistics.delong.DeLong
import org.jetbrains.bio.qfarm.statistics.delong.DeLongResult

/** The combined page (Pareto front next to the ROC curves, or the random-AUC histogram at depth 1). */
data class RenderedFrontPlots(
    val combinedUrl: String
)

fun renderFrontPlots(
    parentScoredFront: ScoredFront?,
    childScoredFront: ScoredFront,
    attrs: List<Int>,
    deLong: DeLongResult?,
    title: String,
    meta: Map<String, Any?> = emptyMap()
): RenderedFrontPlots? {
    return try {
        val isLevel1 = attrs.size == 1

        val hasRealParent =
            parentScoredFront?.front != null && !parentScoredFront.front.isEmpty

        val parentName = if (hasRealParent) "Parent" else null

// ---------- PF plot ----------
        // each rule carries its epoch (marker shape and tooltip)
        fun epochsOf(sf: ScoredFront) = sf.evolution?.ruleEpochs?.takeIf { it.size == sf.front.size() }

        val pfSeries = buildList {
            if (hasRealParent) {
                add(toPFSeries(parentScoredFront!!.front, "Parent", datasetWithHeader).copy(epochs = epochsOf(parentScoredFront)))
            }

            add(toPFSeries(childScoredFront.front, "Child").copy(epochs = epochsOf(childScoredFront)))
        }

        val pfPlot = buildParetoFrontPlotCombined(
            pfSeries,
            title = title
        )

        val filename = attrsToFileName(attrs)

        val pfUrl = FrontStore.saveAndUrl(pfPlot, "${filename}_pf")
            ?: return null



        // ---------- ROC / AUC plot ----------
        val secondPlotUrl = if (isLevel1) {

            RandomAucBaseline.requireReady()

            // the histogram is the test: the observed AUC is the one tested against the baseline
            val childAuc =
                (meta["testAuc"] as? Double)
                    ?: (meta["auc"] as? Double)
                    ?: AUC.compute(datasetWithHeader.labels, childScoredFront.scores)

            val rawP = meta["randomAucP"] as? Double
            val adjP = meta["randomAucAdjustedP"] as? Double

            val aucDistPlot = buildRandomAucDistributionPlot(
                randomAucs = RandomAucBaseline.aucs,
                observedAuc = childAuc,
                title = buildString {
                    appendLine("Level-1 random AUC baseline")
                    val nodeAuc = meta["auc"] as? Double
                    if (nodeAuc != null && nodeAuc != childAuc) {
                        append("Test AUC (count)=%.4f | node AUC=%.4f".format(childAuc, nodeAuc))
                    } else {
                        append("Child AUC=%.4f".format(childAuc))
                    }

                    if (rawP != null) {
                        append(" | raw p=%.4g".format(rawP))
                    }

                    if (adjP != null) {
                        append(" | adj p=%.4g".format(adjP))
                    }
                }
            )

            FrontStore.saveAndUrl(aucDistPlot, "${filename}_auc_dist")
                ?: return null

        } else {

            val labels = datasetWithHeader.labels
            val effectiveParentScores = parentScoredFront!!.scores

            val rocSeries: List<Pair<String, DoubleArray>> = buildList {
                add("Parent" to effectiveParentScores)
                add("Child" to childScoredFront.scores)
            }

            val effectiveDeLong = deLong
                ?: DeLong.compare(
                    labels,
                    effectiveParentScores,
                    childScoredFront.scores
                )

            val rocTitle = buildString {
                appendLine(
                    "AUC: $parentName=%.3f | Child=%.3f"
                        .format(effectiveDeLong.auc1, effectiveDeLong.auc2)
                )
                appendLine(
                    "Var: %.5f | %.5f"
                        .format(effectiveDeLong.variance1, effectiveDeLong.variance2)
                )
                appendLine("Cov: %.5f".format(effectiveDeLong.covariance))
                append(
                    "Δ=%.4f | z=%.2f | p=%.5f".format(
                        effectiveDeLong.auc2 - effectiveDeLong.auc1,
                        effectiveDeLong.zScore,
                        effectiveDeLong.pOneSided
                    )
                )
            }

            val rocPlot = buildROCPlot(
                rocSeries,
                labels,
                title = rocTitle
            )

            FrontStore.saveAndUrl(rocPlot, "${filename}_roc")
                ?: return null
        }

        // ---------- Combined wrapper ----------
        val combinedUrl = saveCombinedHtmlHorizontal(
            pfUrl = pfUrl,
            rocUrl = secondPlotUrl,
            filename = filename,
            secondTitle = if (isLevel1) "Random AUC baseline" else "ROC Curves"
        ) ?: return null

        RenderedFrontPlots(
            combinedUrl = combinedUrl
        )

    } catch (t: Throwable) {
        println("${YELLOW}[⚠️ Couldn’t render plot: ${t.message}]${RESET}")
        null
    }
}
