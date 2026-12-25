package smoke

import com.adkhambek.ktor.kit.Body
import com.adkhambek.ktor.kit.ContributesAPI
import com.adkhambek.ktor.kit.DELETE
import com.adkhambek.ktor.kit.Field
import com.adkhambek.ktor.kit.FormUrlEncoded
import com.adkhambek.ktor.kit.GET
import com.adkhambek.ktor.kit.Header
import com.adkhambek.ktor.kit.KtorClient
import com.adkhambek.ktor.kit.Multipart
import com.adkhambek.ktor.kit.POST
import com.adkhambek.ktor.kit.Part
import com.adkhambek.ktor.kit.Path
import com.adkhambek.ktor.kit.Query
import com.adkhambek.ktor.kit.Response
import com.adkhambek.ktor.kit.create
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.content.TextContent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable

@Serializable
data class Post(val id: Int, val title: String)

@ContributesAPI
interface SmokeApi {
    @GET("posts/{id}") suspend fun get(@Path("id") id: Int): Post
    @GET("posts") suspend fun wrapped(): Response<List<Post>>
    @GET("tags") suspend fun tags(@Query("q") q: String, @Header("X-Trace") trace: String): Map<String, String>
    @POST("echo") suspend fun echo(@Body post: Post): String
    @FormUrlEncoded @POST("form") suspend fun form(@Field("name") name: String): String
    @Multipart @POST("upload") suspend fun upload(
        @Part("meta") meta: String,
        @Part(value = "file", fileName = "a.txt") file: ByteArray,
    ): String
    @DELETE("posts/{id}") suspend fun delete(@Path("id") id: Int)
    @GET("stream") fun stream(): Flow<Post>
}

/**
 * Run from the ProGuard-processed jar by the `proguardSmokeTest` task. Everything here is
 * shrunk and obfuscated except [main], so each check fails if a shrinker breaks the
 * generated `Impl`, the runtime it calls, or the serializers it references.
 */
fun main() = runBlocking {
    val http = HttpClient(MockEngine) {
        engine {
            addHandler { request ->
                val path = request.url.encodedPath
                respond(
                    when {
                        path.endsWith("/echo") -> (request.body as TextContent).text
                        path.endsWith("/tags") ->
                            """{"q":"${request.url.parameters["q"]}","trace":"${request.headers["X-Trace"]}"}"""
                        path.endsWith("/stream") -> "{\"id\":1,\"title\":\"a\"}\n{\"id\":2,\"title\":\"b\"}"
                        path.endsWith("/posts") -> """[{"id":1,"title":"first"}]"""
                        path.endsWith("/posts/7") && request.method.value == "GET" -> """{"id":7,"title":"seven"}"""
                        else -> "ok"
                    }
                )
            }
        }
    }
    val api = KtorClient("https://example.test/", http).create<SmokeApi>()

    check(api.get(7) == Post(7, "seven")) { "typed GET" }
    val wrapped = api.wrapped()
    check(wrapped.isSuccess && wrapped.body == listOf(Post(1, "first"))) { "Response<List<T>>" }
    check(api.tags("kotlin", "t-1") == mapOf("q" to "kotlin", "trace" to "t-1")) { "query, header, Map" }
    // The wire names must be the source names, not obfuscated ones.
    check(api.echo(Post(1, "hello")) == """{"id":1,"title":"hello"}""") { "@Body JSON field names" }
    check(api.form("x") == "ok") { "form" }
    check(api.upload("m", "bytes".encodeToByteArray()) == "ok") { "multipart" }
    api.delete(1)
    check(api.stream().toList() == listOf(Post(1, "a"), Post(2, "b"))) { "Flow<T>" }

    http.close()
    println("proguard smoke OK")
}
