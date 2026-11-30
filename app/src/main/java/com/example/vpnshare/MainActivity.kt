package com.example.vpnshare

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.net.Inet4Address
import java.net.NetworkInterface

object Hotspot {
    var res: WifiManager.LocalOnlyHotspotReservation? = null
    var ssid = ""
    var pass = ""
    var error = ""
}

class MainActivity : Activity() {
    private lateinit var info: TextView
    private lateinit var toggle: Button
    private lateinit var hotBtn: Button
    private val h = Handler(Looper.getMainLooper())

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)
        val p = getSharedPreferences("cfg", 0)
        if (!p.contains("pass")) p.edit().putString("pass", randomPass()).apply()

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 48, 48, 48) }
        info = TextView(this).apply { textSize = 16f }
        hotBtn = Button(this)
        toggle = Button(this)
        val newPass = Button(this).apply { text = "New password" }
        root.addView(info); root.addView(hotBtn); root.addView(toggle); root.addView(newPass)
        setContentView(ScrollView(this).apply { addView(root) })

        hotBtn.setOnClickListener {
            if (Hotspot.res != null) {
                Hotspot.res?.close(); Hotspot.res = null
                refresh()
            } else startHotspot()
        }
        toggle.setOnClickListener {
            val i = Intent(this, ProxyService::class.java)
            if (ProxyService.running) stopService(i)
            else if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
            h.postDelayed({ refresh() }, 500)
        }
        newPass.setOnClickListener {
            p.edit().putString("pass", randomPass()).apply()
            if (ProxyService.running) {
                stopService(Intent(this, ProxyService::class.java))
                h.postDelayed({
                    val i = Intent(this, ProxyService::class.java)
                    if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
                    refresh()
                }, 600)
            }
            refresh()
        }
    }

    override fun onResume() { super.onResume(); refresh() }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        if (code == 2 && results.isNotEmpty() && results[0] == PackageManager.PERMISSION_GRANTED) startHotspot()
    }

    private fun startHotspot() {
        val perm = if (Build.VERSION.SDK_INT >= 33) "android.permission.NEARBY_WIFI_DEVICES"
        else android.Manifest.permission.ACCESS_FINE_LOCATION
        if (checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(perm), 2); return
        }
        Hotspot.error = ""
        val wm = applicationContext.getSystemService(WIFI_SERVICE) as WifiManager
        try {
            wm.startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
                override fun onStarted(r: WifiManager.LocalOnlyHotspotReservation) {
                    Hotspot.res = r
                    if (Build.VERSION.SDK_INT >= 30) {
                        val c = r.softApConfiguration
                        Hotspot.ssid = c.ssid ?: ""; Hotspot.pass = c.passphrase ?: ""
                    } else {
                        @Suppress("DEPRECATION")
                        val c = r.wifiConfiguration
                        Hotspot.ssid = c?.SSID ?: ""; Hotspot.pass = c?.preSharedKey ?: ""
                    }
                    h.postDelayed({ refresh() }, 1500)
                }
                override fun onStopped() { Hotspot.res = null; refresh() }
                override fun onFailed(reason: Int) {
                    Hotspot.error = "Hotspot failed (code $reason). Turn Location ON and try again."
                    refresh()
                }
            }, h)
        } catch (e: Exception) {
            Hotspot.error = "Hotspot error: ${e.message}"; refresh()
        }
    }

    private fun randomPass(): String {
        val c = "abcdefghjkmnpqrstuvwxyz23456789"
        return (1..8).map { c.random() }.joinToString("")
    }

    private fun refresh() {
        val p = getSharedPreferences("cfg", 0)
        val port = p.getInt("port", 8080)
        val ips = try {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { ni -> ni.inetAddresses.toList().filter { it is Inet4Address }.map { "${ni.name}: ${it.hostAddress}" } }
        } catch (e: Exception) { emptyList() }
        hotBtn.text = if (Hotspot.res != null) "Stop Wi-Fi hotspot" else "Start Wi-Fi hotspot"
        toggle.text = if (ProxyService.running) "Stop sharing" else "Start sharing"
        val hot = if (Hotspot.res != null) "Hotspot ON\nName: ${Hotspot.ssid}\nPassword: ${Hotspot.pass}\n\n"
        else if (Hotspot.error.isNotEmpty()) "${Hotspot.error}\n\n" else ""
        info.text = hot + "Proxy: ${if (ProxyService.running) "RUNNING" else "stopped"}\n" +
            "Port: $port (HTTP + SOCKS5)\nUser: vpn\nPassword: ${p.getString("pass", "")}\n\n" +
            "Phone addresses (use the hotspot one, usually 192.168.x.x):\n" + ips.joinToString("\n")
    }
}
