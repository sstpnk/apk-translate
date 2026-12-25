package tech.stpnk.translate

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.URLDecoder
import java.util.Collections

class WebsiteTranslateClientTest {
    private data class Request(
        val method: String, val path: String, val query: Map<String, String>,
        val body: String, val headers: Map<String, List<String>>
    )
    private data class Response(val body: String, val status: Int = 200)
    private lateinit var server: MockWebServer
    private lateinit var client: WebsiteTranslateClient
    private val requests = Collections.synchronizedList(mutableListOf<Request>())
    private var time = 0L
    private var route: (Request) -> Response = { defaultResponse(it) }

    @Before fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(recorded: RecordedRequest): MockResponse {
                val url = recorded.requestUrl!!
                val request = Request(
                    recorded.method!!, url.encodedPath, parseForm(url.encodedQuery.orEmpty()),
                    recorded.body.readUtf8(), recorded.headers.toMultimap().mapKeys { it.key.lowercase() }
                )
                requests.add(request)
                val response = route(request)
                return MockResponse().setResponseCode(response.status)
                    .setHeader("Content-Type", "application/json; charset=utf-8").setBody(response.body)
            }
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        val address = server.url("/").toString().removeSuffix("/")
        client = WebsiteTranslateClient(address, address) { time }
    }

    @After fun tearDown() { server.shutdown() }

    private fun defaultResponse(request: Request): Response = when {
        request.path.endsWith("/sessions") -> Response(
            """{"session":{"id":"test-session-${count("sessions")}","maxAge":120}}"""
        )
        request.path.endsWith("/detect") -> Response("""{"code":200,"lang":"fr"}""")
        request.path.endsWith("/translate") -> Response("""{"code":200,"text":["Привет"]}""")
        request.path.endsWith("/getLangs") -> Response("""{"langs":{"en":"Английский","ru":"Русский"}}""")
        request.path.endsWith("/recognize") -> Response(
            """{"status":"success","data":{"detected_lang":"en","blocks":[{"boxes":[{"text":"Hello"},{"text":"world"}]}]}}"""
        )
        else -> Response("{}", 404)
    }

    private fun count(endpoint: String) = requests.count { it.path.endsWith("/$endpoint") }
    private fun calls(endpoint: String) = requests.filter { it.path.endsWith("/$endpoint") }
    private fun parseForm(raw: String): Map<String, String> = raw.split("&").filter { it.isNotBlank() }.associate {
        val pair = it.split("=", limit = 2)
        URLDecoder.decode(pair[0], "UTF-8") to URLDecoder.decode(pair.getOrElse(1) { "" }, "UTF-8")
    }

    @Test fun createsAnonymousSessionAndUsesItForTranslation() {
        val result = client.translate("Hello + & привет", "en", "ru")
        assertEquals("Привет", result.text)
        assertEquals("en", result.sourceLanguage)
        assertEquals(1, count("sessions"))
        assertEquals("POST", calls("sessions").single().method)
        assertEquals(mapOf("srv" to "tr-text"), calls("sessions").single().query)
        val request = calls("translate").single()
        assertEquals("POST", request.method)
        assertEquals("test-session-1-0-0", request.query["id"])
        assertEquals("en", request.query["source_lang"])
        assertEquals("ru", request.query["target_lang"])
        assertEquals(mapOf("text" to "Hello + & привет", "options" to "4"), parseForm(request.body))
        assertEquals(0, count("detect"))
        for (call in requests) {
            assertFalse(call.headers.containsKey("cookie"))
            assertFalse(call.headers.containsKey("authorization"))
            assertFalse(call.query.keys.any { it in listOf("yu", "yum", "tr_model") })
        }
    }

    @Test fun reusesSessionUntilExpiryAndRenewsBeforeExpiry() {
        client.translate("Hello", "en", "ru")
        time = 59
        client.translate("Hello again", "en", "ru")
        assertEquals(1, count("sessions"))
        time = 60
        client.translate("Hello later", "en", "ru")
        assertEquals(2, count("sessions"))
        assertEquals("test-session-2-0-0", calls("translate").last().query["id"])
    }

    @Test fun detectsSourceBeforeTranslatingAndPreservesUnicode() {
        val text = "Bonjour + мир\n& bonsoir"
        val result = client.translate(text, "auto", "ru")
        assertEquals("fr", result.sourceLanguage)
        assertEquals(listOf("sessions", "detect", "translate"), requests.map { it.path.substringAfterLast('/') })
        val detect = calls("detect").single()
        assertEquals("GET", detect.method)
        assertEquals(text, detect.query["text"])
        assertEquals("test-session-1", detect.query["sid"])
        assertEquals("fr", calls("translate").single().query["source_lang"])
    }

    @Test fun retainsTextWhenDetectedLanguageMatchesTarget() {
        val result = client.translate("Bonjour", "auto", "fr")
        assertEquals("Bonjour", result.text)
        assertEquals("fr", result.sourceLanguage)
        assertEquals(1, count("detect"))
        assertEquals(0, count("translate"))
    }

    @Test fun renewsRejectedSessionOnceOnHttp403Code406() {
        route = {
            if (it.path.endsWith("/translate") && count("translate") == 1)
                Response("""{"code":406,"message":"Session has expired"}""", 403)
            else defaultResponse(it)
        }
        assertEquals("Привет", client.translate("Hello", "en", "ru").text)
        assertEquals(2, count("sessions"))
        assertEquals(listOf("test-session-1-0-0", "test-session-2-0-0"), calls("translate").map { it.query["id"] })
    }

    @Test fun renewsInvalidSessionDuringDetectionEvenOnHttp200() {
        route = {
            if (it.path.endsWith("/detect") && count("detect") == 1)
                Response("""{"code":405,"message":"Session is invalid"}""")
            else defaultResponse(it)
        }
        assertEquals("fr", client.translate("Bonjour", "auto", "ru").sourceLanguage)
        assertEquals(2, count("sessions"))
        assertEquals(2, count("detect"))
        assertEquals("test-session-2-0-0", calls("translate").single().query["id"])
    }

    @Test fun doesNotLoopWhenFreshSessionIsAlsoRejected() {
        route = {
            if (it.path.endsWith("/translate")) Response("""{"code":405}""", 403)
            else defaultResponse(it)
        }
        val error = assertThrows(IllegalStateException::class.java) { client.translate("Hello", "en", "ru") }
        assertTrue(error.message!!.contains("новую сессию"))
        assertEquals(2, count("sessions"))
        assertEquals(2, count("translate"))
    }

    @Test fun doesNotRenewForUnrelated403() {
        route = {
            if (it.path.endsWith("/translate")) Response("""{"code":429,"message":"Limit exceeded"}""", 403)
            else defaultResponse(it)
        }
        val error = assertThrows(IllegalStateException::class.java) { client.translate("Hello", "en", "ru") }
        assertTrue(error.message!!.contains("HTTP 403"))
        assertEquals(1, count("sessions"))
        assertEquals(1, count("translate"))
    }

    @Test fun doesNotRenewForServerError() {
        route = {
            if (it.path.endsWith("/translate")) Response("{}", 503) else defaultResponse(it)
        }
        assertThrows(IllegalStateException::class.java) { client.translate("Hello", "en", "ru") }
        assertEquals(1, count("sessions"))
        assertEquals(1, count("translate"))
    }

    @Test fun rejectsSessionWithMissingId() {
        route = {
            if (it.path.endsWith("/sessions")) Response("""{"session":{"maxAge":120}}""")
            else defaultResponse(it)
        }
        assertThrows(IllegalStateException::class.java) { client.translate("Hello", "en", "ru") }
        assertEquals(0, count("translate"))
    }

    @Test fun rejectsSessionWithInvalidLifetime() {
        route = {
            if (it.path.endsWith("/sessions")) Response("""{"session":{"id":"test-session","maxAge":0}}""")
            else defaultResponse(it)
        }
        assertThrows(IllegalStateException::class.java) { client.translate("Hello", "en", "ru") }
        assertEquals(0, count("translate"))
    }

    @Test fun handlesHtmlInsteadOfSessionWithoutUsingItAsAToken() {
        route = {
            if (it.path.endsWith("/sessions")) Response("<html>Captcha</html>") else defaultResponse(it)
        }
        val error = assertThrows(IllegalStateException::class.java) { client.translate("Hello", "en", "ru") }
        assertTrue(error.message!!.contains("некорректный ответ"))
        assertEquals(0, count("translate"))
    }

    @Test fun requiresManualSelectionWhenDetectionIsEmpty() {
        route = {
            if (it.path.endsWith("/detect")) Response("""{"code":200,"lang":""}""") else defaultResponse(it)
        }
        val error = assertThrows(IllegalStateException::class.java) { client.translate("?!", "auto", "ru") }
        assertTrue(error.message!!.contains("вручную"))
        assertEquals(0, count("translate"))
    }

    @Test fun doesNotTreatApiErrorAsSuccessfulTranslation() {
        route = {
            if (it.path.endsWith("/translate")) Response("""{"code":413}""") else defaultResponse(it)
        }
        val error = assertThrows(IllegalStateException::class.java) { client.translate("Hello", "en", "ru") }
        assertTrue(error.message!!.contains("413"))
        assertEquals(1, count("translate"))
    }

    @Test fun sharesTheCorrectServiceSessionWithOcr() {
        client.translate("Hello", "en", "ru")
        val result = client.recognize(byteArrayOf(1, 2, 3), "image/jpeg")
        assertEquals("Hello\nworld" to "en", result)
        assertEquals(listOf("tr-text"), calls("sessions").map { it.query["srv"] })
        val ocr = calls("recognize").single()
        assertEquals("test-session-1", ocr.query["sid"])
        assertEquals("tr-image", ocr.query["srv"])
        assertTrue(ocr.headers["content-type"]!!.single().startsWith("multipart/form-data; boundary="))
        assertTrue(ocr.body.contains("Content-Type: image/jpeg"))
        client.translate("Hello again", "en", "ru")
        assertEquals(1, count("sessions"))
        assertEquals("test-session-1-0-0", calls("translate").last().query["id"])
    }

    @Test fun fetchesLanguagesWithoutCreatingASession() {
        val languages = client.parseLanguages(client.fetchLanguages())
        assertTrue(languages.contains("ru" to "Русский"))
        assertEquals(0, count("sessions"))
    }
}
