package com.drivedeck.launcher.maps

import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer

class MapFilesTest {

    private fun header(magic: String = "mapsforge binary OSM", headerSize: Int = 3757, version: Int = 5, fileSize: Long = 354_495): ByteArray {
        val b = ByteBuffer.allocate(36)
        b.put(magic.toByteArray(Charsets.US_ASCII).copyOf(20))
        b.putInt(headerSize).putInt(version).putLong(fileSize)
        return b.array()
    }

    @Test fun realMonacoHeaderIsValid() {
        // Values read from https://download.mapsforge.org/maps/v5/europe/monaco.map
        assertEquals(MapFiles.Check.VALID, MapFiles.checkHeader(header(), 354_495))
    }

    @Test fun truncatedDownloadIsIncomplete() {
        assertEquals(MapFiles.Check.INCOMPLETE, MapFiles.checkHeader(header(), 200_000))
    }

    @Test fun unknownLengthSkipsSizeCheck() {
        assertEquals(MapFiles.Check.VALID, MapFiles.checkHeader(header(), -1))
    }

    @Test fun wrongMagicIsRejected() {
        assertEquals(MapFiles.Check.NOT_MAPSFORGE, MapFiles.checkHeader(header(magic = "PK\u0003\u0004 zip file......"), 354_495))
        assertEquals(MapFiles.Check.NOT_MAPSFORGE, MapFiles.checkHeader(ByteArray(10), 10))
    }

    @Test fun oldOrFutureVersionsAreRejected() {
        assertEquals(MapFiles.Check.UNSUPPORTED_VERSION, MapFiles.checkHeader(header(version = 2), 354_495))
        assertEquals(MapFiles.Check.UNSUPPORTED_VERSION, MapFiles.checkHeader(header(version = 9), 354_495))
    }

    @Test fun absurdHeaderSizeIsRejected() {
        assertEquals(MapFiles.Check.NOT_MAPSFORGE, MapFiles.checkHeader(header(headerSize = 5), 354_495))
    }

    @Test fun fileNames() {
        assertEquals("india-northern-zone.map", MapFiles.safeFileName("https://x.org/maps/india-northern-zone.map?x=1"))
        assertEquals("my-area.map", MapFiles.safeFileName("my area"))
        assertEquals("India northern zone", MapFiles.prettyName("india-northern-zone.map"))
    }

    @Test fun urlRules() {
        assertEquals(MapUrls.Verdict.OK, MapUrls.check("https://download.mapsforge.org/maps/v5/europe/monaco.map"))
        assertEquals(MapUrls.Verdict.OK, MapUrls.check("  https://download.bbbike.org/osm/extract/planet_12.3,45.6_12.4,45.7.mapsforge-osm.map "))
        assertEquals(MapUrls.Verdict.NOT_HTTPS, MapUrls.check("http://download.mapsforge.org/maps/v5/europe/monaco.map"))
        assertEquals(MapUrls.Verdict.NOT_MAP_FILE, MapUrls.check("https://example.com/maps/monaco.zip"))
        assertEquals(MapUrls.Verdict.TILE_SERVER, MapUrls.check("https://tile.openstreetmap.org/1/1/1.map"))
        assertEquals(MapUrls.Verdict.TILE_SERVER, MapUrls.check("https://a.tile.openstreetmap.org/x.map"))
        assertEquals(MapUrls.Verdict.INVALID, MapUrls.check("not a url"))
    }
}
