package io.github.parkjg20.adblocker

import android.content.Context
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** The downloaded hosts file in the app's private storage. */
object BlocklistStore {
    const val SOURCE_URL = "https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts"

    /** The real list has tens of thousands of hosts; fewer means an error page or a cut-off download. */
    private const val MIN_HOSTS = 1000

    fun file(context: Context) = File(context.filesDir, "hosts.txt")

    @Throws(IOException::class)
    fun load(context: Context): Blocklist {
        val file = file(context)
        if (!file.exists()) return Blocklist(emptySet())
        return file.useLines { Blocklist(Blocklist.parseHosts(it)) }
    }

    /**
     * Replaces the stored file only after a complete, plausible download. One download at a
     * time: the service and the screen can both ask for it.
     */
    @Synchronized
    @Throws(IOException::class)
    fun download(context: Context) {
        val connection = URL(SOURCE_URL).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 30_000
        try {
            if (connection.responseCode != 200) throw IOException("HTTP ${connection.responseCode}")
            val temp = File(context.filesDir, "hosts.txt.tmp")
            connection.inputStream.use { input -> temp.outputStream().use { input.copyTo(it) } }
            val hostCount = temp.useLines { Blocklist.parseHosts(it).size }
            if (hostCount < MIN_HOSTS) throw IOException("download has only $hostCount hosts")
            if (!temp.renameTo(file(context))) throw IOException("could not save the download")
        } finally {
            connection.disconnect()
        }
    }
}
