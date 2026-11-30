package com.example.vpnshare

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.Base64
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.concurrent.Executors

class ProxyService : Service() {
    companion object { @Volatile var running = false }

    private var server: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool()

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        val b = if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel("share", "VPN Share", NotificationManager.IMPORTANCE_LOW))
            Notification.Builder(this, "share")
        } else Notification.Builder(this)
        startForeground(1, b.setContentTitle("VPN Share is running").setSmallIcon(android.R.drawable.ic_dialog_info).build())
        if (server == null) {
            val p = getSharedPreferences("cfg", 0)
            val port = p.getInt("port", 8080)
            val pass = p.getString("pass", "") ?: ""
            try { server = ServerSocket(port) } catch (e: Exception) { stopSelf(); return START_NOT_STICKY }
            running = true
            Thread {
                while (true) {
                    val c = try { server!!.accept() } catch (e: Exception) { break }
                    pool.execute { try { handle(c, "vpn", pass) } catch (e: Exception) { try { c.close() } catch (_: Exception) {} } }
                }
            }.start()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        try { server?.close() } catch (_: Exception) {}
        server = null
        pool.shutdownNow()
        super.onDestroy()
    }

    private fun handle(c: Socket, user: String, pass: String) {
        c.soTimeout = 30000
        val inp = BufferedInputStream(c.getInputStream())
        inp.mark(1); val first = inp.read(); inp.reset()
        if (first == 5) socks(c, inp, user, pass) else http(c, inp, user, pass)
        c.close()
    }

    private fun socks(c: Socket, inp: InputStream, user: String, pass: String) {
        val d = DataInputStream(inp); val out = c.getOutputStream()
        d.readUnsignedByte()
        val methods = ByteArray(d.readUnsignedByte()); d.readFully(methods)
        if (!methods.contains(2.toByte())) { out.write(byteArrayOf(5, -1)); return }
        out.write(byteArrayOf(5, 2))
        d.readUnsignedByte()
        val u = ByteArray(d.readUnsignedByte()); d.readFully(u)
        val pw = ByteArray(d.readUnsignedByte()); d.readFully(pw)
        if (String(u) != user || String(pw) != pass) { out.write(byteArrayOf(1, 1)); return }
        out.write(byteArrayOf(1, 0))
        d.readUnsignedByte()
        val cmd = d.readUnsignedByte(); d.readUnsignedByte()
        val host = when (d.readUnsignedByte()) {
            1 -> InetAddress.getByAddress(ByteArray(4).also { d.readFully(it) }).hostAddress
            3 -> String(ByteArray(d.readUnsignedByte()).also { d.readFully(it) })
            4 -> InetAddress.getByAddress(ByteArray(16).also { d.readFully(it) }).hostAddress
            else -> return
        }
        val port = d.readUnsignedShort()
        if (cmd != 1) { out.write(byteArrayOf(5, 7, 0, 1, 0, 0, 0, 0, 0, 0)); return }
        val r = try { Socket().also { it.connect(InetSocketAddress(host, port), 10000) } }
        catch (e: Exception) { out.write(byteArrayOf(5, 5, 0, 1, 0, 0, 0, 0, 0, 0)); return }
        out.write(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, 0, 0))
        relay(c, inp, r)
    }

    private fun line(i: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = i.read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == 10) return sb.toString().trimEnd('\r')
            sb.append(b.toChar())
        }
    }

    private fun http(c: Socket, inp: InputStream, user: String, pass: String) {
        val out = c.getOutputStream()
        val first = line(inp) ?: return
        val headers = mutableListOf<String>()
        while (true) { val l = line(inp) ?: return; if (l.isEmpty()) break; headers += l }
        val auth = headers.firstOrNull { it.startsWith("Proxy-Authorization:", true) }?.substringAfter(":")?.trim()
        val expected = "Basic " + Base64.encodeToString("$user:$pass".toByteArray(), Base64.NO_WRAP)
        if (auth != expected) {
            out.write("HTTP/1.1 407 Proxy Authentication Required\r\nProxy-Authenticate: Basic realm=\"vpnshare\"\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            return
        }
        val parts = first.split(" ")
        if (parts.size < 3) return
        if (parts[0].equals("CONNECT", true)) {
            val host = parts[1].substringBeforeLast(":"); val port = parts[1].substringAfterLast(":").toIntOrNull() ?: 443
            val r = try { Socket().also { it.connect(InetSocketAddress(host, port), 10000) } }
            catch (e: Exception) { out.write("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\n\r\n".toByteArray()); return }
            out.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
            relay(c, inp, r)
        } else {
            val url = URI(parts[1])
            val port = if (url.port < 0) 80 else url.port
            val path = (url.rawPath?.ifEmpty { "/" } ?: "/") + (url.rawQuery?.let { "?$it" } ?: "")
            val r = try { Socket().also { it.connect(InetSocketAddress(url.host, port), 10000) } }
            catch (e: Exception) { out.write("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\n\r\n".toByteArray()); return }
            val sb = StringBuilder("${parts[0]} $path ${parts[2]}\r\n")
            headers.filter { !it.startsWith("Proxy-", true) && !it.startsWith("Connection:", true) }.forEach { sb.append(it).append("\r\n") }
            sb.append("Connection: close\r\n\r\n")
            r.getOutputStream().write(sb.toString().toByteArray())
            relay(c, inp, r)
        }
    }

    private fun relay(c: Socket, cin: InputStream, r: Socket) {
        c.soTimeout = 0
        pool.execute { copy(r.getInputStream(), c.getOutputStream()); try { c.close() } catch (_: Exception) {}; try { r.close() } catch (_: Exception) {} }
        copy(cin, r.getOutputStream())
        try { r.close() } catch (_: Exception) {}
        try { c.close() } catch (_: Exception) {}
    }

    private fun copy(i: InputStream, o: OutputStream) {
        try {
            val b = ByteArray(16384)
            while (true) { val n = i.read(b); if (n < 0) break; o.write(b, 0, n); o.flush() }
        } catch (_: Exception) {}
    }
}
