package io.github.parkjg20.adblocker

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import android.util.Log
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ExecutorService
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * A local VPN that receives only the device's DNS queries. Queries for blocked names are
 * answered here; the rest are relayed to the DNS servers of the network in use. No other
 * traffic passes through it.
 */
class AdVpnService : VpnService() {
    @Volatile private var tun: ParcelFileDescriptor? = null
    @Volatile private var blocklist = Blocklist(emptySet())
    @Volatile private var upstream: List<InetAddress> = emptyList()
    private val dnsByNetwork = LinkedHashMap<Network, List<InetAddress>>()
    private val blocklistLock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * Tracks the DNS servers of the real networks (Wi-Fi, mobile). The default request
     * leaves VPNs out, so this VPN's own fake server never shows up here.
     */
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        // Android 7 does not follow onAvailable with onLinkPropertiesChanged, so ask once here.
        override fun onAvailable(network: Network) {
            val properties = getSystemService(ConnectivityManager::class.java).getLinkProperties(network)
            if (properties != null) setDns(network, properties.dnsServers)
        }

        override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) =
            setDns(network, properties.dnsServers)

        override fun onLost(network: Network) = setDns(network, null)
    }

    private fun setDns(network: Network, servers: List<InetAddress>?) {
        synchronized(dnsByNetwork) {
            if (servers == null) dnsByNetwork.remove(network) else dnsByNetwork[network] = servers
            upstream = dnsByNetwork.values.flatten()
        }
        Log.i(TAG, "upstream DNS: $upstream")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopVpn()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RELOAD -> reloadBlocklist()
            else -> startVpn()
        }
        return START_STICKY
    }

    override fun onRevoke() {
        stopVpn()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopVpn()
        super.onDestroy()
    }

    @Synchronized
    private fun startVpn() {
        if (tun != null) return
        showNotification()
        val builder = Builder()
            .setSession(getString(R.string.app_name))
            .setMtu(MTU)
            .addAddress(VPN_ADDRESS, 32)
            .addDnsServer(DNS_ADDRESS)
            // Route only the fake DNS server, so nothing but DNS enters the VPN.
            .addRoute(DNS_ADDRESS, 32)
            // The system blocks an address family the VPN has no address for; IPv6 must stay open.
            .allowFamily(OsConstants.AF_INET)
            .allowFamily(OsConstants.AF_INET6)
        // A VPN counts as metered by default, which would make apps hold back on Wi-Fi.
        if (Build.VERSION.SDK_INT >= 29) builder.setMetered(false)
        val pfd = try {
            builder.establish() // null when VPN permission was withdrawn
        } catch (e: IllegalStateException) {
            Log.w(TAG, "could not create the VPN interface", e)
            null
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "could not create the VPN interface", e)
            null
        } catch (e: SecurityException) {
            Log.w(TAG, "could not create the VPN interface", e)
            null
        }
        if (pfd == null) {
            stopSelf()
            return
        }
        tun = pfd
        running = true
        getSystemService(ConnectivityManager::class.java)
            .registerNetworkCallback(NetworkRequest.Builder().build(), networkCallback)
        reloadBlocklist()
        thread(name = "dns-filter") { runLoop(pfd) }
    }

    @Synchronized
    private fun stopVpn() {
        if (tun == null) return
        tun = null // the loop sees this, then closes the interface
        running = false
        getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(networkCallback)
        synchronized(dnsByNetwork) { dnsByNetwork.clear() }
        upstream = emptyList()
    }

    private fun runLoop(pfd: ParcelFileDescriptor) {
        val input = FileInputStream(pfd.fileDescriptor)
        val output = FileOutputStream(pfd.fileDescriptor)
        // When the network is down, the oldest waiting queries are dropped instead of piling up.
        val pool = ThreadPoolExecutor(
            FORWARD_THREADS, FORWARD_THREADS, 0, TimeUnit.MILLISECONDS,
            ArrayBlockingQueue(QUEUE_LIMIT), ThreadPoolExecutor.DiscardOldestPolicy(),
        )
        val buffer = ByteArray(MTU)
        val pollFd = StructPollfd().apply {
            fd = pfd.fileDescriptor
            events = OsConstants.POLLIN.toShort()
        }
        try {
            while (tun === pfd) {
                // Wake up regularly to notice that the VPN was stopped.
                if (Os.poll(arrayOf(pollFd), POLL_MS) <= 0) continue
                val length = input.read(buffer)
                if (length <= 0) continue
                val query = DnsPacket.parseUdpQuery(buffer, length) ?: continue
                handle(query, output, pool)
            }
        } catch (e: IOException) {
            Log.w(TAG, "filter loop stopped", e)
        } catch (e: ErrnoException) {
            Log.w(TAG, "filter loop stopped", e)
        } finally {
            pool.shutdownNow()
            pfd.close()
            // If the loop failed on its own, do not keep showing "on". Decided on the main
            // thread, where start requests arrive, so a VPN started meanwhile is left alone.
            mainHandler.post {
                if (tun === pfd) {
                    stopVpn()
                    stopSelf()
                }
            }
        }
    }

    private fun handle(query: DnsPacket.Query, output: FileOutputStream, pool: ExecutorService) {
        // Anything but a standard one-question query is dropped, not relayed.
        val question = DnsPacket.parseQuestion(query.dns) ?: return
        Stats.total.incrementAndGet()
        if (blocklist.isBlocked(question.name)) {
            Stats.addBlocked(question.name)
            write(output, DnsPacket.wrapResponse(query, DnsPacket.blockedResponse(query.dns, question)))
        } else {
            pool.execute { forward(query, output) }
        }
    }

    private fun forward(query: DnsPacket.Query, output: FileOutputStream) {
        for (server in upstream) {
            try {
                DatagramSocket().use { socket ->
                    // Send outside the VPN, or the query could loop back here.
                    if (!protect(socket)) return
                    socket.soTimeout = UPSTREAM_TIMEOUT_MS
                    socket.connect(server, 53) // replies from any other address are not delivered
                    socket.send(DatagramPacket(query.dns, query.dns.size))
                    val reply = DatagramPacket(ByteArray(MAX_DNS), MAX_DNS)
                    socket.receive(reply)
                    val sameTransaction = reply.length >= 2 &&
                        reply.data[0] == query.dns[0] && reply.data[1] == query.dns[1]
                    if (sameTransaction) {
                        write(output, DnsPacket.wrapResponse(query, reply.data.copyOf(reply.length)))
                        return
                    }
                }
            } catch (e: IOException) {
                // try the next server
            }
        }
    }

    private fun write(output: FileOutputStream, packet: ByteArray) {
        try {
            synchronized(output) { output.write(packet) }
        } catch (e: IOException) {
            Log.w(TAG, "dropped a response", e)
        }
    }

    /** Loads the stored list, downloading it first when there is none yet. */
    private fun reloadBlocklist() {
        thread(name = "blocklist") {
            // One load at a time, so a slow earlier load cannot overwrite a newer list.
            synchronized(blocklistLock) {
                try {
                    if (!BlocklistStore.file(this).exists()) BlocklistStore.download(this)
                    blocklist = BlocklistStore.load(this)
                    Stats.listSize = blocklist.size
                } catch (e: IOException) {
                    Log.w(TAG, "blocklist not loaded; keeping the current list", e)
                }
            }
        }
    }

    private fun showNotification() {
        val manager = getSystemService(NotificationManager::class.java)
        val notification = if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW)
            )
            Notification.Builder(this, CHANNEL)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
            .setSmallIcon(R.drawable.ic_shield)
            .setContentTitle(getString(R.string.notification_title))
            .setContentIntent(
                PendingIntent.getActivity(
                    this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
                )
            )
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        const val ACTION_STOP = "io.github.parkjg20.adblocker.STOP"
        const val ACTION_RELOAD = "io.github.parkjg20.adblocker.RELOAD"

        @Volatile var running = false
            private set

        private const val TAG = "AdVpnService"
        private const val CHANNEL = "vpn"
        private const val NOTIFICATION_ID = 1
        private const val VPN_ADDRESS = "10.111.222.1"
        private const val DNS_ADDRESS = "10.111.222.2"
        private const val MAX_DNS = 4096
        private const val MTU = MAX_DNS + 28 // room for the largest reply plus IPv4 and UDP headers
        private const val FORWARD_THREADS = 8
        private const val QUEUE_LIMIT = 64
        private const val POLL_MS = 500
        private const val UPSTREAM_TIMEOUT_MS = 3000
    }
}
