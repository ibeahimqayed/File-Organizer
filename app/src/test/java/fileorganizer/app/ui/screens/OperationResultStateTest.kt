package fileorganizer.app.ui.screens

import fileorganizer.app.utils.InterstitialPolicy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class OperationResultStateTest {
    private val policy = InterstitialPolicy()
    private val state = OperationResultState { policy.recordSuccess() }

    @Test
    fun onlyTheFirstConfirmationCountsAndTheSavedFileStaysAvailable() = runTest {
        state.success("saved")
        val result = state.outcome.value!!
        assertTrue(state.confirm(result))
        assertEquals(1, policy.history.successes)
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
    fun dismissAndStartOverInvalidatePreviousConfirmations() = runTest {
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
    fun repeatedFailuresAndStaleClicksCannotAdvanceAdFrequency() = runTest {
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

    @Test
    fun returningAfterUnconfirmedSuccessStillCountsItOnce() = runTest {
        state.success("saved")
        state.dismiss(state.outcome.value!!)
        val restored = InterstitialPolicy(policy.history)
        assertEquals(1, restored.history.successes)
        val nextTool = OperationResultState { restored.recordSuccess() }
        nextTool.failure("invalid")
        assertFalse(nextTool.confirm(nextTool.outcome.value!!))
        assertEquals(1, restored.history.successes)
        nextTool.success("saved")
        assertFalse(restored.isShowing)
        assertTrue(nextTool.confirm(nextTool.outcome.value!!))
        assertTrue(restored.tryShowAfterSuccess(1_000, adReady = true))
    }

    @Test
    fun successIsNotVisibleUntilTheLocalWriteFinishes() = runTest {
        val saving = CompletableDeferred<Unit>()
        val saved = CompletableDeferred<Unit>()
        val pending = OperationResultState {
            saving.complete(Unit)
            saved.await()
        }
        val operation = launch { pending.success("saved") }
        saving.await()
        assertNull(pending.outcome.value)
        saved.complete(Unit)
        operation.join()
        assertTrue(pending.outcome.value!!.succeeded)
    }
}
