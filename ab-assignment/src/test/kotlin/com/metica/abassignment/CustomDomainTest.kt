package com.metica.abassignment

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * Custom domain normalisation and validation. The cases are the Metica SDK's (Android CustomDomainTest, iOS
 * CustomDomainTests and the Unity SDK's former C# copy), so the library accepts and rejects the same values.
 */
// Port of the Unity package's Tests/Editor/CustomDomainTests.cs.
class CustomDomainTest {

    // ---- accepted ----

    // Unity: CustomDomainTests.BareHostGetsHttps
    @Test
    fun `bare host gets https`() {
        assertEquals("https://api.customer.com", CustomDomainValidator.normalize("api.customer.com"))
    }

    // Unity: CustomDomainTests.SchemeIsKeptAndHttpIsAllowed
    @Test
    fun `scheme is kept and http is allowed`() {
        assertEquals("https://api.customer.com", CustomDomainValidator.normalize("https://api.customer.com"))
        assertEquals("http://api.customer.com", CustomDomainValidator.normalize("http://api.customer.com"))
    }

    // Unity: CustomDomainTests.PortIsKeptWithOrWithoutScheme
    @Test
    fun `port is kept with or without scheme`() {
        assertEquals("https://api.customer.com:8080", CustomDomainValidator.normalize("api.customer.com:8080"))
        assertEquals("http://localhost:8080", CustomDomainValidator.normalize("http://localhost:8080"))
    }

    // Unity: CustomDomainTests.NoDefaultPortIsAdded
    @Test
    fun `no default port is added`() {
        assertEquals("https://api.customer.com", CustomDomainValidator.normalize("https://api.customer.com"))
        assertEquals("http://api.customer.com", CustomDomainValidator.normalize("http://api.customer.com"))
    }

    // Unity: CustomDomainTests.TrailingColonMeansNoPort
    @Test
    fun `trailing colon means no port`() {
        assertEquals("https://api.customer.com", CustomDomainValidator.normalize("api.customer.com:"))
        assertEquals("http://api.customer.com", CustomDomainValidator.normalize("http://api.customer.com:"))
    }

    // Unity: CustomDomainTests.EquivalentInputsGiveTheSameBaseUrl
    @Test
    fun `equivalent inputs give the same base url`() {
        val inputs = listOf(
            "api.customer.com", "https://api.customer.com", "https://api.customer.com/", " API.CUSTOMER.COM ",
            "HTTPS://API.Customer.COM", "api.customer.com.", "  api.customer.com \n",
        )
        for (raw in inputs) {
            assertEquals("raw: '$raw'", "https://api.customer.com", CustomDomainValidator.normalize(raw))
        }
    }

    // Unity: CustomDomainTests.NumericHostsAreKeptAsWritten
    @Test
    fun `numeric hosts are kept as written`() {
        assertEquals("https://127.0.0.1", CustomDomainValidator.normalize("127.0.0.1"))
        assertEquals("https://012.1.1.1", CustomDomainValidator.normalize("012.1.1.1"))
        assertEquals("https://127.1", CustomDomainValidator.normalize("127.1"))
    }

    // Unity: CustomDomainTests.NormalisationIsIdempotent
    @Test
    fun `normalisation is idempotent`() {
        for (raw in listOf("api.customer.com", "api.customer.com:8080", "http://localhost:3000")) {
            val once = CustomDomainValidator.normalize(raw)
            assertEquals("raw: '$raw'", once, CustomDomainValidator.normalize(once))
        }
    }

    // Unity: CustomDomainTests.AcceptedInputIsRebuiltNeverEchoed
    @Test
    fun `accepted input is rebuilt never echoed`() {
        val cases = listOf(
            "API.Metica.COM." to "https://api.metica.com",
            "https://api.metica.com/" to "https://api.metica.com",
            "api.metica.com:8443" to "https://api.metica.com:8443",
        )
        for ((raw, expected) in cases) {
            val result = CustomDomainValidator.normalize(raw)
            assertEquals(expected, result)
            val afterScheme = result.substring(result.indexOf("://") + 3)
            assertFalse("path leaked: $result", afterScheme.contains("/"))
            for (ch in listOf("?", "#", "@")) {
                assertFalse("structural character leaked: $result", result.contains(ch))
            }
        }
    }

