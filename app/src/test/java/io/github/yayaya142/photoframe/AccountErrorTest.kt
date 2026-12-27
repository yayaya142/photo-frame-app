package io.github.yayaya142.photoframe

import io.github.yayaya142.photoframe.google.AccountClient
import io.github.yayaya142.photoframe.google.AccountException
import io.github.yayaya142.photoframe.google.AccountStore
import io.github.yayaya142.photoframe.google.JsonHttp
import io.github.yayaya142.photoframe.google.Vault
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Answers that Google really gives, or that must never be trusted. */
@RunWith(RobolectricTestRunner::class)
class AccountErrorTest {
    private val plain = object : Vault { override fun lock(text: String) = text; override fun open(locked: String) = locked }
    private val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<App>()
    private fun client(status: Int, body: String) = AccountClient(AccountStore(app, plain), JsonHttp { _, _, _, _ -> status to body })

    @Test fun `an unknown client is named as such`() {
        for (status in listOf(400, 401)) {
            val e = assertThrows(AccountException::class.java) {
                client(status, """{"error":"invalid_client","error_description":"The OAuth client was not found."}""").startSignIn("Frame")
            }
            assertEquals(AccountException.Reason.WRONG_CLIENT, e.reason)
        }
    }

    @Test fun `only Google's own secure addresses are shown`() {
        fun start(address: String) = client(200, """{"device_code":"d","user_code":"A","verification_url":"$address"}""").startSignIn("Frame")
        assertEquals("https://www.google.com/device", start("https://www.google.com/device").address)
        for (bad in listOf("http://www.google.com/device", "https://google.com.example.org/", "https://evilgoogle.com/", "https://google.com@example.org/", "intent:x", "not an address"))
            assertThrows(bad, IOException::class.java) { start(bad) }
    }

    @Test fun `a client of another type is refused`() {
        assertFalse(client(200, "").useClientFile("""{"web":{"client_id":"1.apps.googleusercontent.com"}}"""))
        assertFalse(client(200, "").useClientFile("""{"installed":{"client_id":"1.example.org"}}"""))
    }
}
