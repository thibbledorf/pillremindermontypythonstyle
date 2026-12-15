package com.pillreminder.android

import com.pillreminder.android.speech.VolumePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** AND-14: the alarm stream is only raised when below min_volume (and restored afterwards). */
class VolumePolicyTest {
    @Test
    fun raisesToCeilingOfPercentage() {
        assertEquals(4, VolumePolicy.raiseTarget(current = 1, max = 7, minVolume = 50))
        assertEquals(7, VolumePolicy.raiseTarget(current = 0, max = 7, minVolume = 150))
    }

    @Test
    fun leavesLoudEnoughStreamAlone() {
        assertNull(VolumePolicy.raiseTarget(current = 4, max = 7, minVolume = 50))
        assertNull(VolumePolicy.raiseTarget(current = 7, max = 7, minVolume = 100))
    }

    @Test
    fun zeroMeansLeaveAlone() {
        assertNull(VolumePolicy.raiseTarget(current = 0, max = 7, minVolume = 0))
        assertNull(VolumePolicy.raiseTarget(current = 0, max = 0, minVolume = 50))
    }
}
