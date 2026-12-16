package org.jetbrains.bio.qfarm.visualization

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class NodeKeyTest {

    private val safe = Regex("[A-Za-z0-9._-]+")

    @Test
    fun `normal names keep the plain key`() {
        val names = listOf("X0", "X1", "age years", "BUN_mgdL", "y")
        assertEquals("X0_AND_X1", nodeKeyOf(listOf(0, 1), names))
        assertEquals("age_years_AND_BUN_mgdL", nodeKeyOf(listOf(2, 3), names))
        assertEquals("X1", nodeKeyOf(listOf(1), names))
    }

    @Test
    fun `colliding names get distinct hashed keys`() {
        val names = listOf("a b", "a_b", "X(1)", "X1", "Q1", "q1", "c")
        val keys = listOf(0, 1, 2, 3, 4, 5).map { nodeKeyOf(listOf(it), names) }
        assertEquals(keys.size, keys.toSet().size, "keys must be unique: $keys")
        // case-insensitive file systems: the keys must differ ignoring case too
        assertEquals(keys.size, keys.map { it.lowercase() }.toSet().size)
        for (k in keys) assertTrue(Regex(".+_[0-9a-f]{$KEY_HASH_LENGTH}").matches(k), k)
        // a column that does not collide keeps its plain name, also next to colliding ones in a path
        assertEquals("c", nodeKeyOf(listOf(6), names))
        assertTrue(nodeKeyOf(listOf(6, 0), names).startsWith("c_AND_a_b_"))
    }

    @Test
    fun `names that sanitize to nothing get a key`() {
        val names = listOf("%%%", "µ°", "y")
        val k0 = nodeKeyOf(listOf(0), names)
        val k1 = nodeKeyOf(listOf(1), names)
        assertNotEquals(k0, k1)
        assertTrue(safe.matches(k0) && safe.matches(k1))
    }

    @Test
    fun `long names are bounded, unique and stable`() {
        val names = (0 until 4).map { "serum_measurement_${"x".repeat(90)}_$it" }
        val k01 = nodeKeyOf(listOf(0, 1), names)
        val k02 = nodeKeyOf(listOf(0, 2), names)
        val k10 = nodeKeyOf(listOf(1, 0), names)
        for (k in listOf(k01, k02, k10)) {
            assertTrue(k.length <= HASHED_KEY_PREFIX_BYTES + 1 + KEY_HASH_LENGTH, "too long: ${k.length}")
            assertTrue(safe.matches(k))
        }
        assertEquals(setOf(k01, k02, k10).size, 3)
        assertEquals(k01, nodeKeyOf(listOf(0, 1), names.toList()))
        // longest suffix still fits the 255-byte file-name limit
        assertTrue("${k01}_auc_dist.html".length <= 255)
    }

    @Test
    fun `plain keys up to the limit stay plain`() {
        val name = "a".repeat(MAX_PLAIN_KEY_BYTES)
        assertEquals(name, nodeKeyOf(listOf(0), listOf(name, "y")))
        val longer = "a".repeat(MAX_PLAIN_KEY_BYTES + 1)
        assertNotEquals(longer, nodeKeyOf(listOf(0), listOf(longer, "y")))
    }
}
