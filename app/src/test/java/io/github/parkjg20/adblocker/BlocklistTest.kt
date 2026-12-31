package io.github.parkjg20.adblocker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BlocklistTest {
    @Test
    fun parsesHostsFileLines() {
        val hosts = Blocklist.parseHosts(
            sequenceOf(
                "# comment",
                "",
                "127.0.0.1 localhost",
                "0.0.0.0 0.0.0.0",
                "0.0.0.0 Ads.Example.com",
                "127.0.0.1\ttracker.example.net # trailing comment",
                "bare.example.org",
                "::1 ip6-localhost",
                "192.168.0.1 router.example",
                "0.0.0.0 first.example alias.example",
                "0.0.0.0 dotted.example.",
                "<html>",
                "<p>Not.Found</p>",
                "nodot",
            )
        )
        assertEquals(
            setOf(
                "ads.example.com", "tracker.example.net", "bare.example.org",
                "first.example", "alias.example", "dotted.example",
            ),
            hosts,
        )
    }

    @Test
    fun builtInListLeavesCompanySitesAlone() {
        val list = Blocklist(emptySet())
        assertFalse(list.isBlocked("support.applovin.com"))
        assertFalse(list.isBlocked("apps.admob.com"))
    }

    @Test
    fun downloadedHostsMatchOnlyAsWritten() {
        val list = Blocklist(exact = setOf("ads.example.com"), suffix = emptySet())
        assertTrue(list.isBlocked("ads.example.com"))
        assertFalse(list.isBlocked("example.com"))
        assertFalse(list.isBlocked("sub.ads.example.com"))
    }

    @Test
    fun builtInDomainsAlsoMatchSubdomains() {
        val list = Blocklist(emptySet())
        assertTrue(list.isBlocked("doubleclick.net"))
        assertTrue(list.isBlocked("googleads.g.doubleclick.net"))
        assertTrue(list.isBlocked("pagead2.googlesyndication.com"))
        assertFalse(list.isBlocked("notdoubleclick.net"))
        assertFalse(list.isBlocked("www.google.com"))
        assertFalse(list.isBlocked("net"))
    }
}
