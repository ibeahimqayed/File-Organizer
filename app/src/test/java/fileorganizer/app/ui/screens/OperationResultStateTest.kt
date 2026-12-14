package fileorganizer.app.ui.screens

import fileorganizer.app.utils.InterstitialPolicy
import org.junit.Assert.*
import org.junit.Test

class OperationResultStateTest {
    private val state = OperationResultState()

    @Test
    fun onlyTheFirstConfirmationCountsAndTheSavedFileStaysAvailable() {
        state.success("saved")
        val result = state.outcome.value!!
        assertTrue(state.confirm(result))
        assertFalse(state.confirm(result))
        val confirmed = state.outcome.value!!
        assertTrue(confirmed.succeeded)
        assertTrue(confirmed.acknowledged)
        assertFalse(state.confirm(confirmed))
    }

    @Test
    fun failureCannotBecomeSuccessThroughItsText() {
        state.failure("Partial success: 1 of 2 files deleted")
        assertFalse(state.confirm(state.outcome.value!!))
        assertNull(state.outcome.value)
    }

    @Test
    fun dismissAndStartOverInvalidatePreviousConfirmations() {
        state.success("saved")
        val dismissed = state.outcome.value!!
        state.dismiss(dismissed)
        assertFalse(state.confirm(dismissed))
        state.success("saved")
        val previous = state.outcome.value!!
        state.clear()
        assertFalse(state.confirm(previous))
        state.success("saved")
        val current = state.outcome.value!!
        assertFalse(state.confirm(previous))
        state.dismiss(previous)
        assertTrue(state.confirm(current))
    }

    @Test
    fun repeatedFailuresAndStaleClicksCannotAdvanceAdFrequency() {
        val policy = InterstitialPolicy()
        fun wouldShow(result: OperationResult) =
            state.confirm(result) && policy.tryShowAfterSuccess(0L, adReady = true)

        repeat(5) {
            state.failure("Invalid page")
            assertFalse(wouldShow(state.outcome.value!!))
        }
        state.success("تم حفظ الملف")
        val first = state.outcome.value!!
        assertFalse(wouldShow(first))
        assertFalse(wouldShow(first))
        state.failure("Cancelled")
        assertFalse(wouldShow(state.outcome.value!!))
        state.success("تم حفظ الملف")
        assertTrue(wouldShow(state.outcome.value!!))
    }
}
