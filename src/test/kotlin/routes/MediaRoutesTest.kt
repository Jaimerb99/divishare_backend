package com.jrb.routes

import com.jrb.support.Fixtures
import com.jrb.support.Session
import com.jrb.support.api
import com.jrb.support.createExpense
import com.jrb.support.newUser
import com.jrb.support.newWorld
import com.jrb.support.runTestApp
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import java.util.Base64
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

// None of these tests reach Cloudinary: uploads are only tested with inputs that are rejected
// before the upload, and downloads only check the redirect that the server builds.
// The upload happy path needs MediaService behind an interface so a fake can replace it.
class MediaRoutesTest {

    private val notBase64 = "%%% this is not base64 %%%"

    // A text file encoded as base64: valid base64, but not an image
    private val textAsBase64 = Base64.getEncoder().encodeToString("this is not an image".toByteArray())

    private suspend fun ApplicationTestBuilder.getNoRedirect(path: String, session: Session): HttpResponse =
        createClient { followRedirects = false }.get(path) {
            header(HttpHeaders.Authorization, session.bearer)
        }

    // ------------------------------------------------------------- authentication

    @Test
    fun `every media route requires a token`() = runTestApp {
        val id = UUID.randomUUID().toString()

        assertEquals(HttpStatusCode.Unauthorized, api(HttpMethod.Post, "/media/upload", body = Fixtures.uploadReceiptBody("AAAA", id)).status)
        assertEquals(HttpStatusCode.Unauthorized, api(HttpMethod.Post, "/media/avatar/upload", body = Fixtures.uploadAvatarBody("AAAA")).status)
        assertEquals(HttpStatusCode.Unauthorized, api(HttpMethod.Get, "/media/receipt/$id").status)
        assertEquals(HttpStatusCode.Unauthorized, api(HttpMethod.Get, "/media/avatar/$id").status)
    }

    // ------------------------------------------------------------ upload: rejects

    @Test
    fun `receipt upload with malformed JSON returns 400`() = runTestApp {
        val user = newUser("user")
        assertEquals(HttpStatusCode.BadRequest, api(HttpMethod.Post, "/media/upload", user, "{ nope").status)
    }

    @Test
    fun `receipt upload with invalid base64 returns 400`() = runTestApp {
        val w = newWorld()
        val expenseId = createExpense(w.owner, w.groupId, w.owner)

        val res = api(HttpMethod.Post, "/media/upload", w.owner, Fixtures.uploadReceiptBody(notBase64, expenseId))

        assertEquals(HttpStatusCode.BadRequest, res.status)
    }

    @Test
    fun `receipt upload of something that is not an image returns 415`() = runTestApp {
        val w = newWorld()
        val expenseId = createExpense(w.owner, w.groupId, w.owner)

        val res = api(HttpMethod.Post, "/media/upload", w.owner, Fixtures.uploadReceiptBody(textAsBase64, expenseId))

        assertEquals(HttpStatusCode.UnsupportedMediaType, res.status)
    }

    @Test
    fun `receipt upload by someone outside the group returns 403`() = runTestApp {
        val w = newWorld()
        val expenseId = createExpense(w.owner, w.groupId, w.owner)

        val res = api(HttpMethod.Post, "/media/upload", w.outsider, Fixtures.uploadReceiptBody(textAsBase64, expenseId))

        assertEquals(HttpStatusCode.Forbidden, res.status)
    }

    @Test
    fun `receipt upload for an unknown expense returns 404`() = runTestApp {
        val user = newUser("user")
        val res = api(HttpMethod.Post, "/media/upload", user, Fixtures.uploadReceiptBody(textAsBase64, UUID.randomUUID().toString()))
        assertEquals(HttpStatusCode.NotFound, res.status)
    }

    @Test
    fun `a client cannot choose the storage folder of a receipt`() = runTestApp {
        // The old request accepted a "folder", which allowed overwriting avatars; now an unknown field is rejected
        val w = newWorld()
        val expenseId = createExpense(w.owner, w.groupId, w.owner)
        val body = """{"expenseId":"$expenseId","base64Image":"$textAsBase64","folder":"avatars"}"""

        val res = api(HttpMethod.Post, "/media/upload", w.owner, body)

        assertTrue(res.status == HttpStatusCode.BadRequest || res.status == HttpStatusCode.UnsupportedMediaType)
    }

    @Test
    fun `avatar upload with malformed JSON returns 400`() = runTestApp {
        val user = newUser("user")
        assertEquals(HttpStatusCode.BadRequest, api(HttpMethod.Post, "/media/avatar/upload", user, "{ nope").status)
    }

    @Test
    fun `avatar upload with invalid base64 returns 400`() = runTestApp {
        val user = newUser("user")
        val res = api(HttpMethod.Post, "/media/avatar/upload", user, Fixtures.uploadAvatarBody(notBase64))
        assertEquals(HttpStatusCode.BadRequest, res.status)
    }

    @Test
    fun `avatar upload of something that is not an image returns 415`() = runTestApp {
        val user = newUser("user")
        val res = api(HttpMethod.Post, "/media/avatar/upload", user, Fixtures.uploadAvatarBody(textAsBase64))
        assertEquals(HttpStatusCode.UnsupportedMediaType, res.status)
    }

    @Test
    fun `upload of a huge payload is rejected with 413`() = runTestApp {
        val user = newUser("user")
        val hugeBase64 = "A".repeat(20_000_000)
        val res = api(HttpMethod.Post, "/media/avatar/upload", user, Fixtures.uploadAvatarBody(hugeBase64))
        assertEquals(HttpStatusCode.PayloadTooLarge, res.status)
    }

    // ---------------------------------------------------------------- downloads

    @Test
    fun `receipt download redirects to the storage url`() = runTestApp {
        val w = newWorld()
        val expenseId = createExpense(w.owner, w.groupId, w.owner)

        val res = getNoRedirect("/media/receipt/$expenseId", w.member)

        assertEquals(HttpStatusCode.Found, res.status)
        val location = res.headers[HttpHeaders.Location]
        assertNotNull(location)
        assertTrue(location.contains(expenseId), "The redirect should point to the file of that expense")
    }

    @Test
    fun `an outsider cannot fetch the receipt of an expense of another group`() = runTestApp {
        val w = newWorld()
        val expenseId = createExpense(w.owner, w.groupId, w.owner)

        assertEquals(HttpStatusCode.Forbidden, getNoRedirect("/media/receipt/$expenseId", w.outsider).status)
    }

    @Test
    fun `fetching the receipt of an unknown expense returns 404`() = runTestApp {
        val user = newUser("user")
        assertEquals(HttpStatusCode.NotFound, getNoRedirect("/media/receipt/${UUID.randomUUID()}", user).status)
    }

    @Test
    fun `fetching a receipt with an invalid id returns 400`() = runTestApp {
        val user = newUser("user")
        assertEquals(HttpStatusCode.BadRequest, getNoRedirect("/media/receipt/not-a-uuid", user).status)
    }

    @Test
    fun `avatar download redirects to the storage url`() = runTestApp {
        val user = newUser("user")
        val other = newUser("other")

        val res = getNoRedirect("/media/avatar/${other.userId}", user)

        assertEquals(HttpStatusCode.Found, res.status)
        val location = res.headers[HttpHeaders.Location]
        assertNotNull(location)
        assertTrue(location.contains(other.userId))
    }
}
