package org.jetbrains.bio.qfarm.statistics.delong

import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.random.Random
import java.io.File
import java.io.OutputStreamWriter
import java.io.BufferedWriter
import org.json.JSONObject
import kotlin.math.abs

/**
 * Compares DeLong with the Python reference `delong_reference.py`, which lies next to this test in the test
 * resources. The stored values below were produced by that script on the same seeded input, so the test runs no
 * Python. When DELONG_REFERENCE_PYTHON is set, the test also runs the script; see the script for how to set it up.
 */
class DeLongReferenceComparisonTest {

    private data class Reference(val auc1: Double, val auc2: Double, val z: Double, val p2: Double, val p1: Double)

    private val stored = Reference(
        auc1 = 0.49186144,
        auc2 = 0.49553568000000003,
        z = 0.3163963893879481,
        p2 = 0.7517016571641755,
        p1 = 0.37585082858208774,
    )

    private val size = 5000
    private val random = Random(42)
    private val labels = IntArray(size) { if (random.nextDouble() > 0.5) 1 else 0 }
    private val scores1 = DoubleArray(size) { random.nextDouble() }
    private val scores2 = DoubleArray(size) { random.nextDouble() }

    @Test
    fun compareAgainstPythonReference() {
        assertMatches(stored, "stored")
        val python = System.getenv("DELONG_REFERENCE_PYTHON")
        if (python != null) assertMatches(runPython(python), "live")
    }

    private fun assertMatches(ref: Reference, source: String) {
        val kotlinResult = DeLong.compare(labels, scores1, scores2)
        val tol = 1e-6

        val diffAuc1 = abs(kotlinResult.auc1 - ref.auc1)
        val diffAuc2 = abs(kotlinResult.auc2 - ref.auc2)
        val diffZ = abs(kotlinResult.zScore - ref.z)
        val diffP2 = abs(kotlinResult.pTwoSided - ref.p2)
        val diffP1 = abs(kotlinResult.pOneSided - ref.p1)

        println("---- DeLong Cross Validation ($source reference) ----")
        println("Kotlin:  $kotlinResult")
        println("Python:  $ref")
        println("Diffs:   auc1=$diffAuc1 auc2=$diffAuc2 z=$diffZ p2=$diffP2 p1=$diffP1")

        assertTrue(diffAuc1 < tol, "AUC1 mismatch ($source): $diffAuc1")
        assertTrue(diffAuc2 < tol, "AUC2 mismatch ($source): $diffAuc2")
        assertTrue(diffZ < tol, "Z mismatch ($source): $diffZ")
        assertTrue(diffP2 < tol, "P-value mismatch ($source): $diffP2")
        assertTrue(diffP1 < tol, "P-value mismatch ($source): $diffP1")
    }

    private fun runPython(python: String): Reference {
        val inputJson = JSONObject().apply {
            put("labels", labels.toList())
            put("scores1", scores1.toList())
            put("scores2", scores2.toList())
        }

        val script = File.createTempFile("delong_reference", ".py").apply { deleteOnExit() }
        val resource = javaClass.getResourceAsStream("delong_reference.py")
            ?: error("delong_reference.py not found next to ${javaClass.name} in the test resources")
        resource.use { input -> script.outputStream().use { input.copyTo(it) } }

        val process = ProcessBuilder(python, script.absolutePath)
            .redirectErrorStream(true)
            .start()

        BufferedWriter(OutputStreamWriter(process.outputStream)).use {
            it.write(inputJson.toString())
        }

        val output = process.inputStream.bufferedReader().readText().trim()
        process.waitFor()

        val json = JSONObject(output)
        return Reference(
            auc1 = json.getDouble("auc1"),
            auc2 = json.getDouble("auc2"),
            z = json.getDouble("z"),
            p2 = json.getDouble("p2"),
            p1 = json.getDouble("p1"),
        )
    }
}
