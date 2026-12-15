package org.jetbrains.bio.qfarm

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.jetbrains.bio.qfarm.output.logs.RHS
import org.jetbrains.bio.qfarm.util.parseAbsoluteRange
import kotlin.test.Test
import kotlin.test.assertEquals

class SearchRhsMetadataTest {

    @Test
    fun `absolute MAX stays open in the search metadata`() {
        val metadata = rhsMetadata(
            rhsName = "y",
            rhsRange = parseAbsoluteRange("30,MAX"),
            resolvedRange = 30.0 to 40.0
        )
        val json = Json.encodeToString(metadata)

        assertEquals(RHS("y", 30.0, null), Json.decodeFromString(json))
        assertEquals(
            RHS("y", null, 40.0),
            rhsMetadata("y", parseAbsoluteRange("MIN,40"), 10.0 to 40.0)
        )
        assertEquals(
            RHS("y", null, null),
            rhsMetadata("y", parseAbsoluteRange("MIN,MAX"), 10.0 to 40.0)
        )
    }

    @Test
    fun `numeric and percentile ranges keep their resolved bounds`() {
        assertEquals(
            RHS("y", 30.0, 40.0),
            rhsMetadata("y", parseAbsoluteRange("30,40"), 30.0 to 40.0)
        )
        assertEquals(
            RHS("y", 10.0, 40.0),
            rhsMetadata("y", null, 10.0 to 40.0)
        )
    }
}
