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

    /** False when the values did not reach the disk; the store has logged the reason. */
    fun save(): Boolean
}

/**
 * SharedPreferences file [FILE_NAME]. Every change is written to disk by its own commit(), synchronously, as
 * PlayerPrefs.Save writes before it returns; [save] reports whether the last change was written. An empty commit()
 * after apply() cannot report that: on API 21 to 25 it returns true without writing when the file exists, even if the
 * apply() write failed.
 */
internal class SharedPreferencesStore(private val context: () -> Context?) : KeyValueStore {
    private var preferences: SharedPreferences? = null
    private var lastChangeWritten = true

    override val isReady: Boolean
        get() = context() != null

    override fun getString(key: String): String? = prefs().getString(key, null)

    // A commit that changes nothing is left out: on API 21 to 25 it returns true without writing, which would hide an
    // earlier failed write.
    @SuppressLint("ApplySharedPref")
    override fun setString(key: String, value: String) {
        if (prefs().getString(key, null) == value) {
            return
        }
        lastChangeWritten = prefs().edit().putString(key, value).commit()
    }

    @SuppressLint("ApplySharedPref")
    override fun deleteKey(key: String) {
        if (!prefs().contains(key)) {
            return
        }
        lastChangeWritten = prefs().edit().remove(key).commit()
    }

    // After a failed write the values stay in memory, so reads still see them and this session is not affected. A
    // commit writes the whole file, so the next change also writes the values that failed.
    override fun save(): Boolean {
        if (!lastChangeWritten) {
            AssignmentLog.error(
                "Could not write to storage; the user id, Firebase value and queued events of this session may be " +
                    "lost at the next app start."
            )
        }
        return lastChangeWritten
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
