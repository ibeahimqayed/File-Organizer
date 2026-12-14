package fileorganizer.app.utils

import fileorganizer.app.utils.InterstitialPolicy.History
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InterstitialPolicyTest {
    private val policy = InterstitialPolicy()

    private fun InterstitialPolicy.completeAndConfirm(nowMs: Long, adReady: Boolean = true): Boolean {
        recordSuccess()
        return tryShowAfterSuccess(nowMs, adReady)
    }

    @Test
    fun confirmationsDoNotCountAsSuccessfulOperations() {
        assertFalse(policy.completeAndConfirm(0))
        assertFalse(policy.tryShowAfterSuccess(500, adReady = true))
        assertEquals(1, policy.history.successes)
        assertTrue(policy.completeAndConfirm(1_000))
        policy.onFinished(5_000)

        assertFalse(policy.completeAndConfirm(125_000))
        assertTrue(policy.completeAndConfirm(126_000))
    }

    @Test
    fun unconfirmedSuccessSurvivesRecreationAndCountsAcrossTools() {
        policy.recordSuccess()
        val restored = InterstitialPolicy(policy.history, restoredAtMs = 1_000)
        assertEquals(1, restored.history.successes)
        restored.recordSuccess()
        assertFalse(restored.isShowing)
        assertTrue(restored.tryShowAfterSuccess(2_000, adReady = true))
    }

    @Test
    fun sameBootRestoresProgressAndCooldownFromDismissal() {
        policy.recordSuccess()
        assertTrue(policy.completeAndConfirm(1_000))
        policy.onFinished(30_000)
        policy.onFinished(31_000) // Duplicate callback must not extend the cooldown.
        policy.recordSuccess()

        val restored = InterstitialPolicy(policy.history, restoredAtMs = 80_000)
        assertEquals(policy.history, restored.history)
        assertFalse(restored.completeAndConfirm(149_999))
        assertTrue(restored.completeAndConfirm(150_000))
        assertEquals(0, restored.history.successes)
    }

    @Test
    fun skippedAdsNeverQueueAShowOrBankExtraAds() {
        repeat(3) { assertFalse(policy.completeAndConfirm(it.toLong(), adReady = false)) }
        val restored = InterstitialPolicy(policy.history, restoredAtMs = 5_000)
        assertEquals(2, restored.history.successes)
        assertFalse(restored.isShowing)
        assertTrue(restored.completeAndConfirm(6_000))
        restored.onFinished(7_000)
        assertFalse(restored.completeAndConfirm(127_000))
    }

    @Test
    fun interruptedShowRestartsCooldownWithoutRestoringALiveAd() {
        policy.recordSuccess()
        assertTrue(policy.completeAndConfirm(1_000))
        assertFalse(policy.completeAndConfirm(130_000))
        assertEquals(0, policy.history.successes)

        val restored = InterstitialPolicy(policy.history, restoredAtMs = 150_000)
        assertFalse(restored.isShowing)
        assertFalse(restored.completeAndConfirm(151_000))
        assertFalse(restored.completeAndConfirm(269_999))
        assertTrue(restored.completeAndConfirm(270_000))
    }

    @Test
    fun rebootUsesNewUptimeAndPreservesCompletedOperations() {
        val saved = History(successes = 1, boot = 3, lastAdMs = 900_000)
        val restored = InterstitialPolicy(saved, boot = 4, restoredAtMs = 30_000)
        assertEquals(History(successes = 1, boot = 4, lastAdMs = 0), restored.history)
        assertFalse(restored.completeAndConfirm(119_999))
        assertTrue(restored.completeAndConfirm(120_000))
    }

    @Test
    fun invalidHistoryClampsCountsAndRestartsUncertainCooldowns() {
        val low = InterstitialPolicy(History(successes = -1, lastAdMs = -2), restoredAtMs = 5_000)
        assertEquals(History(successes = 0, lastAdMs = 5_000), low.history)
        val high = InterstitialPolicy(History(successes = 99, lastAdMs = 5_001), restoredAtMs = 5_000)
        assertEquals(History(successes = 2, lastAdMs = 5_000), high.history)
        val unknownBoot = InterstitialPolicy(History(lastAdMs = 1), boot = -1, restoredAtMs = 5_000)
        assertEquals(5_000L, unknownBoot.history.lastAdMs)
    }

    @Test
    fun expiredAdsAndInvalidTimestampsAreRejected() {
        assertTrue(InterstitialPolicy.isFresh(10_000, 10_000))
        assertTrue(InterstitialPolicy.isFresh(10_000, 3_609_999))
        assertFalse(InterstitialPolicy.isFresh(10_000, 3_610_000))
        assertFalse(InterstitialPolicy.isFresh(10_000, 9_999))
    }
}