    // ---- rejected ----

    // Unity: CustomDomainTests.InvalidValuesAreRejected
    @Test
    fun `invalid values are rejected`() {
        val invalid = listOf(
            "",
            "   ",
            "api customer.com",
            "https://api.customer.com/metica",
            "https://api.customer.com?env=test",
            "https://api.customer.com#frag",
            "https://user:pass@api.customer.com",
            "ftp://api.customer.com",
            "file://api.customer.com",
            "https://",
            "api.customer.com:0",
            "api.customer.com:99999",
            "api_customer.com",
            "api.customer.com?",
            "api.customer.com#",
            ".api.customer.com",
            "..api.customer.com",
            "api..customer.com",
            "api.customer..com",
            "@api.customer.com",
            "https://@api.customer.com",
            "api.customer.com/.",
            "api.customer.com/..",
            "api.customer.com/./",
            "api.customer.com/%2e",
        )
        for (raw in invalid) {
            assertThrows("raw: '$raw'", IllegalArgumentException::class.java) { CustomDomainValidator.normalize(raw) }
        }
    }

    // Unity: CustomDomainTests.UrlInjectionPayloadsAreRejected
    @Test
    fun `url injection payloads are rejected`() {
        val payloads = listOf(
            "user:pass@evil.example.com",
            "api.metica.com@evil.example.com",
            "api.metica.com\\@evil.example.com",
            "//evil.example.com",
            "api.metica.com/evil",
            "api.metica.com/../../admin",
            "api.metica.com/smartfloors/v1/apps/other/init",
            "api.metica.com%2F..%2Fadmin",
            "api.metica.com%00.evil.example.com",
            "api.metica.com?appId=attacker",
            "api.metica.com#@evil.example.com",
            "api.metica.com\r\nHost: evil.example.com",
            "api.metica.com\nX-Injected: 1",
            "аpi.metica.com",
            "api.metica。com",
            "javascript:alert(1)",
            "file:///etc/passwd",
            "data:text/html,<script>alert(1)</script>",
        )
        for (payload in payloads) {
            assertThrows("payload should have been rejected: '$payload'", IllegalArgumentException::class.java) {
                CustomDomainValidator.normalize(payload)
            }
        }
    }

    // Mono's Uri.TryCreate rejects a URI string of 65,520 characters or more, so a host of short labels is accepted up
    // to 65,519 characters counting "https://".
    @Test
    fun `a domain of 65520 characters or more counting https is rejected`() {
        val longest = "abcdefghi.".repeat(6551) + "z"
        assertEquals(65519, "https://$longest".length)
        assertEquals("https://$longest", CustomDomainValidator.normalize(longest))
        val tooLong = longest + "z"
        val error = assertThrows(IllegalArgumentException::class.java) { CustomDomainValidator.normalize(tooLong) }
        assertEquals("customDomain is not a valid host: '$tooLong'", error.message)
    }

    // ---- resolution ----

    // Unity: CustomDomainTests.ResolveKeepsTheDefaultForBlankAndThrowsOnInvalid
    @Test
    fun `resolve keeps the default for blank and throws on invalid`() {
        assertEquals("https://default", CustomDomainValidator.resolveBaseUrl(null, "https://default"))
        assertEquals("https://default", CustomDomainValidator.resolveBaseUrl(" \t", "https://default"))
        assertThrows(IllegalArgumentException::class.java) {
            CustomDomainValidator.resolveBaseUrl("api.customer.com/path", "https://default")
        }
        assertEquals("https://api.customer.com", CustomDomainValidator.resolveBaseUrl("API.customer.com", "https://default"))
    }
}
