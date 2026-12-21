package com.you.walkingtracker.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class MapFileManagerTest {
    @Test
    fun smokeTest_readsWorkspaceTurkeyPmtilesHeaderAndMetadata() {
        val candidates = listOf(
            File("../map/turkey.pmtiles"),
            File("map/turkey.pmtiles"),
        )
        val pmtiles = candidates.firstOrNull { it.exists() }
        assumeTrue("Workspace turkey.pmtiles present", pmtiles != null)
        val info = MapFileManager.readInfo(pmtiles!!)
        assertEquals(0, info.minZoom)
        assertEquals(14, info.maxZoom)
        assertTrue(info.sizeBytes > 100_000_000L)
        assertTrue(info.dataTimeFromMetadata)
        assertTrue(info.pmtilesUrl.startsWith("pmtiles://file://"))
    }
}
