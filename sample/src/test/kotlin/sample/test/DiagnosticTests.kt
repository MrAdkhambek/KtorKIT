package sample.test

import com.adkhambek.ktor.kit.compiler.KtorKitCompilerPluginRegistrar
import com.tschuchort.compiletesting.JvmCompilationResult
import com.tschuchort.compiletesting.KotlinCompilation
import com.tschuchort.compiletesting.SourceFile
import org.intellij.lang.annotations.Language
import org.jetbrains.kotlin.compiler.plugin.ExperimentalCompilerApi
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Prepended to every snippet, so each test shows only the declaration it is about. */
private const val SNIPPET_IMPORTS = "import com.adkhambek.ktor.kit.*\nimport kotlinx.coroutines.flow.Flow\n"

private const val NON_SERIALIZABLE_RETURN = """
    data class NotSerializable(val id: Int)

    @ContributesAPI
    interface Api {
        @GET("x") suspend fun get(): NotSerializable
    }
"""

@OptIn(ExperimentalCompilerApi::class)
private fun compile(@Language("kotlin", prefix = SNIPPET_IMPORTS) snippet: String): JvmCompilationResult {
    return KotlinCompilation().apply {
        sources = listOf(SourceFile.kotlin("Bad.kt", SNIPPET_IMPORTS + snippet.trimIndent()))
        compilerPluginRegistrars = listOf(KtorKitCompilerPluginRegistrar())
        inheritClassPath = true
        messageOutputStream = System.out
        verbose = false
    }.compile()
}

/**
 * Asserts the plugin rejected the snippet. Always attaches the compiler output, so a
 * regression reports which diagnostics actually fired instead of a bare enum mismatch.
 */
private fun JvmCompilationResult.assertFailedWith(vararg expectedInMessage: String) {
    assertEquals(
        KotlinCompilation.ExitCode.COMPILATION_ERROR,
        exitCode,
        "expected a compile error. messages were:\n$messages",
    )
    for (expected in expectedInMessage) {
        assertTrue(expected in messages, "expected \"$expected\" in messages, but got:\n$messages")
    }
}

/** Asserts the snippet compiled cleanly, reporting the compiler output when it did not. */
private fun JvmCompilationResult.assertCompiled() {
    assertEquals(KotlinCompilation.ExitCode.OK, exitCode, messages)
}

/** Asserts [unexpected] is absent from the compiler output. */
private fun JvmCompilationResult.assertNotReported(unexpected: String) {
    assertFalse(unexpected in messages, "expected a clean diagnostic, got:\n$messages")
}

class ContributesApiOnInterfaceCheckerTests {
    @Test fun `@ContributesAPI on a class produces error`() {
        compile(
            """
            @ContributesAPI
            class BadOnClass
            """
        ).assertFailedWith("@ContributesAPI may only be applied to an interface")
    }

    @Test fun `@ContributesAPI on an object produces error`() {
        compile(
            """
            @ContributesAPI
            object BadObject
            """
        ).assertFailedWith("@ContributesAPI may only be applied to an interface")
    }

    @Test fun `@ContributesAPI on an abstract class produces error`() {
        compile(
            """
            @ContributesAPI
            abstract class BadAbstract
            """
        ).assertFailedWith("@ContributesAPI may only be applied to an interface")
    }
}

class HttpVerbCheckerTests {
    @Test fun `function with no HTTP verb produces error`() {
        compile(
            """
            @ContributesAPI
            interface Api {
                suspend fun missingVerb(): String
            }
            """
        ).assertFailedWith("must declare exactly one HTTP verb annotation")
    }

    @Test fun `function with two HTTP verbs produces error`() {
        compile(
            """
            @ContributesAPI
            interface Api {
                @GET("a")
                @POST("a")
                suspend fun multipleVerbs(): String
            }
            """
        ).assertFailedWith("declares more than one HTTP verb annotation")
    }

    @Test fun `function in non-ContributesAPI interface is not checked`() {
        // Not annotated -> our checker shouldn't fire even though no verb annotation present
        compile(
            """
            interface NotMyApi {
                suspend fun noVerbHere(): String
            }
            """
        ).assertCompiled()
    }
}

