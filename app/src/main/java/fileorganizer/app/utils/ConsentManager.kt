package fileorganizer.app.utils

import android.app.Activity
import android.content.pm.ApplicationInfo
import com.google.android.ump.ConsentDebugSettings
import android.content.Context
import android.content.ContextWrapper
import android.util.Log
import com.google.android.ump.ConsentInformation
import com.google.android.ump.ConsentRequestParameters
import com.google.android.ump.UserMessagingPlatform
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * UMP is the source of truth for whether AdMob may request ads.
 * Do not persist or infer consent from preferences or regional settings.
 */
object ConsentManager {
    private const val TAG = "ConsentManager"

    private var consentInformation: ConsentInformation? = null
    private var currentLaunchResolved = false

    private val _privacyOptionsRequired = MutableStateFlow(false)
    val privacyOptionsRequired: StateFlow<Boolean> = _privacyOptionsRequired.asStateFlow()

    fun requestConsent(activity: Activity) {
        currentLaunchResolved = false
        val information = UserMessagingPlatform.getConsentInformation(activity)
        consentInformation = information
        val paramsBuilder = ConsentRequestParameters.Builder()
        if ((activity.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            // UMP honors this only on a recognized test device (such as an emulator).
            val debugSettings = ConsentDebugSettings.Builder(activity)
                .addTestDeviceHashedId("E5532D4441EA61DAA46403DA891716BD")
                .setDebugGeography(ConsentDebugSettings.DebugGeography.DEBUG_GEOGRAPHY_EEA)
                .build()
            paramsBuilder.setConsentDebugSettings(debugSettings)
            Log.d(TAG, "Debug-only UMP EEA geography requested (test devices only).")
        }
        // Debug-only QA: simulate a first-time user on each launch.
        // Never reset consent in production builds.
        if ((activity.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            information.reset()
            Log.d(TAG, "Debug-only UMP consent state reset for testing.")
        }
        val params = paramsBuilder.build()

        // Refresh the user's consent status at each app launch, even if they
        // have previously made a choice.
        information.requestConsentInfoUpdate(
            activity,
            params,
            {
                updatePrivacyOptionsRequirement(information)
                UserMessagingPlatform.loadAndShowConsentFormIfRequired(activity) { formError ->
                    if (formError != null) {
                        Log.w(TAG, "Consent form returned an error: " + formError.message)
                    }
                    finishConsentFlow(activity, information)
                }
            },
            { requestError ->
                Log.w(TAG, "Consent update failed: " + requestError.message)
                // UMP may allow ads using its previous-session consent state.
                // Never override canRequestAds() when an update fails.
                finishConsentFlow(activity, information)
            }
        )
    }

    fun canRequestAds(): Boolean =
        currentLaunchResolved && (consentInformation?.canRequestAds() == true)

    fun showPrivacyOptions(context: Context) {
        if (!_privacyOptionsRequired.value) return
        val activity = findActivity(context) ?: return

        UserMessagingPlatform.showPrivacyOptionsForm(activity) { formError ->
            if (formError != null) {
                Log.w(TAG, "Privacy options form returned an error: " + formError.message)
            }
            consentInformation?.let { updatePrivacyOptionsRequirement(it) }
            AdHelper.syncForEntitlement(activity.applicationContext)
        }
    }

    private fun finishConsentFlow(activity: Activity, information: ConsentInformation) {
        updatePrivacyOptionsRequirement(information)
        currentLaunchResolved = true
        Log.d(TAG, "Consent flow completed; canRequestAds=" + information.canRequestAds())
        AdHelper.syncForEntitlement(activity.applicationContext)
    }

    private fun updatePrivacyOptionsRequirement(information: ConsentInformation) {
        _privacyOptionsRequired.value =
            information.privacyOptionsRequirementStatus ==
                ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED
    }

    private fun findActivity(context: Context): Activity? {
        var currentContext = context
        while (currentContext is ContextWrapper) {
            if (currentContext is Activity) return currentContext
            currentContext = currentContext.baseContext
        }
        return null
    }
}
