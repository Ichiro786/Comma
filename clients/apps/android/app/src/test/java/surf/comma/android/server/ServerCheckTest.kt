package surf.comma.android.server

import kotlinx.coroutines.runBlocking
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.ConnectException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ServerCheckTest {
    private val address = (ServerAddress.parse("example.org") as ServerAddress.Good).address
    private fun run(server: FakeServer) = runBlocking { ServerCheck(server.client).run(address) }

    @Test fun aRightServerPassesAndNamesItsWaysToSignIn() {
        val email = run(FakeServer())
        assertTrue(email.usable)
        assertEquals(emptyMap<ServerPart, PartFault>(), email.faults)
        assertTrue(email.email)
        assertEquals(GoogleOffer.NOT_SET_UP, email.google)
        assertEquals(GoogleOffer.READY, run(FakeServer(googleReady = true)).google)
    }

    @Test fun eachFailureIsTheOneOfItsOwnPart() {
        val cases = listOf(
            UnknownHostException("api.example.org") to ServerFault.DNS,
            IOException(SSLHandshakeException("expired")) to ServerFault.TLS,
            ConnectException("refused") to ServerFault.UNREACHABLE,
            FakeServer.Reply(502, "Bad gateway", "text/html") to ServerFault.DOWN,
            FakeServer.Reply(403, "Sign in to continue", "text/html") to ServerFault.REFUSED,
            FakeServer.Reply(302, "", "text/html") to ServerFault.REDIRECTED,
            FakeServer.Reply(200, "<title>Welcome to nginx</title>", "text/html") to ServerFault.NOT_COMMA,
        )
        for ((answer, fault) in cases) {
            val server = FakeServer().apply { answers["api.example.org"] = answer }
            val report = run(server)
            assertEquals(mapOf(ServerPart.API to fault), report.faults.mapValues { it.value.fault })
            assertFalse(report.usable)
        }
    }

    @Test fun anotherServiceThatIsHealthyIsNotComma() {
        val server = FakeServer().apply { answers["api.example.org/v1/comma/auth/session"] = FakeServer.Reply(401, """{"error":"token missing"}""") }
        assertEquals(ServerFault.NOT_COMMA, run(server).faults.getValue(ServerPart.API).fault)
        server.answers["api.example.org/v1/comma/auth/session"] = FakeServer.Reply(200, """{"user":1}""")
        assertEquals(ServerFault.NOT_COMMA, run(server).faults.getValue(ServerPart.API).fault)
    }

    @Test fun theAppCanDoWithoutAdminAndSalix() {
        val server = FakeServer().apply {
            answers["admin.example.org"] = UnknownHostException()
            answers["salix.example.org"] = FakeServer.Reply(503, "", "text/plain")
        }
        val report = run(server)
        assertTrue(report.usable)
        assertEquals(setOf(ServerPart.ADMIN, ServerPart.SALIX), report.faults.keys)
    }

    /** A check happens before anyone trusts the server: it must carry nothing of the person's. */
    @Test fun aCheckSendsNoAccountData() {
        val server = FakeServer()
        run(server)
        assertTrue(server.asked.size <= 6)
        for (request in server.asked) {
            assertNull(request.header("Authorization"))
            assertNull(request.header("Cookie"))
            assertNull(request.url.query)
            val body = request.body?.let { Buffer().also(it::writeTo).readUtf8() } ?: continue
            assertTrue(body, body == """{"email":"","platform":"android"}""" || body == """{"platform":"android"}""")
        }
    }

    @Test fun theConnectionTestAsksOnlyTheApi() = runBlocking {
        val server = FakeServer()
        assertNull(ServerCheck(server.client).api(address.server))
        assertEquals(setOf("api.example.org"), server.asked.map { it.url.host }.toSet())
    }
}
