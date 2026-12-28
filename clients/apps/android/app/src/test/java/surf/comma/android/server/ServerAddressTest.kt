package surf.comma.android.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import surf.comma.android.server.ServerAddress.Bad
import surf.comma.android.server.ServerAddress.Good
import surf.comma.android.server.ServerAddress.Problem

class ServerAddressTest {
    private fun good(text: String) = (ServerAddress.parse(text) as Good).address
    private fun bad(text: String) = (ServerAddress.parse(text) as Bad).problem

    @Test fun everyWayToWriteTheServerFindsTheSameParts() {
        val expected = ServerAddress("https://comma.example.org", "https://api.example.org", "https://admin.example.org", "https://salix.example.org")
        for (text in listOf("https://comma.example.org", " comma.example.org/ ", "COMMA.Example.org", "https://comma.example.org:443/#/chat?x=1",
            "example.org", "api.example.org", "https://admin.example.org/health", "salix.example.org")) assertEquals(text, expected, good(text))
    }

    /** A domain that is itself under a domain shared with strangers keeps the person's own label. */
    @Test fun aNameUnderASharedDomainStaysOnTheOwnersLabel() {
        for (text in listOf("comma.me.dpdns.org", "https://comma.me.dpdns.org", "https://comma.me.dpdns.org/", "COMMA.ME.DPDNS.ORG",
            "https://comma.me.dpdns.org/chat/1")) {
            val address = good(text)
            assertEquals(text, "https://comma.me.dpdns.org", address.web)
            assertEquals(text, "https://api.me.dpdns.org", address.api)
            assertEquals(text, "https://admin.me.dpdns.org", address.admin)
            assertEquals(text, "https://salix.me.dpdns.org", address.salix)
        }
    }

    @Test fun aWebAppNamedAppKeepsItsName() {
        assertEquals("https://app.team.example.org", good("app.team.example.org").web)
        assertEquals("https://api.team.example.org", good("app.team.example.org").api)
    }

    @Test fun aDomainThatStartsLikeAPartIsStillADomain() = assertEquals("https://api.comma.org", good("comma.org").api)

    @Test fun whatCannotBeAServerSaysWhy() {
        assertEquals(Problem.EMPTY, bad("  "))
        assertEquals(Problem.NOT_HTTPS, bad("http://comma.example.org"))
        assertEquals(Problem.PORT, bad("comma.example.org:8443"))
        assertEquals(Problem.NO_DOMAIN, bad("192.168.1.4"))
        assertEquals(Problem.NO_DOMAIN, bad("localhost"))
        for (text in listOf("https://me@comma.example.org", "ftp://example.org", "not a url", "ex_ample.org", "-a.example.org")) assertEquals(text, Problem.INVALID, bad(text))
    }

    @Test fun theBuildsOwnServerIsKnownByAnyOfItsNames() {
        val web = Servers.builtIn.web ?: return
        assertTrue(ServerAddress.isBuiltIn(web))
        assertTrue(ServerAddress.isBuiltIn(Servers.builtIn.api.takeIf { java.net.URI(it).host.endsWith(java.net.URI(web).host.substringAfter('.')) } ?: web))
        assertFalse(ServerAddress.isBuiltIn("comma.example.org"))
    }
}
