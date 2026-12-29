package com.appgate.blocker

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 100% local, zero-API DNS-filtering VPN service.
 * Only routes the virtual DNS server IP (10.111.222.2/32) through the TUN interface so
 * regular HTTP/HTTPS/video traffic stays direct with minimal battery impact.
 */
class WebsiteBlockerVpnService : VpnService() {

    private lateinit var store: BlockedAppsStore

    @Volatile
    private var blockedDomains: Set<String> = emptySet()

    private var vpnInterface: ParcelFileDescriptor? = null
    private val running = AtomicBoolean(false)
    private var readerThread: Thread? = null
    private val dnsExecutor = Executors.newFixedThreadPool(16)

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == BlockedAppsStore.KEY_BLOCKED_DOMAINS) {
            blockedDomains = store.getBlockedDomains()
        }
    }

    override fun onCreate() {
        super.onCreate()
        store = BlockedAppsStore(this)
        blockedDomains = store.getBlockedDomains()
        store.prefs.registerOnSharedPreferenceChangeListener(prefsListener)
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopVpn()
            stopSelf()
            return START_NOT_STICKY
        }

        startForegroundSafely()
        if (!running.get()) {
            startVpn()
        }
        return START_STICKY
    }

    override fun onRevoke() {
        store.isWebsiteBlockerEnabled = false
        stopVpn()
        super.onRevoke()
    }

    override fun onDestroy() {
        if (::store.isInitialized) {
            store.prefs.unregisterOnSharedPreferenceChangeListener(prefsListener)
        }
        stopVpn()
        dnsExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun startForegroundSafely() {
        val notification = buildNotification()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (_: Throwable) {
        }
    }

    private fun startVpn() {
        try {
            val builder = Builder()
                .setSession("AppGate DNS Blocker")
                .addAddress(VPN_ADDRESS, 32)
                .addDnsServer(VPN_DNS)
                .addRoute(VPN_DNS, 32)
                .setMtu(1500)

            try {
                builder.addDisallowedApplication(packageName)
            } catch (_: Exception) {
            }

            val pfd = builder.establish() ?: return
            vpnInterface = pfd
            running.set(true)

            readerThread = Thread({
                runPacketLoop(pfd)
            }, "AppGate-DNS-Reader").apply { start() }
        } catch (_: Throwable) {
            stopVpn()
        }
    }

    private fun stopVpn() {
        running.set(false)
        try {
            readerThread?.interrupt()
        } catch (_: Exception) {
        }
        readerThread = null
        try {
            vpnInterface?.close()
        } catch (_: Exception) {
        }
        vpnInterface = null
    }

    private fun runPacketLoop(pfd: ParcelFileDescriptor) {
        val input = FileInputStream(pfd.fileDescriptor)
        val output = FileOutputStream(pfd.fileDescriptor)
        val writeLock = Any()
        val buffer = ByteArray(32767)

        try {
            while (running.get() && !Thread.currentThread().isInterrupted) {
                val length = input.read(buffer)
                if (length <= 0) continue

                val packet = buffer.copyOf(length)
                handleIpPacket(packet) { responsePacket ->
                    synchronized(writeLock) {
                        try {
                            output.write(responsePacket)
                            output.flush()
                        } catch (_: Exception) {
                        }
                    }
                }
            }
        } catch (_: Exception) {
            // Expected when TUN descriptor is closed on stop
        }
    }

    private fun handleIpPacket(packet: ByteArray, writeResponse: (ByteArray) -> Unit) {
        if (packet.size < 28) return
        val version = (packet[0].toInt() shr 4) and 0x0F
        if (version != 4) return

        val ihl = (packet[0].toInt() and 0x0F) * 4
        if (ihl < 20 || packet.size < ihl + 8) return

        val protocol = packet[9].toInt() and 0xFF
        if (protocol != 17) return // UDP only

        val dstPort = readUInt16(packet, ihl + 2)
        if (dstPort != 53) return // DNS only

        val udpLength = readUInt16(packet, ihl + 4)
        val dnsOffset = ihl + 8
        val dnsLength = udpLength - 8
        if (dnsLength < 12 || dnsOffset + dnsLength > packet.size) return

        val dnsQuery = packet.copyOfRange(dnsOffset, dnsOffset + dnsLength)
        // Ignore DNS response packets (QR=1) to prevent loops
        if ((dnsQuery[2].toInt() and 0x80) != 0) return

        val queriedDomain = parseDnsQueryDomain(dnsQuery)

        if (queriedDomain != null && BlockedAppsStore.isDomainBlocked(queriedDomain, blockedDomains)) {
            val nxDomain = buildNxDomainResponse(dnsQuery)
            if (nxDomain != null) {
                val responsePacket = buildUdpIpResponse(packet, ihl, nxDomain)
                writeResponse(responsePacket)
            }
            return
        }

        // Allowed domain -> forward asynchronously to upstream DNS
        dnsExecutor.execute {
            val upstreamResponse = forwardDnsQuery(dnsQuery) ?: return@execute
            val responsePacket = buildUdpIpResponse(packet, ihl, upstreamResponse)
            writeResponse(responsePacket)
        }
    }

    private fun forwardDnsQuery(query: ByteArray): ByteArray? {
        for (dnsIp in UPSTREAM_DNS_SERVERS) {
            var socket: DatagramSocket? = null
            try {
                socket = DatagramSocket()
                protect(socket)
                socket.soTimeout = 2000

                val addr = InetAddress.getByName(dnsIp)
                val outPacket = DatagramPacket(query, query.size, addr, 53)
                socket.send(outPacket)

                val recvBuf = ByteArray(4096)
                val inPacket = DatagramPacket(recvBuf, recvBuf.size)
                socket.receive(inPacket)
                if (inPacket.length >= 12) {
                    return recvBuf.copyOf(inPacket.length)
                }
            } catch (_: Exception) {
                // Try fallback DNS server
            } finally {
                try {
                    socket?.close()
                } catch (_: Exception) {
                }
            }
        }
        return null
    }

    private fun parseDnsQueryDomain(dns: ByteArray): String? {
        if (dns.size < 13) return null
        val qdCount = readUInt16(dns, 4)
        if (qdCount < 1) return null

        val sb = StringBuilder()
        var idx = 12
        var guard = 0
        while (idx < dns.size && guard < 128) {
            val labelLen = dns[idx].toInt() and 0xFF
            if (labelLen == 0) break
            // Compression pointer not expected in first QNAME
            if ((labelLen and 0xC0) == 0xC0) return null
            idx++
            if (idx + labelLen > dns.size) return null
            if (sb.isNotEmpty()) sb.append('.')
            for (i in 0 until labelLen) {
                sb.append((dns[idx + i].toInt() and 0xFF).toChar())
            }
            idx += labelLen
            guard++
        }
        return sb.toString().takeIf { it.isNotEmpty() }
    }

    private fun buildNxDomainResponse(query: ByteArray): ByteArray? {
        if (query.size < 12) return null
        // Copy header + question section (skip any extra records if present)
        var idx = 12
        while (idx < query.size) {
            val len = query[idx].toInt() and 0xFF
            if (len == 0) {
                idx += 1
                break
            }
            if ((len and 0xC0) == 0xC0) {
                idx += 2
                break
            }
            idx += 1 + len
        }
        val questionEnd = idx + 4 // QTYPE (2) + QCLASS (2)
        if (questionEnd > query.size) return null

        val resp = query.copyOf(questionEnd)
        // Flags: QR=1 (response), RD copied, RA=1, RCODE=3 (NXDOMAIN)
        val rdBit = query[2].toInt() and 0x01
        resp[2] = (0x80 or rdBit).toByte()
        resp[3] = 0x83.toByte()
        // ANCOUNT = 0, NSCOUNT = 0, ARCOUNT = 0
        resp[6] = 0; resp[7] = 0
        resp[8] = 0; resp[9] = 0
        resp[10] = 0; resp[11] = 0
        return resp
    }

    private fun buildUdpIpResponse(req: ByteArray, reqIhl: Int, dnsPayload: ByteArray): ByteArray {
        val ipHeaderLen = 20
        val udpLen = 8 + dnsPayload.size
        val totalLen = ipHeaderLen + udpLen
        val resp = ByteArray(totalLen)
        val buf = ByteBuffer.wrap(resp)

        // IPv4 header
        buf.put(0x45.toByte()) // Version 4, IHL 5 (20 bytes)
        buf.put(0x00.toByte()) // DSCP/ECN
        buf.putShort(totalLen.toShort())
        buf.putShort(0.toShort()) // Identification
        buf.putShort(0x4000.toShort()) // Don't Fragment
        buf.put(64.toByte()) // TTL
        buf.put(17.toByte()) // Protocol UDP
        buf.putShort(0.toShort()) // Header checksum placeholder

        // Swap src and dst IPv4 addresses
        buf.put(req, 16, 4) // new src = old dst
        buf.put(req, 12, 4) // new dst = old src

        // IPv4 header checksum
        val ipChecksum = computeIpChecksum(resp, ipHeaderLen)
        resp[10] = ((ipChecksum shr 8) and 0xFF).toByte()
        resp[11] = (ipChecksum and 0xFF).toByte()

        // UDP header (swap src/dst ports)
        val oldSrcPort = readUInt16(req, reqIhl)
        val oldDstPort = readUInt16(req, reqIhl + 2)
        buf.putShort(oldDstPort.toShort())
        buf.putShort(oldSrcPort.toShort())
        buf.putShort(udpLen.toShort())
        buf.putShort(0.toShort()) // UDP checksum placeholder

        // DNS payload
        buf.put(dnsPayload)

        // Compute IPv4 UDP checksum with pseudo-header (RFC 768)
        val udpChecksum = computeUdpChecksum(resp, ipHeaderLen, udpLen)
        resp[ipHeaderLen + 6] = ((udpChecksum shr 8) and 0xFF).toByte()
        resp[ipHeaderLen + 7] = (udpChecksum and 0xFF).toByte()
        return resp
    }

    private fun computeUdpChecksum(packet: ByteArray, ipHeaderLen: Int, udpLen: Int): Int {
        var sum = 0
        // Pseudo-header: src IP (4) + dst IP (4) + zero + protocol (17) + UDP length (2)
        for (i in 12 until 20 step 2) {
            sum += ((packet[i].toInt() and 0xFF) shl 8) or (packet[i + 1].toInt() and 0xFF)
        }
        sum += 17 // Protocol UDP
        sum += udpLen

        // UDP header + payload
        var i = 0
        while (i < udpLen) {
            val hi = packet[ipHeaderLen + i].toInt() and 0xFF
            val lo = if (i + 1 < udpLen) packet[ipHeaderLen + i + 1].toInt() and 0xFF else 0
            sum += (hi shl 8) or lo
            i += 2
        }

        while ((sum shr 16) != 0) {
            sum = (sum and 0xFFFF) + (sum shr 16)
        }
        val result = sum.inv() and 0xFFFF
        return if (result == 0) 0xFFFF else result
    }

    private fun computeIpChecksum(header: ByteArray, length: Int): Int {
        var sum = 0
        var i = 0
        while (i < length) {
            if (i == 10) {
                i += 2
                continue
            }
            val word = ((header[i].toInt() and 0xFF) shl 8) or (header[i + 1].toInt() and 0xFF)
            sum += word
            i += 2
        }
        while ((sum shr 16) != 0) {
            sum = (sum and 0xFFFF) + (sum shr 16)
        }
        return sum.inv() and 0xFFFF
    }

    private fun readUInt16(data: ByteArray, offset: Int): Int {
        return ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Website Blocker (Local DNS)",
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                description = "Blocks distracting websites locally without sending data to a VPN server."
                setShowBadge(false)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, WebsiteBlockerActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            this,
            1,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_shield_block)
            .setContentTitle("Website Blocker Active")
            .setContentText("Blocking ${blockedDomains.size} domains locally")
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setContentIntent(pi)
            .build()
    }

    companion object {
        private const val VPN_ADDRESS = "10.111.222.1"
        private const val VPN_DNS = "10.111.222.2"
        private val UPSTREAM_DNS_SERVERS = listOf("1.1.1.1", "8.8.8.8")
        private const val CHANNEL_ID = "appgate_dns_vpn"
        private const val NOTIFICATION_ID = 1002
        const val ACTION_STOP = "com.appgate.blocker.ACTION_STOP_VPN"

        fun start(context: Context) {
            try {
                val intent = Intent(context, WebsiteBlockerVpnService::class.java)
                ContextCompat.startForegroundService(context, intent)
            } catch (_: Throwable) {
            }
        }

        fun stop(context: Context) {
            try {
                val intent = Intent(context, WebsiteBlockerVpnService::class.java).apply {
                    action = ACTION_STOP
                }
                context.startService(intent)
            } catch (_: Throwable) {
            }
        }
    }
}
