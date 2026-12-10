package si.skladisce.app.scanner

import org.junit.Assert.assertTrue
import org.junit.Test

class NativeCameraPreviewTest {

    @Test
    fun `projectTargetBox handles bottom, right, corner and empty edge rects without throwing`() {
        val cases = listOf(
            // Točen primer iz stacktrace-a: 1 - 0.96540737 = 0.03459263 (< 0.04)
            NormRect(0.20f, 0.96540737f, 0.50f, 1.00f),
            NormRect(0.97f, 0.20f, 1.00f, 0.40f),
            NormRect(0.99f, 0.99f, 1.00f, 1.00f),
            NormRect(1.00f, 1.00f, 1.00f, 1.00f),
            NormRect(0.00f, 0.00f, 0.01f, 0.01f),
            NormRect(-0.10f, 1.10f, 1.20f, 1.30f)
        )

        for (rect in cases) {
            val vb = projectTargetBox(rect, viewW = 1080f, viewH = 1920f, imgW = 720f, imgH = 1280f)
            assertTrue("width must be positive for $rect", vb.width >= 36f)
            assertTrue("height must be positive for $rect", vb.height >= 28f)
            assertTrue("right > left for $rect", vb.right > vb.left)
            assertTrue("bottom > top for $rect", vb.bottom > vb.top)

            // Tudi majhen viewport brez crasha
            val tiny = projectTargetBox(rect, viewW = 20f, viewH = 20f, imgW = 720f, imgH = 1280f)
            assertTrue(tiny.width >= 36f && tiny.height >= 28f)
        }
    }
}
