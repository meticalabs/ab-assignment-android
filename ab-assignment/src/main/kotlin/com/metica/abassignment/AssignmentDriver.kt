package com.metica.abassignment

import android.os.Handler
import android.os.Looper
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner

/** What the driver calls (Unity: AssignmentDriver's Update, OnApplicationPause and OnApplicationFocus). */
internal interface DriverTarget {
    fun tick()
    fun onApplicationResumed()
    fun onApplicationPaused()
}

/**
 * Drives the library so the game does not have to, in place of the Unity package's hidden MonoBehaviour: a main-looper
 * tick checks the fetch / ads-init deadlines and the UTC day change, and sends queued events to Metica; the process
 * lifecycle reports resume and pause. As Unity stops calling Update while the app is paused, the tick stops when the
 * app goes to the background and starts again when it returns.
 */
internal class AssignmentDriver(
    private val handler: Handler,
    private val target: DriverTarget,
) : DefaultLifecycleObserver {
    private var ticking = false

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!ticking) {
                return
            }
            try {
                guarded("tick") { target.tick() }
            } finally {
                handler.postDelayed(this, TICK_INTERVAL_MS)
            }
        }
    }

    /**
     * Follows [lifecycle] from now on. Ticking starts when the app is resumed (at once if it already is), so a process
     * started in the background (a push, a job) does not tick, as a Unity player that never started does not call
     * Update. Main thread.
     */
    fun attach(lifecycle: Lifecycle) {
        lifecycle.addObserver(this)
    }

    override fun onResume(owner: LifecycleOwner) {
        guarded("resume") { target.onApplicationResumed() }
        startTicking()
    }

    override fun onPause(owner: LifecycleOwner) {
        stopTicking()
        guarded("pause") { target.onApplicationPaused() }
    }

    // Unity logs an exception thrown from Update or OnApplicationPause and the game carries on; do the same.
    private fun guarded(what: String, action: () -> Unit) {
        try {
            action()
        } catch (e: Exception) {
            AssignmentLog.error("The $what handler threw: $e")
        }
    }

    private fun startTicking() {
        if (ticking) {
            return
        }
        ticking = true
        handler.post(tickRunnable)
    }

    private fun stopTicking() {
        ticking = false
        handler.removeCallbacks(tickRunnable)
    }

    companion object {
        /** Unity ticks every frame; 100 ms keeps the deadlines within a tenth of a second at little cost. */
        const val TICK_INTERVAL_MS = 100L

        private var started: AssignmentDriver? = null

        /** Creates the process-wide driver once. Main thread. */
        fun start() {
            if (started != null) {
                return
            }
            val driver = AssignmentDriver(Handler(Looper.getMainLooper()), FacadeTarget)
            started = driver
            driver.attach(ProcessLifecycleOwner.get().lifecycle)
        }
    }

    private object FacadeTarget : DriverTarget {
        override fun tick() {
            ABAssignment.tick()
        }

        override fun onApplicationResumed() {
            ABAssignment.onApplicationResumed()
        }

        override fun onApplicationPaused() {
            ABAssignment.onApplicationPaused()
        }
    }
}
