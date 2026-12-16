package org.jetbrains.bio.qfarm

import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** check's warning for ID-like columns (#42). */
class IdLikeColumnTest {
    private fun reasons(name: String, v: List<Double>) = idLikeReasons(name, v, v.filter { !it.isNaN() }.sorted().toDoubleArray())

    @Test
    fun `sequential integer id is flagged`() {
        val r = reasons("sample_id", (1..100).map { 100000.0 + it })
        assertNotNull(r); assertTrue("increasing" in r); assertTrue("name" in r)
    }

    @Test
    fun `shuffled unique integers are flagged without an id name`() {
        val r = reasons("SEQN", (1..50).map { it.toDouble() }.shuffled(kotlin.random.Random(1)))
        assertNotNull(r); assertTrue("whole numbers" in r)
    }

    @Test
    fun `continuous measurement is not flagged`() {
        assertNull(reasons("x", (1..100).map { it + 0.5 * kotlin.math.sin(it.toDouble()) }))
    }

    @Test
    fun `integers with repeats are not flagged`() {
        assertNull(reasons("age", (1..100).map { (20 + it % 50).toDouble() }))
    }

    @Test
    fun `few rows are not flagged by values alone`() {
        assertNull(reasons("count", (1..10).map { it.toDouble() }))
    }

    @Test
    fun `id-like names`() {
        assertNotNull(reasons("ID", listOf(1.0, 1.0, 2.0)))
        assertNotNull(reasons("patientID", listOf(1.0, 1.0, 2.0)))
        assertNull(reasons("valid", listOf(1.0, 1.0, 2.0)))
        assertNull(reasons("Idade", listOf(1.0, 1.0, 2.0)))
    }
}
