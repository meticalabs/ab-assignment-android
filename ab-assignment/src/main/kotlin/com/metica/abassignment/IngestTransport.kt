package com.metica.abassignment

import android.os.Handler
import android.os.Looper
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/** Outcome of one POST to Metica ingestion. */
internal class IngestResponse(
    /** HTTP status, or 0 when there was no HTTP answer. */
    val status: Long = 0,
    /** No HTTP answer because the request timed out. */
    val timedOut: Boolean = false,
    /** Transport error text when there was no HTTP answer. */
    val error: String? = null,
)

/** Sends one request body. HttpURLConnection in production, a fake in tests. */
internal interface IngestTransport {
    /** Starts the POST. [onComplete] runs once, on the main thread. */
    fun post(url: String, apiKey: String, body: String, onComplete: (IngestResponse) -> Unit)
}

/**
 * POSTs on a background thread and calls back on the main looper. A connect or read timeout counts as a timeout, as
 * UnityWebRequest's single request timeout does.
 */
internal class HttpUrlConnectionTransport(
    private val executor: Executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "ABAssignment-ingest").apply { isDaemon = true }
    },
    private val callbackHandler: Handler = Handler(Looper.getMainLooper()),
    private val timeoutMs: Int = TIMEOUT_MS,
) : IngestTransport {

    override fun post(url: String, apiKey: String, body: String, onComplete: (IngestResponse) -> Unit) {
        val bytes = DotNetText.utf8(body)
        executor.execute {
            // The callback is posted even if send fails in an unexpected way, so the sender never stays in flight.
            var response = IngestResponse(error = "the request did not complete")
            try {
                response = send(url, apiKey, bytes)
            } finally {
                val result = response
                callbackHandler.post {
                    try {
                        onComplete(result)
                    } catch (e: Exception) {
                        // Unity logs an exception thrown from a request's completed callback and carries on.
                        AssignmentLog.error("Handling the ingestion response threw: $e")
                    }
                }
            }
        }
    }

    private fun send(url: String, apiKey: String, bytes: ByteArray): IngestResponse {
        var connection: HttpURLConnection? = null
        try {
            connection = URL(url).openConnection() as HttpURLConnection
            connection.requestMethod = "POST"
            connection.connectTimeout = timeoutMs
            connection.readTimeout = timeoutMs
            connection.doOutput = true
            connection.useCaches = false
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("X-API-KEY", apiKey)
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { it.write(bytes) }
            val status = connection.responseCode
            drain(connection, status)
            return IngestResponse(status = status.toLong())
        } catch (e: SocketTimeoutException) {
            return IngestResponse(timedOut = true, error = "Request timeout")
        } catch (e: IOException) {
            return IngestResponse(error = e.toString())
        } catch (e: RuntimeException) {
            return IngestResponse(error = e.toString())
        } finally {
            connection?.disconnect()
        }
    }

    // Reads the answer so the connection can be reused; its content is not needed.
    private fun drain(connection: HttpURLConnection, status: Int) {
        try {
            val stream: InputStream?
            if (status >= 400) {
                stream = connection.errorStream
            } else {
                stream = connection.inputStream
            }
            stream?.use { input ->
                val buffer = ByteArray(1024)
                while (input.read(buffer) >= 0) {
                    // Discard.
                }
            }
        } catch (e: IOException) {
            // The status is already known; a body that cannot be read does not change the outcome.
        }
    }

    companion object {
        // The SDK's request timeout.
        const val TIMEOUT_MS = 20000
    }
}
