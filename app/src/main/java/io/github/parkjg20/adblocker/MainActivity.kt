package io.github.parkjg20.adblocker

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.format.DateFormat
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import java.io.IOException
import java.util.Date
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private val refresh = object : Runnable {
        override fun run() {
            render()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        findViewById<Button>(R.id.toggle).setOnClickListener {
            if (AdVpnService.running) sendToService(AdVpnService.ACTION_STOP) else requestStart()
        }
        findViewById<Button>(R.id.update).setOnClickListener { updateList() }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
        }
    }

    override fun onResume() {
        super.onResume()
        handler.post(refresh)
    }

    override fun onPause() {
        handler.removeCallbacks(refresh)
        super.onPause()
    }

    /** The system shows its VPN consent dialog the first time. */
    private fun requestStart() {
        val consent = VpnService.prepare(this)
        if (consent != null) startActivityForResult(consent, REQUEST_VPN) else startVpn()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != REQUEST_VPN) return
        if (resultCode == RESULT_OK) startVpn()
        else Toast.makeText(this, R.string.consent_needed, Toast.LENGTH_LONG).show()
    }

    /**
     * With a Private DNS host name set, Android resolves names through that provider over
     * TLS instead of the VPN's DNS server. (The "automatic" mode falls back to plain DNS
     * and works.)
     */
    private fun privateDnsBypassesFilter(): Boolean {
        if (Build.VERSION.SDK_INT < 28) return false
        val manager = getSystemService(ConnectivityManager::class.java)
        return manager.getLinkProperties(manager.activeNetwork)?.privateDnsServerName != null
    }

    private fun startVpn() {
        val intent = Intent(this, AdVpnService::class.java)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
    }

    private fun sendToService(action: String) {
        startService(Intent(this, AdVpnService::class.java).setAction(action))
    }

    private fun updateList() {
        val button = findViewById<Button>(R.id.update)
        button.isEnabled = false
        button.setText(R.string.updating)
        thread(name = "blocklist-update") {
            val message = try {
                BlocklistStore.download(this)
                R.string.update_done
            } catch (e: IOException) {
                R.string.update_failed
            }
            runOnUiThread {
                if (message == R.string.update_done && AdVpnService.running) {
                    sendToService(AdVpnService.ACTION_RELOAD)
                }
                button.isEnabled = true
                button.setText(R.string.update_list)
                Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun render() {
        val running = AdVpnService.running
        findViewById<TextView>(R.id.warning).visibility =
            if (privateDnsBypassesFilter()) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.status).setText(if (running) R.string.status_on else R.string.status_off)
        findViewById<Button>(R.id.toggle).setText(if (running) R.string.stop else R.string.start)
        findViewById<TextView>(R.id.stats).text =
            getString(R.string.stats, Stats.blocked.get(), Stats.total.get())

        val file = BlocklistStore.file(this)
        findViewById<TextView>(R.id.list_info).text = when {
            !file.exists() -> getString(R.string.list_builtin)
            running && Stats.listSize > 0 -> getString(R.string.list_loaded, Stats.listSize, formatTime(file.lastModified()))
            else -> getString(R.string.list_saved, formatTime(file.lastModified()))
        }

        val recent = Stats.recentBlocked()
        findViewById<TextView>(R.id.recent).text =
            if (recent.isEmpty()) getString(R.string.recent_empty) else recent.joinToString("\n")
    }

    private fun formatTime(millis: Long): CharSequence = DateFormat.format("yyyy-MM-dd HH:mm", Date(millis))

    private companion object {
        const val REQUEST_VPN = 1
    }
}
