package fileorganizer.app.utils

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InterstitialPolicyTest {
    private val policy = InterstitialPolicy()

    @Test
    fun firstAndSubsequentAdsEachRequireTwoAcknowledgements() {
        assertFalse(policy.tryShowAfterSuccess(0, adReady = true))
        assertTrue(policy.tryShowAfterSuccess(1_000, adReady = true))
        policy.onFinished(5_000)

        assertFalse(policy.tryShowAfterSuccess(125_000, adReady = true))
        assertTrue(policy.tryShowAfterSuccess(126_000, adReady = true))
    }

    @Test
    fun cooldownStartsAtDismissalAndDoesNotBankExtraAds() {
        policy.tryShowAfterSuccess(0, adReady = true)
        assertTrue(policy.tryShowAfterSuccess(1_000, adReady = true))
        policy.onFinished(30_000)

        assertFalse(policy.tryShowAfterSuccess(40_000, adReady = true))
        assertFalse(policy.tryShowAfterSuccess(149_999, adReady = true))
        assertTrue(policy.tryShowAfterSuccess(150_000, adReady = true))
        policy.onFinished(151_000)
        assertFalse(policy.tryShowAfterSuccess(271_000, adReady = true))
    }

    @Test
    fun unavailableAdDoesNotReserveOrStartAShow() {
        assertFalse(policy.tryShowAfterSuccess(0, adReady = false))
        assertFalse(policy.tryShowAfterSuccess(1_000, adReady = false))
        assertFalse(policy.isShowing)
        assertTrue(policy.tryShowAfterSuccess(2_000, adReady = true))
    }

    @Test
    fun callbacksWhileShowingCannotTriggerOrCountTowardAnotherAd() {
        policy.tryShowAfterSuccess(0, adReady = true)
        assertTrue(policy.tryShowAfterSuccess(1_000, adReady = true))
        assertTrue(policy.isShowing)
        assertFalse(policy.tryShowAfterSuccess(130_000, adReady = true))
        assertFalse(policy.tryShowAfterSuccess(131_000, adReady = true))
        policy.onFinished(132_000)
        assertFalse(policy.isShowing)
        assertFalse(policy.tryShowAfterSuccess(252_000, adReady = true))
    }

    @Test
    fun expiredAdsAndInvalidTimestampsAreRejected() {
        assertTrue(InterstitialPolicy.isFresh(10_000, 10_000))
        assertTrue(InterstitialPolicy.isFresh(10_000, 3_609_999))
        assertFalse(InterstitialPolicy.isFresh(10_000, 3_610_000))
        assertFalse(InterstitialPolicy.isFresh(10_000, 9_999))
    }
}
