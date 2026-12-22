package org.jetbrains.bio.qfarm.output.logs

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.jetbrains.bio.qfarm.params.HyperParameters
import org.jetbrains.bio.qfarm.params.StopCriterionParams
import org.jetbrains.bio.qfarm.params.stopParams
import org.jetbrains.bio.qfarm.columnNames
import org.jetbrains.bio.qfarm.statistics.delong.DeLongResult
import java.io.BufferedWriter
import java.io.File
import java.time.Instant


/* --------------------------- JSON persistence --------------------------- */
@Serializable
data class RuleTreeRow(
    val type: String = "rule",
    val rule: List<String>,
    val addition: String,
    val depth: Int,

    val deLong: DeLongResult?,

    val label: String?,
    val frontUrl: String?,
    val createdAt: String
)

@Serializable
data class RHS(
    val rhs: String,
    val low: Double?,
    val high: Double?,
    /** How the user gave the range (option and value); null in logs written before it was stored (#39, #89). */
    val given: org.jetbrains.bio.qfarm.params.RhsSpec? = null
)

@Serializable
data class RunMetadata(
    val type: String = "metadata",
    val rhs: RHS,
    val hyperparameters: HyperParameters,
    val timestamp: String,
    /** Rows of the run's dataset after rows with a missing RHS were dropped; null in older logs (#89). */
    val nRows: Int? = null,
    /** Stop-criterion settings of the run; null in logs written before they were stored. */
    val stopCriterion: StopCriterionParams? = null,
    /** Online-epoch settings of the run; null in logs written before they existed. */
    val multimodality: org.jetbrains.bio.qfarm.params.MultimodalityParams? = null,
    /** Row-score settings (--roc-score, --fit-ridge, --level1-score, --cheap-score); null in logs written before they existed. */
    val finalFront: org.jetbrains.bio.qfarm.params.FinalFrontParams? = null,
    /** Duplicate settings (--dedupe); null in logs written before they existed. */
    val dedupe: org.jetbrains.bio.qfarm.params.DedupeParams? = null,
    /** Cheap-phase settings (--cheap-phase); null in logs written before they existed. */
    val cheapScan: org.jetbrains.bio.qfarm.params.CheapScanParams? = null,
)

@Serializable
data class RunSummary(
    val type: String = "summary",
    val runName: String,
    val totalRuntimeSeconds: Double,
    val finishedAt: String
)

class RuleTreeJsonWriter(
    file: File
) : AutoCloseable {

    private val writer: BufferedWriter = file.bufferedWriter()
    private val json = Json { encodeDefaults = true }

    fun append(
        prefix: List<Int>,
        addition: Int,
        depth: Int,
        deLong: DeLongResult?,
        label: String?,
        frontUrl: String?,
        createdAt: Instant
    ) {
        val ruleNames =
            (prefix + addition)
                .distinct()
                .map { idx -> columnNames.getOrNull(idx) ?: "attr#$idx" }

        val row = RuleTreeRow(
            rule = ruleNames,
            addition = ruleNames.last(),
            depth = depth,

            deLong = deLong,

            label = label,
            frontUrl = frontUrl,
            createdAt = createdAt.toString()
        )

        writer.appendLine(json.encodeToString(row))
    }

    fun writeMetadata(rhs: RHS, hp: HyperParameters, nRows: Int? = null) {
        val meta = RunMetadata(
            rhs = rhs,
            hyperparameters = hp,
            timestamp = Instant.now().toString(),
            nRows = nRows,
            stopCriterion = stopParams,
            multimodality = org.jetbrains.bio.qfarm.params.multimodalityParams,
            finalFront = org.jetbrains.bio.qfarm.params.finalFrontParams,
            dedupe = org.jetbrains.bio.qfarm.params.dedupeParams,
            cheapScan = org.jetbrains.bio.qfarm.params.cheapScanParams,
        )
        writer.appendLine(json.encodeToString(meta))
        writer.flush()
    }

    fun writeSummary(runtimeSeconds: Double, runName: String) {
        val summary = RunSummary(
            runName = runName,
            totalRuntimeSeconds = runtimeSeconds,
            finishedAt = Instant.now().toString()
        )
        writer.appendLine(json.encodeToString(summary))
        writer.flush()
    }

    override fun close() {
        writer.flush()
        writer.close()
    }
}
