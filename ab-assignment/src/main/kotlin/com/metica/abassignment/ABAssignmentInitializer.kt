package com.metica.abassignment

import android.content.Context
import androidx.lifecycle.ProcessLifecycleInitializer
import androidx.startup.Initializer

/**
 * Starts the session when the app process starts, before any game code runs (Unity: BeforeSceneLoad), so
 * [ABAssignment.userId] is available at once. The 10 s fetch window starts at the first foreground after the session
 * starts. Registered in the library manifest with androidx.startup. It does not decide the group and does not call
 * [ABAssignment.initialize].
 */
internal class ABAssignmentInitializer : Initializer<Unit> {
    override fun create(context: Context) {
        ABAssignment.onProcessStart(context)
    }

    override fun dependencies(): List<Class<out Initializer<*>>> = listOf(ProcessLifecycleInitializer::class.java)
}