class PathPlaceholderCheckerTests {
    @Test fun `extra @Path with no template placeholder produces error`() {
        compile(
            """
            @ContributesAPI
            interface Api {
                @GET("posts/{id}")
                suspend fun extra(@Path("id") id: Int, @Path("notInUrl") name: String): String
            }
            """
        ).assertFailedWith("@Path(\"notInUrl\") has no matching {notInUrl} placeholder")
    }

    @Test fun `template placeholder with no @Path param produces error`() {
        compile(
            """
            @ContributesAPI
            interface Api {
                @GET("posts/{id}/comments/{commentId}")
                suspend fun missing(@Path("id") id: Int): String
            }
            """
        ).assertFailedWith("URL template contains {commentId} but no @Path(\"commentId\")")
    }

    @Test fun `path with template and matching @Path is OK`() {
        compile(
            """
            @ContributesAPI
            interface Api {
                @GET("posts/{id}")
                suspend fun ok(@Path("id") id: Int): String
            }
            """
        ).assertCompiled()
    }

    @Test fun `multiple placeholders all matched is OK`() {
        compile(
            """
            @ContributesAPI
            interface Api {
                @GET("users/{userId}/posts/{postId}")
                suspend fun ok(@Path("userId") u: Int, @Path("postId") p: Int): String
            }
            """
        ).assertCompiled()
    }
}

class FormEncodingCheckerTests {
    @Test fun `@Field without @FormUrlEncoded produces error`() {
        compile(
            """
            @ContributesAPI
            interface Api {
                @POST("res")
                suspend fun bad(@Field("name") name: String): String
            }
            """
        ).assertFailedWith("requires the function to be annotated @FormUrlEncoded")
    }

    @Test fun `@FieldMap without @FormUrlEncoded produces error`() {
        compile(
            """
            @ContributesAPI
            interface Api {
                @POST("res")
                suspend fun bad(@FieldMap m: Map<String, Any?>): String
            }
            """
        ).assertFailedWith("requires the function to be annotated @FormUrlEncoded")
    }

    @Test fun `@Field with @FormUrlEncoded is OK`() {
        compile(
            """
            @ContributesAPI
            interface Api {
                @FormUrlEncoded
                @POST("res")
                suspend fun ok(@Field("name") name: String, @FieldMap extra: Map<String, Any?>): String
            }
            """
        ).assertCompiled()
    }

    @Test fun `@Body without @FormUrlEncoded is unaffected`() {
        compile(
            """
            @ContributesAPI
            interface Api {
                @POST("res")
                suspend fun ok(@Body s: String): String
            }
            """
        ).assertCompiled()
    }
}

class MultipartCheckerTests {
    @Test fun `@Part without @Multipart produces error`() {
        compile(
            """
            @ContributesAPI
            interface Api {
                @POST("upload")
                suspend fun bad(@Part("file") file: String): String
            }
            """
        ).assertFailedWith("@Part requires the function to be annotated @Multipart")
    }

    @Test fun `@Part with @Multipart is OK`() {
        compile(
            """
            @ContributesAPI
            interface Api {
                @Multipart
                @POST("upload")
                suspend fun ok(
                    @Part("meta") meta: String,
                    @Part(value = "file", fileName = "a.txt") file: ByteArray,
                ): String
            }
            """
        ).assertCompiled()
    }

    @Test fun `@FormUrlEncoded plus @Multipart produces error`() {
        compile(
            """
            @ContributesAPI
            interface Api {
                @FormUrlEncoded
                @Multipart
                @POST("upload")
                suspend fun bad(): String
            }
            """
        ).assertFailedWith("pick one body encoding")
    }

    @Test fun `@Field inside a @Multipart function produces error`() {
        compile(
            """
            @ContributesAPI
            interface Api {
                @Multipart
                @POST("upload")
                suspend fun bad(@Field("name") name: String): String
            }
            """
        ).assertFailedWith("@FormUrlEncoded")
    }
}

class BodyEncodingConflictTests {
    @Test fun `@Body on a @Multipart function produces error`() {
        compile(
            """
            @ContributesAPI
            interface Api {
                @Multipart
                @POST("upload")
                suspend fun bad(
                    @Part(value = "file", fileName = "a.png") file: ByteArray,
                    @Body meta: String,
                ): String
            }
            """
        ).assertFailedWith("@Body cannot be combined with")
    }

