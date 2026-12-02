package com.metica.abassignment.sample

import android.app.Application
import android.util.Log
import com.metica.abassignment.ABAssignment
import com.metica.abassignment.ABAssignmentOptions
import com.metica.abassignment.AssignmentMode

/**
 * App start: gives the library your Metica app id and API key, then starts the Firebase Remote Config fetch.
 */
class SampleApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        if (CLIENT_MANAGED) {
            // Client-managed mode: on every launch, before anything reads ABAssignment.current.
            ABAssignment.setAssignmentMode(AssignmentMode.CLIENT_MANAGED)
        }
        ABAssignment.initialize(this, ABAssignmentOptions(METICA_APP_ID, METICA_API_KEY))

        // Optional: a copy of each event for your own analytics. Metica gets the event either way.
        ABAssignment.addEventLoggedListener { eventName, payload ->
            Log.i(TAG, "Assignment event $eventName with ${payload.size} fields")
        }

        if (!CLIENT_MANAGED) {
            // Automatic mode: the group comes from the metica_assignment Remote Config value.
            RemoteConfigReporter.fetch(this)
        }
    }

    companion object {
        // Your Metica credentials (the same values you give the Metica SDK).
        const val METICA_APP_ID = "YOUR_METICA_APP_ID"
        const val METICA_API_KEY = "YOUR_METICA_API_KEY"

        /** Set to true to try client-managed mode, where the game decides the group itself. */
        const val CLIENT_MANAGED = false

        const val TAG = "ABAssignmentSample"
    }
}
