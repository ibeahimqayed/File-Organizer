package fileorganizer.app.utils

import android.app.Activity
import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.annotation.MainThread
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.interstitial.InterstitialAd
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

object AdHelper {
    private const val TAG = "AdHelper"
    private const val AD_UNIT_ID = "ca-app-pub-5529222451841351/3631189983"

    private const val MAX_START_DELAY_MS = 250L
    private var historyStore: InterstitialHistoryStore? = null
    private var policy: InterstitialPolicy? = null

    @MainThread
    fun initializeHistory(context: Context) {
        if (historyStore == null) historyStore = InterstitialHistoryStore(context.applicationContext)
    }

    @MainThread
    internal suspend fun recordSuccess() {
        if (BillingManager.isPremium.value) return
        val store = historyStore ?: return
        val timing = store.restored.await()
        policy = timing
        timing.recordSuccess()
        // Wait for a durable local count before publishing the result, off the main thread.
        store.save(timing.history).await()
    }

    private var mInterstitialAd: InterstitialAd? = null
    private var loadedAtMs = 0L
    private var isAdLoading = false
    private var isMobileAdsInitialized = false
    private var isMobileAdsInitializing = false

    private fun isBlockedByEntitlement(): Boolean {
        return !BillingManager.entitlementReady.value ||
            BillingManager.isPremium.value ||
            !ConsentManager.canRequestAds()
    }

    fun syncForEntitlement(context: Context) {
        Log.d(
            TAG,
            "syncForEntitlement: entitlementReady=${BillingManager.entitlementReady.value}, " +
                "isPremium=${BillingManager.isPremium.value}"
        )

        if (isBlockedByEntitlement()) {
            Log.d(TAG, "Ads blocked by entitlement or UMP consent state.")
            clearInterstitialAd()
            return
        }

        ensureMobileAdsInitialized(context)
    }

    fun loadInterstitialAd(context: Context) {
        if (isBlockedByEntitlement()) {
            Log.d(TAG, "Ad load skipped: Premium entitlement or UMP consent not ready.")
            clearInterstitialAd()
            return
        }

        if (!isMobileAdsInitialized) {
            ensureMobileAdsInitialized(context)
            return
        }

        loadInterstitialAdInternal(context)
    }

    private fun ensureMobileAdsInitialized(context: Context) {
        if (isBlockedByEntitlement()) {
            Log.d(TAG, "AdMob initialization skipped: Premium entitlement or UMP consent not ready.")
            clearInterstitialAd()
            return
        }

        if (isMobileAdsInitialized) {
            loadInterstitialAdInternal(context)
            return
        }

        if (isMobileAdsInitializing) {
            Log.d(TAG, "AdMob initialization already in progress.")
            return
        }

        isMobileAdsInitializing = true
        Log.d(TAG, "Initializing Google Mobile Ads SDK.")

        try {
            MobileAds.initialize(context.applicationContext) {
                isMobileAdsInitializing = false
                isMobileAdsInitialized = true
                Log.d(TAG, "Google Mobile Ads SDK initialized successfully.")

                if (isBlockedByEntitlement()) {
                    Log.d(TAG, "Ads became blocked while AdMob was initializing.")
                    clearInterstitialAd()
                    return@initialize
                }

                loadInterstitialAdInternal(context.applicationContext)
            }
        } catch (e: Exception) {
            isMobileAdsInitializing = false
            Log.e(TAG, "AdMob initialization failed.", e)
        }
    }

