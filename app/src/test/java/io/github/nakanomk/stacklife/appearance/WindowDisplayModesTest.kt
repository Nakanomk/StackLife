package io.github.nakanomk.stacklife.appearance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WindowDisplayModesTest {
    private val standard = WindowMode(0, 7, 1272, 2800, 120f)
    private val high = standard.copy(id = 9, hz = 165f)
    private val smaller = high.copy(id = 12, width = 1080, height = 2376)

    @Test fun onlyAnAdvertisedModeAtTheCurrentPhysicalResolutionCanBeRequested() {
        val modes = modesAtResolution(1272, 2800, listOf(standard, smaller, high))
        assertEquals(listOf(high, standard), modes)
        assertEquals(high.id, windowModeVote(preferredWindowMode(modes, high.key), powerSave = false))
        val noHigh = modesAtResolution(1272, 2800, listOf(standard, smaller))
        assertEquals(listOf(standard), noHigh)
        assertEquals(0, windowModeVote(preferredWindowMode(noHigh, high.key), powerSave = false))
        assertNull(preferredWindowMode(noHigh, smaller.key))
    }

    @Test fun recycledModeIdsCannotTurnAPreferenceIntoADifferentDisplayOrRate() {
        assertNull(preferredWindowMode(listOf(high.copy(displayId = 1)), high.key))
        assertNull(preferredWindowMode(listOf(high.copy(hz = 90f)), high.key))
        assertNull(preferredWindowMode(listOf(high.copy(width = 1080)), high.key))
    }

    @Test fun systemDefaultAndBatterySaverLeaveWindowSelectionToAndroid() {
        val modes = listOf(high, standard)
        assertEquals(0, windowModeVote(preferredWindowMode(modes, null), powerSave = false))
        val selected = preferredWindowMode(modes, high.key)
        assertEquals(0, windowModeVote(selected, powerSave = true))
        assertEquals(high.id, windowModeVote(selected, powerSave = false))
    }
}
