package sample.test

import com.adkhambek.ktor.kit.KtorClient
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandler
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import kotlin.test.assertTrue

/** The most recent request seen by a [mockSetup] client; blank until one is sent. */
class CapturedRequest {
    var url: String = ""
    var method: String = ""
    var headers: Headers = Headers.Empty
    var body: String = ""

    fun header(name: String): String? = headers[name]

    fun query(name: String): String? = Url(url).parameters[name]

    fun pathOf(): String = url.substringBefore('?')

    fun assertContentTypeContains(expected: String) {
        val contentType = header(HttpHeaders.ContentType)
        assertTrue(contentType?.contains(expected) == true, "Content-Type=$contentType")
    }

    fun assertBodyContains(vararg expected: String) {
        for (text in expected) assertTrue(text in body, "expected \"$text\" in body, but got:\n$body")
    }
}

/** A client whose every request is answered by [handler] instead of the network. */
fun mockKtorClient(
    baseUrl: String = "https://example.test/",
    handler: MockRequestHandler,
): KtorClient {
    val http = HttpClient(MockEngine) {
        engine { addHandler(handler) }
    }
    return KtorClient(baseUrl = baseUrl, httpClient = http)
}

/** A client that always returns the given response, paired with the request it captured. */
fun mockSetup(
    baseUrl: String = "https://example.test/",
    responseBody: String = "{}",
    statusCode: HttpStatusCode = HttpStatusCode.OK,
    contentType: String = "application/json",
    extraHeaders: Map<String, String> = emptyMap(),
): Pair<KtorClient, CapturedRequest> {
    val capture = CapturedRequest()
    val responseHeaders = Headers.build {
        append(HttpHeaders.ContentType, contentType)
        for ((name, value) in extraHeaders) append(name, value)
    }
    val client = mockKtorClient(baseUrl) { request ->
        capture.url = request.url.toString()
        capture.method = request.method.value
        capture.headers = Headers.build {
            appendAll(request.headers)
            // Ktor keeps a body's content type on the body, not among the request headers.
            request.body.contentType?.let { set(HttpHeaders.ContentType, it.toString()) }
        }
        capture.body = request.body.toByteArray().decodeToString()
        respond(content = responseBody, status = statusCode, headers = responseHeaders)
    }
    return client to capture
}