    private fun loadInterstitialAdInternal(context: Context) {
        if (isBlockedByEntitlement()) {
            Log.d(TAG, "Internal ad load skipped: Premium entitlement or UMP consent not ready.")
            clearInterstitialAd()
            return
        }

        if (!isMobileAdsInitialized || isAdLoading || policy?.isShowing == true) return
        if (freshAd(SystemClock.elapsedRealtime()) != null) return

        isAdLoading = true
        Log.d(TAG, "Loading interstitial ad.")
        val callback = object : InterstitialAdLoadCallback() {
            override fun onAdFailedToLoad(adError: LoadAdError) {
                isAdLoading = false
                Log.e(TAG, "Ad failed to load: ${adError.domain} ${adError.code} ${adError.message}")
            }

            override fun onAdLoaded(interstitialAd: InterstitialAd) {
                isAdLoading = false
                if (isBlockedByEntitlement()) {
                    Log.d(TAG, "Loaded ad discarded because entitlement now blocks ads.")
                    return
                }
                Log.d(TAG, "Interstitial ad loaded successfully.")
                loadedAtMs = SystemClock.elapsedRealtime()
                mInterstitialAd = interstitialAd
            }
        }
        try {
            InterstitialAd.load(context.applicationContext, AD_UNIT_ID, AdRequest.Builder().build(), callback)
        } catch (e: RuntimeException) {
            isAdLoading = false
            Log.e(TAG, "Ad request failed.", e)
        }
    }

    /** Only call from the user's explicit acknowledgement of a successful result. */
    @MainThread
    fun showAfterSuccess(context: Context) {
        if (isBlockedByEntitlement()) {
            clearInterstitialAd()
            return
        }

        val activity = findActivity(context) ?: return
        val owner = activity as? LifecycleOwner ?: return
        fun inForeground() = !activity.isFinishing && !activity.isDestroyed &&
            owner.lifecycle.currentState == Lifecycle.State.RESUMED
        if (!inForeground()) return

        val store = historyStore ?: return
        val policy = policy ?: return
        val now = SystemClock.elapsedRealtime()
        val ad = freshAd(now)
        val appContext = activity.applicationContext
        val shouldShow = policy.tryShowAfterSuccess(now, adReady = ad != null)
        if (ad == null) {
            // Loading can only prepare for a future acknowledgement.
            if (!policy.isShowing) loadInterstitialAd(appContext)
            return
        }
        if (!shouldShow) return
        val reservation = store.save(policy.history)

        mInterstitialAd = null
        var finished = false
        fun finish() {
            if (finished) return
            finished = true
            policy.onFinished(SystemClock.elapsedRealtime())
            store.save(policy.history)
            loadInterstitialAd(appContext)
        }

        try {
            ad.fullScreenContentCallback = object : FullScreenContentCallback() {
                override fun onAdShowedFullScreenContent() {
                    Log.d(TAG, "Ad showed fullscreen content.")
                }

                override fun onAdDismissedFullScreenContent() {
                    Log.d(TAG, "Ad dismissed fullscreen content.")
                    finish()
                }

                override fun onAdFailedToShowFullScreenContent(adError: AdError) {
                    Log.e(TAG, "Ad failed to show: ${adError.domain} ${adError.code} ${adError.message}")
                    finish()
                }
            }
            // A process killed inside the SDK must not regain the previous ad opportunity.
            // Skip a slow write instead of presenting an ad after the user moves on.
            owner.lifecycleScope.launch {
                try {
                    val saved = withTimeoutOrNull(MAX_START_DELAY_MS) { reservation.await() }
                    val startMs = SystemClock.elapsedRealtime()
                    if (saved != true || startMs - now > MAX_START_DELAY_MS ||
                        !inForeground() || isBlockedByEntitlement() ||
                        !InterstitialPolicy.isFresh(loadedAtMs, startMs)
                    ) {
                        finish()
                        return@launch
                    }
                    ad.show(activity)
                } catch (e: CancellationException) {
                    finish()
                    throw e
                } catch (e: RuntimeException) {
                    Log.e(TAG, "Ad show failed.", e)
                    finish()
                }
            }
        } catch (e: RuntimeException) {
            Log.e(TAG, "Ad show failed.", e)
            finish()
        }
    }

    private fun freshAd(nowMs: Long): InterstitialAd? {
        if (!InterstitialPolicy.isFresh(loadedAtMs, nowMs)) clearInterstitialAd()
        return mInterstitialAd
    }

    private fun clearInterstitialAd() {
        // Only the outstanding request may clear isAdLoading.
        mInterstitialAd = null
    }

    private fun findActivity(context: Context): Activity? {
        var currentContext = context
        while (currentContext is android.content.ContextWrapper) {
            if (currentContext is Activity) {
                return currentContext
            }
            currentContext = currentContext.baseContext
        }
        return null
    }
}
