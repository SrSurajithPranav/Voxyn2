package com.voxyn.mesh

/**
 * Clean-room offline peer-to-peer mesh contract inspired by MeshLive (architecture only;
 * no GPL code included). Enables future BLE/Wi-Fi Direct offline text or voice relays.
 */
data class MeshPeer(
    val peerId: String,
    val displayName: String,
    val rssiDbm: Int = 0
)

data class MeshPacket(
    val senderId: String,
    val payloadUtf8: String,
    val timestampMs: Long = System.currentTimeMillis()
)

interface OfflineMeshTransport {
    fun discoverPeers(): List<MeshPeer>
    suspend fun sendEncrypted(peerId: String, packet: MeshPacket): Boolean
}