    @Test fun `@Body on a @FormUrlEncoded function produces error`() {
        compile(
            """
            @ContributesAPI
            interface Api {
                @FormUrlEncoded
                @POST("res")
                suspend fun bad(@Field("n") n: String, @Body meta: String): String
            }
            """
        ).assertFailedWith("@Body cannot be combined with")
    }

    @Test fun `@Body alone remains valid`() {
        compile(
            """
            @ContributesAPI
            interface Api {
                @POST("res")
                suspend fun ok(@Body s: String): String
            }
            """
        ).assertCompiled()
    }
}

class StreamingCompilationTests {
    // Note: the kotlinx-serialization plugin is not applied in this harness, so
    // these cases deliberately stick to Flow<String>, which needs no serializer.
    @Test fun `Flow of String return type compiles`() {
        compile(
            """
            @ContributesAPI
            interface Api {
                @GET("stream") fun lines(): Flow<String>
            }
            """
        ).assertCompiled()
    }

    @Test fun `non-suspend Flow function is accepted by the verb checker`() {
        compile(
            """
            @ContributesAPI
            interface Api {
                @POST("stream") fun lines(): Flow<String>
            }
            """
        ).assertCompiled()
    }
}

class NonSerializableTypeTests {
    @Test fun `non-Serializable return type reports a readable error`() {
        compile(NON_SERIALIZABLE_RETURN)
            .assertFailedWith("cannot build a serializer for", "Annotate the type with @Serializable")
    }

    @Test fun `non-Serializable type does not surface an internal exception`() {
        compile(NON_SERIALIZABLE_RETURN).assertNotReported("IllegalStateException")
    }

    @Test fun `non-Serializable @Body reports a readable error`() {
        compile(
            """
            data class NotSerializable(val id: Int)

            @ContributesAPI
            interface Api {
                @POST("x") suspend fun send(@Body b: NotSerializable): String
            }
            """
        ).assertFailedWith("cannot build a serializer for")
    }
}

class ControlGroupTests {
    @Test fun `well-formed @ContributesAPI compiles cleanly`() {
        compile(
            """
            @ContributesAPI
            interface GoodApi {
                @GET("posts/{id}")
                suspend fun get(@Path("id") id: Int, @Query("q") q: String?): String
            }
            """
        ).assertCompiled()
    }

    @Test fun `interface with declared baseUrl compiles`() {
        compile(
            """
            @ContributesAPI(baseUrl = "https://api.example/")
            interface GoodApi {
                @GET("posts")
                suspend fun list(): String
            }
            """
        ).assertCompiled()
    }
}

class ParameterBindingCheckerTests {
    @Test fun `unannotated parameter produces error`() {
        compile(
            """
            @ContributesAPI
            interface Api {
                @GET("search")
                suspend fun search(q: String): String
            }
            """
        ).assertFailedWith("Parameter has no KtorKit annotation")
    }

    @Test fun `two binding annotations on one parameter produces error`() {
        compile(
            """
            @ContributesAPI
            interface Api {
                @GET("search")
                suspend fun search(@Query("q") @Header("X-Q") q: String): String
            }
            """
        ).assertFailedWith("more than one KtorKit binding annotation")
    }

    @Test fun `every parameter annotated is OK`() {
        compile(
            """
            @ContributesAPI
            interface Api {
                @GET("posts/{id}")
                suspend fun get(@Path("id") id: Int, @Query("q") q: String?): String
            }
            """
        ).assertCompiled()
    }

    @Test fun `zero-parameter function is OK`() {
        compile(
            """
            @ContributesAPI
            interface Api {
                @GET("posts") suspend fun list(): String
            }
            """
        ).assertCompiled()
    }
}

class UnitReturnTests {
    @Test fun `Unit return compiles without a serializer`() {
        compile(
            """
            @ContributesAPI
            interface Api {
                @DELETE("posts/{id}")
                suspend fun delete(@Path("id") id: Int)
            }
            """
        ).assertCompiled()
    }
}

class DiagnosticLocationTests {
    @Test fun `serializer error reports the source file`() {
        compile(NON_SERIALIZABLE_RETURN).assertFailedWith("cannot build a serializer for", "Bad.kt")
    }
}
