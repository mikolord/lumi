package club.netcraze.phototv

import org.junit.Assert.assertEquals
import org.junit.Test

class MobileQueueProgressTest {
    @Test fun idleAndCompletedQueuesAreDifferent() {
        val empty = MobileQueueProgress(0, 0, 0, 0, 0, false)
        assertEquals(0, empty.percent(0, false))
        assertEquals(100, empty.copy(finished = 8).percent(0, false))
    }

    @Test fun historyAndDuplicateCheckNeverAdvanceTheCurrentUpload() {
        val state = MobileQueueProgress(3, 500, 35, 2, 1, true)
        assertEquals(25, state.percent(95, checking = true))
        assertEquals(25, state.copy(currentPending = false).percent(99, false))
        assertEquals(40, state.percent(60, checking = false))
        assertEquals(99, state.copy(pending = 1).percent(100, false))
    }
}
