package org.openlearning.app

import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

class PickFeedbackTest {
    private val requests = mutableListOf<Request>()
    private fun api(code: Int): LearningApi {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            requests += chain.request()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("test")
                .body("".toResponseBody("application/json".toMediaType())).build()
        }.build()
        return Retrofit.Builder().baseUrl("http://server.test/").client(client)
            .addConverterFactory(GsonConverterFactory.create(apiGson)).build().create(LearningApi::class.java)
    }
    private fun picks() = apiGson.fromJson(
        """{"interests":[],"items":[
            {"id":"a","title":"A","url":"https://a.example","publisher":"P","published_at":null,"matched_interests":[],"rating":null},
            {"id":"b","title":"B","url":"https://b.example","publisher":"P","published_at":null,"matched_interests":[],"rating":"not_for_me"},
            {"id":"c","title":"C","url":"https://c.example","publisher":"P","published_at":null,"matched_interests":[]}]}""",
        DiscoveryPicks::class.java,
    )

    @Test fun ratingIsSentWithTheSelectedInterests() = runBlocking {
        api(204).ratePick("a", PickRating(WORTHWHILE, listOf("africa", "technology")))
        val request = requests.single()
        assertEquals("PUT", request.method)
        assertEquals("/api/v1/discover/picks/a/feedback", request.url.encodedPath)
        val body = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
        assertEquals("""{"rating":"worthwhile","interests":["africa","technology"]}""", body)
    }
    @Test fun undoDeletesTheRating() = runBlocking {
        api(204).undoPickRating("a")
        assertEquals("DELETE", requests.single().method)
        assertEquals("/api/v1/discover/picks/a/feedback", requests.single().url.encodedPath)
    }
    @Test fun serverErrorsAreNotMistakenForSuccess() {
        assertThrows(HttpException::class.java) { runBlocking { api(404).ratePick("a", PickRating(WORTHWHILE, emptyList())) } }
        assertThrows(HttpException::class.java) { runBlocking { api(500).undoPickRating("a") } }
    }
    @Test fun ratingsDecodeIncludingFromAnOlderServer() {
        assertEquals(listOf(null, NOT_FOR_ME, null), picks().items.map { it.rating })
    }
    @Test fun ratingChangesOnlyThatPickAndKeepsOrder() {
        val rated = picks().withRating("a", WORTHWHILE)
        assertEquals(listOf("a", "b", "c"), rated.items.map { it.id })
        assertEquals(listOf(WORTHWHILE, NOT_FOR_ME, null), rated.items.map { it.rating })
        assertEquals(picks(), rated.withRating("a", null))
    }
    @Test fun labelsAppearOnlyOnceRated() {
        assertNull(ratingLabel(null))
        assertEquals("Marked worth reading", ratingLabel(WORTHWHILE))
        assertEquals("Marked not for me", ratingLabel(NOT_FOR_ME))
    }
}
