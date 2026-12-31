package io.github.parkjg20.adblocker

/**
 * [exact] holds host names from a downloaded hosts file and matches them as written.
 * [suffix] holds ad-only domains and also matches every subdomain.
 */
class Blocklist(
    private val exact: Set<String>,
    private val suffix: Set<String> = BUILT_IN,
) {
    val size: Int get() = exact.size + suffix.size

    fun isBlocked(name: String): Boolean {
        if (name in exact) return true
        var rest = name
        while (true) {
            if (rest in suffix) return true
            val dot = rest.indexOf('.')
            if (dot < 0) return false
            rest = rest.substring(dot + 1)
        }
    }

    companion object {
        /**
         * Works before the first download. Only domains that serve nothing but ads: a company
         * domain such as applovin.com also hosts its support and account pages.
         */
        val BUILT_IN = setOf(
            "doubleclick.net",
            "googlesyndication.com",
            "googleadservices.com",
            "googletagservices.com",
            "adservice.google.com",
            "2mdn.net",
            "unityads.unity3d.com",
            "an.facebook.com",
            "moatads.com",
        )

        private val LOCAL_NAMES = setOf(
            "localhost", "localhost.localdomain", "local", "broadcasthost", "0.0.0.0",
            "ip6-localhost", "ip6-loopback", "ip6-localnet", "ip6-mcastprefix",
            "ip6-allnodes", "ip6-allrouters", "ip6-allhosts",
        )

        /**
         * Reads `0.0.0.0 host [alias...]` / `127.0.0.1 host [alias...]` lines and bare host
         * names; `#` starts a comment.
         */
        fun parseHosts(lines: Sequence<String>): Set<String> {
            val hosts = HashSet<String>()
            for (line in lines) {
                val tokens = line.substringBefore('#').trim().split(' ', '\t').filter { it.isNotEmpty() }
                val names = when {
                    tokens.size == 1 -> tokens
                    tokens.size >= 2 && (tokens[0] == "0.0.0.0" || tokens[0] == "127.0.0.1") -> tokens.drop(1)
                    else -> continue
                }
                for (name in names) {
                    val host = name.lowercase().removeSuffix(".")
                    if (isHostName(host) && host !in LOCAL_NAMES) hosts.add(host)
                }
            }
            return hosts
        }

        /** Keeps the words of an HTML error page from counting as hosts. */
        private fun isHostName(text: String) =
            '.' in text && text.all { it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '.' || it == '_' }
    }
}
