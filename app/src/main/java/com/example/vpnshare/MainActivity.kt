package com.example.vpnshare

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.net.Inet4Address
import java.net.NetworkInterface

class MainActivity : Activity() {
    private lateinit var info: TextView
    private lateinit var toggle: Button

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)
        val p = getSharedPreferences("cfg", 0)
        if (!p.contains("pass")) p.edit().putString("pass", randomPass()).apply()

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 48, 48, 48) }
        info = TextView(this).apply { textSize = 16f }
        toggle = Button(this)
        val newPass = Button(this).apply { text = "New password" }
        root.addView(info); root.addView(toggle); root.addView(newPass)
        setContentView(root)

        toggle.setOnClickListener {
            val i = Intent(this, ProxyService::class.java)
            if (ProxyService.running) stopService(i)
            else if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
            Handler(Looper.getMainLooper()).postDelayed({ refresh() }, 500)
        }
        newPass.setOnClickListener {
            p.edit().putString("pass", randomPass()).apply()
            if (ProxyService.running) { // restart so the new password applies
                stopService(Intent(this, ProxyService::class.java))
                Handler(Looper.getMainLooper()).postDelayed({
                    val i = Intent(this, ProxyService::class.java)
                    if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
                    refresh()
                }, 600)
            }
            refresh()
        }
    }

    override fun onResume() { super.onResume(); refresh() }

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
        toggle.text = if (ProxyService.running) "Stop sharing" else "Start sharing"
        info.text = "Status: ${if (ProxyService.running) "RUNNING" else "stopped"}\n\n" +
            "Port: $port (HTTP + SOCKS5)\nUser: vpn\nPassword: ${p.getString("pass", "")}\n\n" +
            "Phone addresses (use the hotspot one, usually 192.168.x.x):\n" + ips.joinToString("\n") +
            "\n\nSteps: connect your VPN, turn on the hotspot, start sharing, then set this as the proxy on the other device."
    }
}
