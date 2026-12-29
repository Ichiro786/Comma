package surf.comma.android.server

import android.content.ClipboardManager
import android.view.View
import android.widget.TextView
import androidx.activity.ComponentActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import surf.comma.android.R
import surf.comma.android.auth.AuthProblem
import surf.comma.android.auth.AuthState
import surf.comma.android.core.RequestLog
import surf.comma.android.ui.connection.ConnectionErrorController
import surf.comma.android.ui.connection.ConnectionErrorReason
import surf.comma.android.ui.connection.ConnectionErrorView

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-mdpi")
class RequestFailureTest {
    private val log = RequestLog()

    @Before fun fresh() = Servers.reload()
    @After fun restore() {
        Servers.choose(org.robolectric.RuntimeEnvironment.getApplication(), Servers.builtIn)
        Servers.reload()
    }
    private fun answered(path: String, status: Int, code: String? = null) = log.add("POST", path, status, code, null, System.currentTimeMillis())
    private fun failed(error: Throwable) = log.add("GET", "/v1/comma/auth/session", null, null, error, System.currentTimeMillis())
    private fun opening(answered: Boolean = false) = RequestFailures.opening(log.recent(), answered)?.kind

    @Test fun eachCauseHasItsOwnName() {
        for ((error, kind) in listOf(java.net.UnknownHostException() to FailureKind.DNS,
            javax.net.ssl.SSLHandshakeException("no") to FailureKind.TLS,
            java.net.SocketTimeoutException() to FailureKind.TIMEOUT,
            java.net.ConnectException("failed to connect: ECONNREFUSED (Connection refused)") to FailureKind.REFUSED,
            java.io.IOException("reset") to FailureKind.NO_ANSWER)) {
            failed(error)
            assertEquals(kind, opening())
        }
        for ((status, kind) in listOf(401 to FailureKind.SIGN_IN, 403 to FailureKind.SIGN_IN, 404 to FailureKind.REJECTED,
            409 to FailureKind.REJECTED, 500 to FailureKind.SERVER, 503 to FailureKind.SERVER, 302 to FailureKind.REDIRECT,
            200 to FailureKind.UNEXPECTED, 202 to null)) {
            answered("/v1/comma/me/bootstrap", status)
            assertEquals("$status", kind, opening())
        }
    }

    @Test fun aGoodSessionCheckExplainsNothing() {
        answered("/v1/comma/auth/session", 200)
        assertNull(opening())
        assertEquals(FailureKind.UNEXPECTED, opening(answered = true))
    }

    /** The screen of the bug report: the server is up, and answered the chat's first request with an error. */
    @Test fun aServerThatAnsweredIsNeverCalledUnreachable() {
        answered("/v1/comma/me/bootstrap", 503, "workspace_unavailable")
        Robolectric.buildActivity(ComponentActivity::class.java).use { controller ->
            val activity = controller.get()
            activity.setTheme(R.style.Theme_Chat)
            controller.setup()
            val page = ConnectionErrorView(activity)
            activity.setContentView(page)
            val errors = ConnectionErrorController(onChanged = { it?.let(page::render) }, onRetry = {},
                cause = { _, answered -> RequestFailures.opening(log.recent(), answered) })
            errors.present(AuthState.Retry(AuthProblem.NETWORK))

            assertEquals(ConnectionErrorReason.UNREACHABLE, errors.state?.reason)
            val title = page.findViewById<TextView>(R.id.connection_error_title).text.toString()
            val detail = page.findViewById<TextView>(R.id.connection_error_detail).text.toString()
            assertEquals("The server has a problem", title)
            assertTrue(detail, "503 (workspace_unavailable)" in detail && "/v1/comma/me/bootstrap" in detail)

            // Offline is said as offline, whatever the last request did.
            errors.connectivityChanged(false)
            assertEquals("You’re offline", page.findViewById<TextView>(R.id.connection_error_title).text.toString())
        }
    }

    @Test fun theDiagnosticsNameTheServerAndTheRequestsAndNothingOfTheAccounts() {
        Robolectric.buildActivity(ComponentActivity::class.java).use { controller ->
            val activity = controller.get()
            activity.setTheme(R.style.Theme_Chat)
            controller.setup()
            Servers.choose(activity, (ServerAddress.parse("comma.example.org") as ServerAddress.Good).address.server)
            Servers.reload()
            log.add("POST", "/v1/comma/groups/grp_01secret/assistant-chat?token=hunter2", 500, "internal", null, System.currentTimeMillis())
            val text = ServerDiagnostics.text(activity, log.recent())
            for (line in listOf("Server: comma.example.org (own)", "API: https://api.example.org", "SALIX: https://salix.example.org",
                "POST /v1/comma/groups/:id/assistant-chat 500 internal", activity.packageName)) assertTrue(text, line in text)
            assertFalse(text, "hunter2" in text || "grp_01secret" in text)

            val page = ConnectionErrorView(activity)
            activity.setContentView(page)
            page.findViewById<View>(R.id.connection_error_diagnostics).performClick()
            val copied = activity.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text.toString()
            assertTrue(copied, "Server: comma.example.org" in copied)
        }
    }
}
