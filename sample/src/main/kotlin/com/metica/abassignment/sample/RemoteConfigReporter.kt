package com.metica.abassignment.sample

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.remoteconfig.FirebaseRemoteConfig
import com.metica.abassignment.ABAssignment
import com.metica.abassignment.RemoteConfigStatus

/**
 * Firebase Remote Config: tells the library how the fetch ended. If your app already fetches Remote Config, add the
 * three reportRemoteConfig calls to that code instead of fetching a second time.
 */
object RemoteConfigReporter {
    private const val PARAMETER_NAME = "metica_assignment"

    /** Call as early as possible. Firebase calls the listeners on the main thread. */
    fun fetch(context: Context) {
        if (FirebaseApp.getApps(context).isEmpty()) {
            // No google-services.json in this build: nothing to fetch.
            ABAssignment.reportRemoteConfig(RemoteConfigStatus.FETCH_FAILED, null, "Firebase is not configured")
            return
        }
        val rc = FirebaseRemoteConfig.getInstance()
        // A fetch interval of 0 fetches a fresh value on every cold start. Keep your own interval if you have one.
        rc.fetch(0).addOnCompleteListener { fetchTask ->
            if (!fetchTask.isSuccessful) {
                ABAssignment.reportRemoteConfig(RemoteConfigStatus.FETCH_FAILED, null, "fetch failed")
                return@addOnCompleteListener
            }
            rc.activate().addOnCompleteListener { activateTask ->
                if (!activateTask.isSuccessful) {
                    ABAssignment.reportRemoteConfig(RemoteConfigStatus.ACTIVATION_FAILED, null, "activate failed")
                    return@addOnCompleteListener
                }
                // Pass the value only if it came from the server (never an in-app default).
                val value = rc.getValue(PARAMETER_NAME)
                var remoteValue: String? = null
                if (value.source == FirebaseRemoteConfig.VALUE_SOURCE_REMOTE) {
                    remoteValue = value.asString()
                }
                ABAssignment.reportRemoteConfig(RemoteConfigStatus.SUCCESS, remoteValue, null)

                // Your other Remote Config handlers go after this line.
            }
        }
    }
}
