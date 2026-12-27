package com.voxyn.mesh

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import com.voxyn.utils.SimpleJson
import com.voxyn.utils.VoxynLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Clean-room local-network offline mesh transport backed by Android [NsdManager]
 * (`_voxyn._tcp.`) and AES-256-GCM encrypted [MeshPacket] TCP framing.
 *
 * Designed for device-to-device offline relays on a local hotspot/Wi-Fi LAN with
 * zero cloud dependency and no GPL/AGPL code.
 */
class LanNsdMeshTransport(
    private val context: Context,
    private val localPeerId: String,
    private val localDisplayName: String,
    sharedPassphrase: String = DEFAULT_ROOM_KEY,
    private val onPacketReceived: ((MeshPacket) -> Unit)? = null
) : OfflineMeshTransport {

    private data class Endpoint(
        val peer: MeshPeer,
        val host: InetAddress,
        val port: Int
    )

    private val keySpec: SecretKeySpec = deriveAesKey(sharedPassphrase)
    private val peers = ConcurrentHashMap<String, Endpoint>()
    private val secureRandom = SecureRandom()

    private var nsdManager: NsdManager? = null
    private var serverSocket: ServerSocket? = null
    private var listenerThread: Thread? = null
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    @Volatile private var running = false

    fun start() {
        if (running) return
        running = true
        runCatching {
            val server = ServerSocket(0)
            serverSocket = server
            val port = server.localPort
            listenerThread = Thread { acceptLoop(server) }.apply {
                isDaemon = true
                start()
            }

            val mgr = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return@runCatching
            nsdManager = mgr

            val serviceInfo = NsdServiceInfo().apply {
                serviceName = "voxyn-$localPeerId"
                serviceType = SERVICE_TYPE
                setPort(port)
            }
            val regListener = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(info: NsdServiceInfo) {
                    VoxynLogger.i("Mesh service registered: ${info.serviceName} on port $port", TAG)
                }
                override fun onRegistrationFailed(info: NsdServiceInfo, err: Int) {
                    VoxynLogger.w("Mesh NSD registration failed ($err)", TAG)
                }
                override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
                override fun onUnregistrationFailed(info: NsdServiceInfo, err: Int) = Unit
            }
            registrationListener = regListener
            mgr.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, regListener)

            val discListener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) = Unit
                override fun onServiceFound(service: NsdServiceInfo) {
                    if (service.serviceName == "voxyn-$localPeerId") return
                    @Suppress("DEPRECATION")
                    mgr.resolveService(service, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(info: NsdServiceInfo, err: Int) = Unit
                        override fun onServiceResolved(resolved: NsdServiceInfo) {
                            val host = resolved.host ?: return
                            val peerId = resolved.serviceName.removePrefix("voxyn-")
                            peers[peerId] = Endpoint(
                                peer = MeshPeer(peerId = peerId, displayName = resolved.serviceName, rssiDbm = 0),
                                host = host,
                                port = resolved.port
                            )
                        }
                    })
                }
                override fun onServiceLost(service: NsdServiceInfo) {
                    peers.remove(service.serviceName.removePrefix("voxyn-"))
                }
                override fun onDiscoveryStopped(serviceType: String) = Unit
                override fun onStartDiscoveryFailed(serviceType: String, err: Int) {
                    VoxynLogger.w("Mesh discovery start failed ($err)", TAG)
                }
                override fun onStopDiscoveryFailed(serviceType: String, err: Int) = Unit
            }
            discoveryListener = discListener
            mgr.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discListener)
        }.onFailure {
            VoxynLogger.w("Mesh transport start unavailable: ${it.message}", TAG)
        }
    }

    fun stop() {
        running = false
        val mgr = nsdManager
        discoveryListener?.let { runCatching { mgr?.stopServiceDiscovery(it) } }
        registrationListener?.let { runCatching { mgr?.unregisterService(it) } }
        discoveryListener = null
        registrationListener = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        listenerThread = null
        peers.clear()
    }

    override fun discoverPeers(): List<MeshPeer> =
        peers.values.map { it.peer }.sortedBy { it.displayName }

    override suspend fun sendEncrypted(peerId: String, packet: MeshPacket): Boolean = withContext(Dispatchers.IO) {
        val target = peers[peerId] ?: return@withContext false
        val envelope = encryptEnvelope(packet)
        runCatching {
            Socket(target.host, target.port).use { socket ->
                socket.soTimeout = 3_000
                OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8).use { writer ->
                    writer.write(envelope)
                    writer.write("\n")
                    writer.flush()
                }
            }
            true
        }.getOrDefault(false)
    }

    private fun acceptLoop(server: ServerSocket) {
        while (running && !server.isClosed) {
            runCatching {
                val client = server.accept()
                client.use { sock ->
                    sock.soTimeout = 3_000
                    val line = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8)).readLine()
                    val decoded = line?.let(::decryptEnvelope)
                    if (decoded != null) {
                        onPacketReceived?.invoke(decoded)
                    }
                }
            }
        }
    }

    internal fun encryptEnvelope(packet: MeshPacket): String {
        val plainJson = SimpleJson.stringify(
            mapOf(
                "senderId" to packet.senderId,
                "payloadUtf8" to packet.payloadUtf8,
                "timestampMs" to packet.timestampMs
            )
        )
        val iv = ByteArray(GCM_IV_BYTES).also { secureRandom.nextBytes(it) }
        val cipher = Cipher.getInstance(CIPHER_TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, iv))
        val encrypted = cipher.doFinal(plainJson.toByteArray(Charsets.UTF_8))
        return SimpleJson.stringify(
            mapOf(
                "v" to 1,
                "from" to localDisplayName,
                "iv" to Base64.getEncoder().encodeToString(iv),
                "data" to Base64.getEncoder().encodeToString(encrypted)
            )
        )
    }

    internal fun decryptEnvelope(envelopeJson: String): MeshPacket? = runCatching {
        val env = SimpleJson.parse(envelopeJson) as? Map<*, *> ?: return@runCatching null
        val ivB64 = env["iv"]?.toString() ?: return@runCatching null
        val dataB64 = env["data"]?.toString() ?: return@runCatching null
        val iv = Base64.getDecoder().decode(ivB64)
        val encrypted = Base64.getDecoder().decode(dataB64)
        if (iv.size != GCM_IV_BYTES || encrypted.isEmpty()) return@runCatching null
        val cipher = Cipher.getInstance(CIPHER_TRANSFORM)
        cipher.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, iv))
        val plainStr = String(cipher.doFinal(encrypted), Charsets.UTF_8)
        val payload = SimpleJson.parse(plainStr) as? Map<*, *> ?: return@runCatching null
        val senderId = payload["senderId"]?.toString().orEmpty()
        val body = payload["payloadUtf8"]?.toString().orEmpty()
        val ts = (payload["timestampMs"] as? Number)?.toLong() ?: System.currentTimeMillis()
        if (senderId.isBlank()) return@runCatching null
        MeshPacket(senderId = senderId, payloadUtf8 = body, timestampMs = ts)
    }.getOrNull()

    companion object {
        private const val TAG = "MESH"
        private const val SERVICE_TYPE = "_voxyn._tcp."
        private const val CIPHER_TRANSFORM = "AES/GCM/NoPadding"
        private const val GCM_IV_BYTES = 12
        private const val GCM_TAG_BITS = 128
        private const val DEFAULT_ROOM_KEY = "voxyn-local-mesh-v1"

        private fun deriveAesKey(passphrase: String): SecretKeySpec {
            val digest = MessageDigest.getInstance("SHA-256").digest(passphrase.toByteArray(Charsets.UTF_8))
            return SecretKeySpec(digest, "AES")
        }
    }
}
