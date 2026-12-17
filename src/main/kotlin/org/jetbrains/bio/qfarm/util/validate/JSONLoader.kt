package org.jetbrains.bio.qfarm.util.validate

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.bio.qfarm.output.logs.RuleTreeRow
import org.jetbrains.bio.qfarm.output.logs.RunMetadata
import java.io.File

private fun parseInstantOrNull(s: String): java.time.Instant? =
    try { java.time.Instant.parse(s) } catch (_: java.time.format.DateTimeParseException) { null }

data class LoadedRulesFile(
    val metadata: RunMetadata,
    val rules: List<RuleTreeRow>
)

fun loadRulesJson(path: String): LoadedRulesFile {

    val file = File(path)
    require(file.exists()) { "Rules file not found: $path" }

    // older logs: settings that no longer exist are ignored, and settings a log does not contain (or removed option
    // values) take the current defaults, so a log of an earlier version is re-run with the current method, not with
    // the settings it was run with (as the README says)
    val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    var metadata: RunMetadata? = null
    val rules = mutableListOf<RuleTreeRow>()

    file.useLines { lines ->
        lines.forEachIndexed { _, line ->

            if (line.isBlank()) return@forEachIndexed

            val obj = json.parseToJsonElement(line).jsonObject
            val type = obj["type"]?.jsonPrimitive?.content

            when (type) {

                "metadata" -> {
                    // only tree.jsonl has schema_version; it sits next to the log.jsonl that validate reads (#97)
                    require("schema_version" !in obj) {
                        "this is a tree.jsonl; validate needs the run's log.jsonl: ${File(file.parentFile, "log.jsonl").path}"
                    }
                    metadata = json.decodeFromJsonElement<RunMetadata>(obj)
                }

                "rule" -> {
                    val row = json.decodeFromJsonElement<RuleTreeRow>(obj)
                    rules += row
                }

                else -> {
                    // ignore summary or unknown
                }
            }
        }
    }

    require(metadata != null) {
        "No metadata found in JSONL file"
    }
    // kotlin complaining...
    val meta = metadata!!

    // Replay order: by depth (a parent always before its children), then by creation time. createdAt is compared
    // as an Instant: Instant.toString drops trailing zeros ("...:05.1Z" vs "...:05.12Z"), so the strings do not sort
    // in time order. The sort is stable, so equal or unreadable times keep the file order.
    val sortedRules = rules.sortedWith(
        compareBy<RuleTreeRow> { it.depth }
            .thenBy { parseInstantOrNull(it.createdAt) ?: java.time.Instant.MIN }
    )

    return LoadedRulesFile(
        metadata = meta,
        rules = sortedRules
    )
}
