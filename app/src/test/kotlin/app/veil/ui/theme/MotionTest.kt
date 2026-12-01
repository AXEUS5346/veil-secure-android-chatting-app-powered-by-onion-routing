package app.veil.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionTest {

    @Test
    fun emphasizedPathHitsDocumentedAnchors() {
        assertEquals(0f, Motion.Emphasized.transform(0f), 0f)
        assertEquals(0.4f, Motion.Emphasized.transform(1f / 6f), 0.0001f)
        assertEquals(1f, Motion.Emphasized.transform(1f), 0f)
    }

    @Test
    fun emphasizedPathIsBoundedAndMonotonic() {
        var previous = 0f
        for (step in 0..1_000) {
            val value = Motion.Emphasized.transform(step / 1_000f)
            assertTrue(value in 0f..1f)
            assertTrue(value >= previous)
            previous = value
        }
    }

    @Test
    fun frameworkInterpolatorsUseQuadraticDefaults() {
        assertEquals(0.75f, Motion.AndroidDecelerate.transform(0.5f), 0.0001f)
        assertEquals(0.25f, Motion.AndroidAccelerate.transform(0.5f), 0.0001f)
        assertEquals(0.4375f, Motion.AndroidDecelerate.transform(0.25f), 0.0001f)
        assertEquals(0.0625f, Motion.AndroidAccelerate.transform(0.25f), 0.0001f)
    }
}
