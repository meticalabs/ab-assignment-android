package com.metica.abassignment

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.util.Log

/**
 * Persistent key-value storage. SharedPreferences in production, a map in tests. Main thread only. The keys and value
 * encodings are the Unity package's, so a future Unity wrapper can carry its PlayerPrefs values over.
 */
internal interface KeyValueStore {
    /** False while the store cannot be used yet (no Context). */
    val isReady: Boolean
        get() = true

    /** Null when the key does not exist. */
    fun getString(key: String): String?
    fun setString(key: String, value: String)
    fun deleteKey(key: String)
    fun save()
}

/**
 * SharedPreferences file [FILE_NAME]. Writes are visible to reads at once and reach the disk asynchronously; [save]
 * waits until they are on disk, like PlayerPrefs.Save.
 */
internal class SharedPreferencesStore(private val context: () -> Context?) : KeyValueStore {
    private var preferences: SharedPreferences? = null

    override val isReady: Boolean
        get() = context() != null

    override fun getString(key: String): String? = prefs().getString(key, null)

    override fun setString(key: String, value: String) {
        prefs().edit().putString(key, value).apply()
    }

    override fun deleteKey(key: String) {
        prefs().edit().remove(key).apply()
    }

    // Synchronous on purpose: PlayerPrefs.Save writes to disk before it returns.
    @SuppressLint("ApplySharedPref")
    override fun save() {
        prefs().edit().commit()
    }

    private fun prefs(): SharedPreferences {
        val existing = preferences
        if (existing != null) {
            return existing
        }
        val ctx = context() ?: throw IllegalStateException("ABAssignment has no Context yet")
        val created = ctx.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)
        preferences = created
        return created
    }

    companion object {
        const val FILE_NAME = "com.metica.abassignment"
    }
}

internal interface Clock {
    /** Unix epoch milliseconds, UTC. */
    val utcNowMs: Long

    /** Monotonic milliseconds; only differences are meaningful. */
    val elapsedMilliseconds: Long
}

/** Wall clock and SystemClock.uptimeMillis (CLOCK_MONOTONIC, as Unity's Stopwatch on Android). */
internal class DeviceClock : Clock {
    override val utcNowMs: Long
        get() = System.currentTimeMillis()

    override val elapsedMilliseconds: Long
        get() = android.os.SystemClock.uptimeMillis()
}

internal enum class LogLevel {
    INFO,
    WARNING,
    ERROR,
}

internal object AssignmentLog {
    private const val TAG = "ABAssignment"
    private const val PREFIX = "[ABAssignment] "

    /** Replaced in tests to capture log lines. */
    @Volatile
    var handler: (LogLevel, String) -> Unit = ::defaultHandler

    fun info(message: String) {
        handler(LogLevel.INFO, PREFIX + message)
    }

    fun warning(message: String) {
        handler(LogLevel.WARNING, PREFIX + message)
    }

    fun error(message: String) {
        handler(LogLevel.ERROR, PREFIX + message)
    }

    private fun defaultHandler(level: LogLevel, message: String) {
        when (level) {
            LogLevel.ERROR -> Log.e(TAG, message)
            LogLevel.WARNING -> Log.w(TAG, message)
            LogLevel.INFO -> Log.i(TAG, message)
        }
    }
}
