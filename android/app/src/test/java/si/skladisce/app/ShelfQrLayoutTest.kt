package si.skladisce.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import si.skladisce.app.export.ShelfQrLayoutConfig
import si.skladisce.app.export.ShelfQrLayoutHelper

class ShelfQrLayoutTest {

    @Test
    fun `default range A to R and racks 0 to 3 with 3 shelves produces 216 ordered labels`() {
        val cfg = ShelfQrLayoutHelper.createDefault()
        val codes = ShelfQrLayoutHelper.buildShelfCodes(cfg)

        // 18 vrst (A..R) x 4 regali (0..3) x 3 police (0, 1, 2) = 216
        assertEquals(216, codes.size)
        assertEquals("A/0/0", codes.first())
        assertEquals("A/0/2", codes[2])
        assertEquals("A/1/0", codes[3])
        assertEquals("R/3/2", codes.last())
    }

    @Test
    fun `per-rack custom shelf counts match exact user specification`() {
        var cfg = ShelfQrLayoutHelper.applyRange(
            ShelfQrLayoutConfig(),
            letterFrom = 'A',
            letterTo = 'B',
            rackFrom = 0,
            rackTo = 2,
            defaultShelves = 3
        )
        // A/0 = 3 police -> A/0/0, A/0/1, A/0/2
        // A/1 = 2 polici -> A/1/0, A/1/1
        // A/2 = 0 (izključeno)
        cfg = ShelfQrLayoutHelper.withRackCount(cfg, 'A', 1, 2)
        cfg = ShelfQrLayoutHelper.withRackCount(cfg, 'A', 2, 0)
        cfg = ShelfQrLayoutHelper.withRackCount(cfg, 'Z', 5, 6)

        val onlyA = ShelfQrLayoutHelper.buildShelfCodes(cfg, onlyLetter = 'A')
        assertEquals(listOf("A/0/0", "A/0/1", "A/0/2", "A/1/0", "A/1/1"), onlyA)

        val onlyZ = ShelfQrLayoutHelper.buildShelfCodes(cfg, onlyLetter = 'Z')
        assertEquals(listOf("Z/5/0", "Z/5/1", "Z/5/2", "Z/5/3", "Z/5/4", "Z/5/5"), onlyZ)

        val all = ShelfQrLayoutHelper.buildShelfCodes(cfg)
        assertEquals(5 + 9 + 6, all.size)
        assertEquals(listOf('A', 'B', 'Z'), ShelfQrLayoutHelper.activeLetters(cfg))
    }

    @Test
    fun `json roundtrip preserves layout and parseShelfCode rejects out-of-range`() {
        var cfg = ShelfQrLayoutHelper.applyRange(ShelfQrLayoutConfig(), 'A', 'C', 0, 1, 4)
        cfg = ShelfQrLayoutHelper.withRackCount(cfg, 'B', 1, 2)
        val json = ShelfQrLayoutHelper.toJson(cfg)
        val restored = ShelfQrLayoutHelper.fromJson(json)

        assertEquals(ShelfQrLayoutHelper.buildShelfCodes(cfg), ShelfQrLayoutHelper.buildShelfCodes(restored))
        assertEquals(2, ShelfQrLayoutHelper.getRackCount(restored, 'B', 1))

        val parsed = ShelfQrLayoutHelper.parseShelfCode("regal:a/0/2")
        assertTrue(parsed != null && parsed.qrContent == "REGAL:A/0/2" && parsed.headerText == "REGAL A/0  |  POLICA 2")
        assertNull(ShelfQrLayoutHelper.parseShelfCode("A/6/0"))
        assertNull(ShelfQrLayoutHelper.parseShelfCode("A/0/6"))
    }
}
