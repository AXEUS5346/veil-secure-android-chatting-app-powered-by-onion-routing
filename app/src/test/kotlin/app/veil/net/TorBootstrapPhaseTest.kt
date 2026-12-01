package app.veil.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TorBootstrapPhaseTest {

    @Test
    fun parsesProgressTagAndSummary() {
        val phase = TorBootstrapPhase.parse(
            """PROGRESS=45 TAG=loading_descriptors SUMMARY="Loading network consensus""""
        )
        assertEquals(45, phase?.progress)
        assertEquals("loading_descriptors", phase?.tag)
        assertEquals("Loading network consensus", phase?.summary)
        assertFalse(phase!!.complete)
    }

    @Test
    fun treatsDoneOrFullProgressAsComplete() {
        assertTrue(TorBootstrapPhase.parse("""PROGRESS=100 TAG=done SUMMARY="Done"""")!!.complete)
        assertTrue(TorBootstrapPhase.parse("""PROGRESS=90 TAG=done SUMMARY="Done"""")!!.complete)
    }

    @Test
    fun rejectsPayloadsWithoutProgress() {
        assertNull(TorBootstrapPhase.parse(null))
        assertNull(TorBootstrapPhase.parse(""))
        assertNull(TorBootstrapPhase.parse("OK"))
        assertNull(TorBootstrapPhase.parse("TAG=done"))
    }

    @Test
    fun clampsOutOfRangeProgress() {
        assertEquals(100, TorBootstrapPhase.parse("PROGRESS=999 TAG=done")?.progress)
    }
}
