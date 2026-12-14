package org.jetbrains.bio.qfarm.util.validate

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.jetbrains.bio.qfarm.output.logs.RHS
import org.jetbrains.bio.qfarm.output.logs.RuleTreeRow
import org.jetbrains.bio.qfarm.output.logs.RunMetadata
import org.jetbrains.bio.qfarm.params.HyperParameters
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

class JSONLoaderTest {

    private fun row(rule: List<String>, createdAt: String) = RuleTreeRow(
        rule = rule, addition = rule.last(), depth = rule.size, deltaArea = 0.0, totalArea = 0.0,
        deLong = null, label = null, frontUrl = null, createdAt = createdAt
    )

    @Test
    fun `rules are replayed by depth, then by creation time read as an Instant`() {
        // Instant.toString drops trailing zeros: as strings "05Z" > "05.5Z" and "05.1Z" > "05.12Z"
        val rows = listOf(
            row(listOf("a", "b"), "2026-12-11T10:00:05Z"),
            row(listOf("a"), "2026-12-11T10:00:04Z"),
            row(listOf("c"), "2026-12-11T10:00:05.1Z"),
            row(listOf("a", "d"), "2026-12-11T10:00:05.12Z"),
            row(listOf("e"), "2026-12-11T10:00:04.5Z"),
        )
        val json = Json { encodeDefaults = true }
        val file = File.createTempFile("qfarm-log", ".jsonl").apply { deleteOnExit() }
        file.bufferedWriter().use { w ->
            w.appendLine(json.encodeToString(RunMetadata(rhs = RHS("y", 0.0, 1.0), hyperparameters = HyperParameters(), timestamp = "t")))
            rows.forEach { w.appendLine(json.encodeToString(it)) }
        }
        val order = loadRulesJson(file.path).rules.map { it.rule.joinToString("+") }
        assertEquals(listOf("a", "e", "c", "a+b", "a+d"), order)
    }
}
