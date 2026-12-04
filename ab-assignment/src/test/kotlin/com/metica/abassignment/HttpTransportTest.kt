package com.metica.abassignment

import android.os.Handler
import android.os.Looper
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.ServerSocket
import java.util.concurrent.TimeUnit

/** The real HttpURLConnection transport against a local server. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
internal class HttpTransportTest {
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun post(transport: HttpUrlConnectionTransport, url: String, body: String): IngestResponse {
        var response: IngestResponse? = null
        var callbackOnMain = false
        transport.post(url, "test-api-key", body) {
            response = it
            callbackOnMain = Looper.myLooper() == Looper.getMainLooper()
        }
        val deadline = System.currentTimeMillis() + 10_000
        while (response == null && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertNotNull("the transport answered", response)
        assertTrue("the callback runs on the main looper", callbackOnMain)
        return response!!
    }

    private fun transport(timeoutMs: Int = HttpUrlConnectionTransport.TIMEOUT_MS) =
        HttpUrlConnectionTransport(callbackHandler = Handler(Looper.getMainLooper()), timeoutMs = timeoutMs)

    @Test
    fun `posts the body with the json content type and the api key`() {
        server.enqueue(MockResponse().setResponseCode(202))
        val body = "{\"events\":[{\"eventType\":\"upliftAssignment\",\"customPayload\":{\"error\":\"é😀\"}}]}"
        val response = post(transport(), server.url("/ingest/v1/events?appId=a&userId=u&platform=android").toString(), body)
        assertEquals(202L, response.status)
        assertFalse(response.timedOut)

        val request = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("POST", request.method)
        assertEquals("/ingest/v1/events?appId=a&userId=u&platform=android", request.path)
        assertEquals("application/json", request.getHeader("Content-Type"))
        assertEquals("test-api-key", request.getHeader("X-API-KEY"))
        assertEquals(body, request.body.readUtf8())
    }

    @Test
    fun `error statuses are returned as http answers`() {
        for (status in listOf(401, 429, 500, 502)) {
            server.enqueue(MockResponse().setResponseCode(status).setBody("{\"error\":\"x\"}"))
            val response = post(transport(), server.url("/ingest/v1/events").toString(), "{}")
            assertEquals(status.toLong(), response.status)
            assertFalse(response.timedOut)
        }
    }

    @Test
    fun `a server that does not answer in time is a timeout`() {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val response = post(transport(timeoutMs = 300), server.url("/ingest/v1/events").toString(), "{}")
        assertEquals(0L, response.status)
        assertTrue(response.timedOut)
    }

    @Test
    fun `a refused connection is unreachable, not a timeout`() {
        val port = ServerSocket(0).use { it.localPort }
        val response = post(transport(), "http://127.0.0.1:$port/ingest/v1/events", "{}")
        assertEquals(0L, response.status)
        assertFalse(response.timedOut)
        assertNotNull(response.error)
    }

    @Test
    fun `the engine sends through the real transport and drops the queue on 202`() {
        server.enqueue(MockResponse().setResponseCode(202))
        val store = FakeStore()
        val engine = AssignmentEngine(
            store, FakeClock(AssignmentTestBase.START), transport(), "android", { "1.0.36" }, { 1.0 }, { false }, {}
        )
        engine.initialize(ABAssignmentOptions("testApp", "test-api-key", "http://" + server.hostName + ":" + server.port))
        engine.reportRemoteConfig(RemoteConfigStatus.FETCH_FAILED, null, "offline")
        val request = server.takeRequest(5, TimeUnit.SECONDS)!!
        assertTrue(request.path!!.startsWith("/ingest/v1/events?appId=testApp&userId="))
        assertTrue(request.body.readUtf8().contains("\"eventType\":\"upliftConfigFetch\""))
        val deadline = System.currentTimeMillis() + 5_000
        while (store.values[EventQueue.STORE_KEY] != "[]" && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertEquals("[]", store.values[EventQueue.STORE_KEY])
    }
}
