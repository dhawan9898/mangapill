package com.mangapill.app.data

import com.mangapill.app.data.opds.OpdsAuthInterceptor
import com.mangapill.app.data.opds.OpdsServer
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpdsServerTest {
    @After fun reset() = OpdsAuthInterceptor.update(emptyList())

    /** The sign-in a request to [url] leaves with. */
    private fun sentWith(url: String): String? {
        var header: String? = null
        val client = OkHttpClient.Builder().addInterceptor(OpdsAuthInterceptor).addInterceptor { chain ->
            header = chain.request().header("Authorization")
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("".toResponseBody(null)).build()
        }.build()
        client.newCall(Request.Builder().url(url).build()).execute().close()
        return header
    }

    private fun server(id: String, url: String, user: String = id) = OpdsServer(id, id, url, user, "pw")
    private fun basic(user: String) = Credentials.basic(user, "pw", Charsets.UTF_8)

    @Test fun twoServersOnOneAddressEachGetTheirOwnSignIn() {
        OpdsAuthInterceptor.update(listOf(server("alice", "http://nas/a/opds/catalog"), server("bob", "http://nas/b/opds/catalog")))
        assertEquals(basic("alice"), sentWith("http://nas/a/opds/catalog"))
        assertEquals(basic("bob"), sentWith("http://nas/b/opds/catalog/new"))
        // Feeds and pages beside a catalog go to the one sharing most of the path.
        assertEquals(basic("bob"), sentWith("http://nas/b/api/pages/1"))
        assertNull("could be either", sentWith("http://nas/covers/1"))
        assertNull(sentWith("https://nas/b/opds/catalog"))
        assertNull(sentWith("http://nas:81/b/opds/catalog"))
        assertNull(sentWith("http://cdn/b/opds/catalog"))
    }

    @Test fun aLoneServerSignsInAnywhereOnItsAddress() {
        OpdsAuthInterceptor.update(listOf(server("alice", "http://nas/opds/v1.2/catalog")))
        assertEquals(basic("alice"), sentWith("http://nas/api/pages/1"))
    }

    @Test fun aServerWithoutASignInIsNotSentItsNeighbours() {
        OpdsAuthInterceptor.update(listOf(server("alice", "http://nas/a"), OpdsServer("open", "open", "http://nas/b")))
        assertNull(sentWith("http://nas/b/feed"))
        assertNull(sentWith("http://nas/covers/1"))
    }

    @Test fun aPasswordThatCannotBeOpenedIsSavedAsItWas() {
        // No Android Keystore here, so opening it fails.
        val saved = """[{"id":"k","name":"K","url":"http://nas","username":"u","password":"enc1:c2VhbGVk"}]"""
        val loaded = OpdsServer.listFromJson(saved).single()
        assertEquals("", loaded.password)
        assertTrue(OpdsServer.listToJson(listOf(loaded)).contains("enc1:c2VhbGVk"))
        assertFalse("a new password replaces it", OpdsServer.listToJson(listOf(loaded.copy(password = "new"))).contains("c2VhbGVk"))
    }
}
