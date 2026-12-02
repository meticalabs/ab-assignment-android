package com.metica.abassignment.sample

import android.os.Handler
import android.os.Looper
import android.util.Log
import com.metica.abassignment.ABAssignment
import com.metica.abassignment.AdsInitStage
import com.metica.abassignment.AssignmentResult
import com.metica.abassignment.Group

/**
 * Ads start: reads the group once, then starts either the Metica SDK or your own AppLovin MAX code. The SDK calls are
 * shown as comments; the sample simulates their init so it runs without them.
 */
object AdsStarter {
    private val mainHandler = Handler(Looper.getMainLooper())

    var adsInitialized = false
        private set

    /**
     * Call when the game is ready to start ads (after your consent flow), not at app start: the first read of
     * ABAssignment.current decides the group for the session.
     */
    fun initializeAds(onDone: (String) -> Unit) {
        if (SampleApplication.CLIENT_MANAGED) {
            startClientManaged(onDone)
            return
        }
        val assignment: AssignmentResult = ABAssignment.current ?: return
        if (assignment.runMetica) {
            startMetica(assignment, onDone)
        } else {
            // Baseline, unassigned (no Firebase value yet) and kill switch off: your own MAX code.
            startMax(assignment, onDone)
        }
    }

    // Metica route. The Metica SDK sets the MAX user id and starts MAX itself.
    private fun startMetica(assignment: AssignmentResult, onDone: (String) -> Unit) {
        // MeticaSdk.initialize(MeticaInitConfig(METICA_API_KEY, METICA_APP_ID, assignment.userId), mediationInfo) { ... }
        ABAssignment.reportAdsInit(AdsInitStage.STARTED)
        mainHandler.postDelayed({
            // The init response gives Metica's own group (TRIAL/HOLDOUT) and whether init fell back to a forced
            // holdout; report both.
            ABAssignment.reportAdsInit(AdsInitStage.SUCCEEDED, null, "TRIAL", false)
            adsInitialized = true
            onDone("Metica route started for user ${assignment.userId}")
        }, SIMULATED_INIT_MS)
    }

    // Baseline route: your existing MAX init, with the library's user id and two reportAdsInit calls added.
    private fun startMax(assignment: AssignmentResult, onDone: (String) -> Unit) {
        // AppLovinSdk.getInstance(context).settings.userIdentifier = assignment.userId   // before initializing MAX
        ABAssignment.reportAdsInit(AdsInitStage.STARTED)
        mainHandler.postDelayed({
            // On a failed init: ABAssignment.reportAdsInit(AdsInitStage.FAILED, "MAX failed to initialize")
            ABAssignment.reportAdsInit(AdsInitStage.SUCCEEDED)
            adsInitialized = true
            onDone("Own MAX route started (group ${assignment.label}) for user ${assignment.userId}")
        }, SIMULATED_INIT_MS)
    }

    // Client-managed mode: the game's own split decides the route; the library is told the result.
    private fun startClientManaged(onDone: (String) -> Unit) {
        val useMetica = true // from your own split
        if (useMetica) {
            // The Metica SDK user id is known only after init: report the group now and the id later.
            ABAssignment.reportClientAssignment(Group.METICA, null)
            ABAssignment.reportAdsInit(AdsInitStage.STARTED)
            mainHandler.postDelayed({
                val meticaUserId = "metica-sdk-user-id" // the user id from the Metica init response
                ABAssignment.reportClientAssignment(Group.METICA, meticaUserId)
                ABAssignment.reportAdsInit(AdsInitStage.SUCCEEDED, null, "TRIAL", false)
                adsInitialized = true
                onDone("Client-managed Metica route started")
            }, SIMULATED_INIT_MS)
        } else {
            val myMaxUserId = ABAssignment.userId // or your own id, the one you give MAX
            ABAssignment.reportClientAssignment(Group.BASELINE, myMaxUserId)
            ABAssignment.reportAdsInit(AdsInitStage.STARTED)
            ABAssignment.reportAdsInit(AdsInitStage.SUCCEEDED)
            adsInitialized = true
            onDone("Client-managed MAX route started")
        }
    }

    /** Shows an interstitial on the route of this session, with the group in the placement name. */
    fun showInterstitial(placement: String): String {
        val tagged = ABAssignment.tagPlacement(placement)
        if (ABAssignment.current?.runMetica == true) {
            Log.i(SampleApplication.TAG, "MeticaSdk.Ads.showInterstitial(adUnitId, \"$tagged\")")
        } else {
            Log.i(SampleApplication.TAG, "MaxInterstitialAd.showAd(\"$tagged\")")
        }
        return tagged
    }

    private const val SIMULATED_INIT_MS = 1500L
}
