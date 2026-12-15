package com.fenix.apods.extras.handoff

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor

data class LocalHandoffStatus(
    val airPodsMac: String,
    val holdsAudio: Boolean,
    val inVoiceCall: Boolean
)

data class PeerPresence(
    val deviceId: String,
    val displayName: String,
    val isOnline: Boolean,
    val lastSeenEpochMs: Long,
    val holdsAudio: Boolean = false,
    val inVoiceCall: Boolean = false,
    val activeAddress: String? = null
)

/**
 * True when searching the local network can help: a phone is paired and none of the paired phones
 * is currently reachable.
 */
internal fun lanDiscoveryNeeded(peers: List<PairedPeer>, statuses: Map<String, PeerPresence>): Boolean =
    peers.isNotEmpty() && peers.none { statuses[it.deviceId]?.isOnline == true }

data class IncomingPeerMessage(
    val message: HandoffMessage,
    val remoteAddress: String = "",
    val remotePort: Int = PeerPairingStore.HANDOFF_PORT
)

interface PeerTransport {
    val incomingMessages: SharedFlow<IncomingPeerMessage>
    val peerStatuses: StateFlow<Map<String, PeerPresence>>
    suspend fun sendToPeer(peerDeviceId: String, message: HandoffMessage): Boolean
    suspend fun broadcast(message: HandoffMessage): Int
    fun start()
    fun stop()
}

/**
 * LAN UDP broadcast / NSD mDNS discovery + direct TCP/UDP Tailscale IP peer client/server
 * on port `41827`. Every packet is authenticated with [HandoffSigner] (HMAC-SHA256, `±30s` clock
 * window, bounded replay nonce cache) and all network I/O runs strictly on [ioDispatcher].
 */
class PeerNetworkTransport(
    context: Context,
    private val pairingStore: PeerPairingStore,
    private val localStatusProvider: () -> LocalHandoffStatus,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val wallClockEpochMs: () -> Long = { System.currentTimeMillis() },
    private val port: Int = PeerPairingStore.HANDOFF_PORT
) : PeerTransport {

    private val appContext = context.applicationContext ?: context
    private val nsdManager: NsdManager? = runCatching {
        appContext.getSystemService(NsdManager::class.java)
    }.getOrNull()
    private val replayCache = ReplayNonceCache(maxSize = 512, ttlMs = 60_000L)
    private val nsdExecutor: Executor = Executor { runnable ->
        transportScope?.launch(ioDispatcher) { runnable.run() }
    }

    private val _incomingMessages = MutableSharedFlow<IncomingPeerMessage>(extraBufferCapacity = 64)
    override val incomingMessages: SharedFlow<IncomingPeerMessage> = _incomingMessages.asSharedFlow()

    private val _peerStatuses = MutableStateFlow<Map<String, PeerPresence>>(emptyMap())
    override val peerStatuses: StateFlow<Map<String, PeerPresence>> = _peerStatuses.asStateFlow()

    private val discoveredLanHosts = ConcurrentHashMap<String, InetAddress>()
    private val activeServiceCallbacks = ConcurrentHashMap<String, NsdManager.ServiceInfoCallback>()

    private val lifecycleLock = Any()
    private var transportJob: Job? = null
    private var transportScope: CoroutineScope? = null

    @Volatile
    private var tcpServerSocket: ServerSocket? = null

    @Volatile
    private var udpSocket: DatagramSocket? = null

    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null

    override fun start() {
        synchronized(lifecycleLock) {
            if (transportJob?.isActive == true) return
            val job = SupervisorJob(scope.coroutineContext[Job])
            val childScope = CoroutineScope(scope.coroutineContext + job + ioDispatcher)
            transportJob = job
            transportScope = childScope

            syncPeerStatusSeed()
            childScope.launch { runTcpServerLoop(childScope) }
            childScope.launch { runUdpReceiverLoop(childScope) }
            childScope.launch { runHeartbeatAndSweepLoop(childScope) }
            childScope.launch { startNsdWhenNeeded() }
        }
    }

    override fun stop() {
        synchronized(lifecycleLock) {
            transportJob?.cancel()
            transportJob = null
            transportScope = null
            stopNsdSafelyLocked()
            runCatching { tcpServerSocket?.close() }
            tcpServerSocket = null
            runCatching { udpSocket?.close() }
            udpSocket = null
        }
    }

    override suspend fun sendToPeer(peerDeviceId: String, message: HandoffMessage): Boolean =
        withContext(ioDispatcher) {
            try {
                val peer = pairingStore.state.value.peers.firstOrNull { it.deviceId == peerDeviceId }
                    ?: return@withContext false
                val secret = pairingStore.getPeerSecret(peerDeviceId) ?: return@withContext false
                val envelope = HandoffSigner.sign(message, secret)
                val candidates = buildCandidateHosts(peer)
                for (host in candidates) {
                    if (sendTcpEnvelope(host, peer.port, envelope)) {
                        return@withContext true
                    }
                }
                if (message.type == HandoffMessageType.HEARTBEAT) {
                    for (host in candidates) {
                        if (sendUdpEnvelope(host, peer.port, envelope)) {
                            return@withContext true
                        }
                    }
                }
                false
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                false
            }
        }

    override suspend fun broadcast(message: HandoffMessage): Int = withContext(ioDispatcher) {
        val peers = pairingStore.state.value.peers
        var delivered = 0
        for (peer in peers) {
            if (sendToPeer(peer.deviceId, message)) {
                delivered++
            }
        }
        delivered
    }

    private suspend fun runTcpServerLoop(sessionScope: CoroutineScope) {
        val bindPort = port
        while (sessionScope.isActive) {
            var server: ServerSocket? = null
            try {
                server = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(bindPort))
                }
                val stillActive = synchronized(lifecycleLock) {
                    if (transportScope === sessionScope && sessionScope.isActive) {
                        tcpServerSocket = server
                        true
                    } else {
                        false
                    }
                }
                if (!stillActive) break
                while (sessionScope.isActive && !server.isClosed) {
                    val client = server.accept()
                    if (sessionScope.isActive) {
                        sessionScope.launch(ioDispatcher) {
                            handleTcpClient(client)
                        }
                    } else {
                        runCatching { client.close() }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                if (sessionScope.isActive) {
                    delay(RETRY_BIND_DELAY_MS)
                }
            } finally {
                runCatching { server?.close() }
                if (tcpServerSocket === server) {
                    tcpServerSocket = null
                }
            }
        }
    }

    private suspend fun handleTcpClient(client: Socket) {
        try {
            client.soTimeout = SOCKET_TIMEOUT_MS
            val remoteAddress = client.inetAddress?.hostAddress.orEmpty()
            val remotePort = client.port
            val reader = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.UTF_8))
            val line = readBoundedLine(reader, MAX_PACKET_BYTES)
            if (!line.isNullOrBlank()) {
                processIncomingEnvelope(line, remoteAddress, remotePort)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Drop malformed/timed-out peer sockets silently without affecting :engine.
        } finally {
            runCatching { client.close() }
        }
    }

    private suspend fun runUdpReceiverLoop(sessionScope: CoroutineScope) {
        val bindPort = port
        while (sessionScope.isActive) {
            var socket: DatagramSocket? = null
            try {
                socket = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    bind(InetSocketAddress(bindPort))
                }
                val stillActive = synchronized(lifecycleLock) {
                    if (transportScope === sessionScope && sessionScope.isActive) {
                        udpSocket = socket
                        true
                    } else {
                        false
                    }
                }
                if (!stillActive) break
                val buffer = ByteArray(MAX_PACKET_BYTES)
                while (sessionScope.isActive && !socket.isClosed) {
                    val packet = DatagramPacket(buffer, buffer.size)
                    socket.receive(packet)
                    val envelope = String(packet.data, packet.offset, packet.length, Charsets.UTF_8).trim()
                    val remoteAddress = packet.address?.hostAddress.orEmpty()
                    val remotePort = packet.port
                    if (envelope.isNotEmpty()) {
                        processIncomingEnvelope(envelope, remoteAddress, remotePort)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                if (sessionScope.isActive) {
                    delay(RETRY_BIND_DELAY_MS)
                }
            } finally {
                runCatching { socket?.close() }
                if (udpSocket === socket) {
                    udpSocket = null
                }
            }
        }
    }

    private suspend fun runHeartbeatAndSweepLoop(sessionScope: CoroutineScope) {
        while (sessionScope.isActive) {
            try {
                sendHeartbeats()
                sweepOfflinePeers()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Keep transport alive across transient interface changes.
            }
            delay(HEARTBEAT_INTERVAL_MS)
        }
    }

    private suspend fun sendHeartbeats() {
        val state = pairingStore.state.value
        if (state.peers.isEmpty()) return
        val localStatus = localStatusProvider()

        // Direct unicast to every paired peer across ALL distinct candidate hosts (active, LAN, Tailscale)
        // using a fresh nonce per datagram so stale Wi-Fi routes never prevent Tailscale failover.
        for (peer in state.peers) {
            val secret = pairingStore.getPeerSecret(peer.deviceId) ?: continue
            val hosts = buildCandidateHosts(peer)
            if (hosts.isEmpty()) {
                val broadcastMsg = buildHeartbeatMessage(state, localStatus)
                broadcastLanUdp(HandoffSigner.sign(broadcastMsg, secret))
                continue
            }
            for (host in hosts) {
                val perHostMsg = buildHeartbeatMessage(state, localStatus)
                val envelope = HandoffSigner.sign(perHostMsg, secret)
                if (!sendUdpEnvelope(host, peer.port, envelope)) {
                    sendTcpEnvelope(host, peer.port, envelope)
                }
            }
        }

        // Also broadcast signed heartbeat over LAN using local pairing secret so newly paired
        // peers on the same Wi-Fi discover live LAN IP quickly.
        val localSecret = pairingStore.getLocalPairingSecretOrNull()
        if (localSecret != null && lanDiscoveryNeeded(state.peers, _peerStatuses.value)) {
            val localMsg = buildHeartbeatMessage(state, localStatus)
            val localEnvelope = HandoffSigner.sign(localMsg, localSecret)
            broadcastLanUdp(localEnvelope)
        }

        // Probe NSD-discovered LAN hosts with paired peer keys if their IP wasn't stored yet.
        for (addr in discoveredLanHosts.values) {
            val host = addr.hostAddress ?: continue
            for (peer in state.peers) {
                val secret = pairingStore.getPeerSecret(peer.deviceId) ?: continue
                val probeMsg = buildHeartbeatMessage(state, localStatus)
                val envelope = HandoffSigner.sign(probeMsg, secret)
                sendUdpEnvelope(host, peer.port, envelope)
            }
        }
    }

    internal fun boundUdpPort(): Int = udpSocket?.localPort ?: port

    internal suspend fun sendHeartbeatsOnceForTest() {
        sendHeartbeats()
    }

    internal suspend fun processIncomingEnvelopeForTest(
        envelope: String,
        remoteAddress: String,
        remotePort: Int = port
    ) {
        processIncomingEnvelope(envelope, remoteAddress, remotePort)
    }

    private fun buildHeartbeatMessage(
        state: PeerPairingState,
        localStatus: LocalHandoffStatus
    ): HandoffMessage = HandoffMessage(
        type = HandoffMessageType.HEARTBEAT,
        senderDeviceId = state.localDeviceId,
        senderName = state.localDeviceName,
        airPodsMac = localStatus.airPodsMac,
        reason = GrabReason.MEDIA,
        timestampEpochMs = wallClockEpochMs(),
        nonce = HandoffSigner.generateNonce(),
        holdsAudio = localStatus.holdsAudio,
        inVoiceCall = localStatus.inVoiceCall
    )

    private fun broadcastLanUdp(envelope: String) {
        if (port !in 1..65535) return
        val socket = udpSocket ?: return
        val bytes = envelope.toByteArray(Charsets.UTF_8)
        val targets = LinkedHashSet<InetAddress>()
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            if (interfaces != null) {
                for (iface in interfaces) {
                    if (!iface.isUp || iface.isLoopback) continue
                    for (ifaceAddr in iface.interfaceAddresses) {
                        val bcast = ifaceAddr.broadcast
                        if (bcast is Inet4Address) {
                            targets.add(bcast)
                        }
                    }
                }
            }
        }
        runCatching { targets.add(InetAddress.getByName("255.255.255.255")) }

        for (target in targets) {
            runCatching {
                val packet = DatagramPacket(bytes, bytes.size, target, port)
                socket.send(packet)
            }
        }
    }

    private suspend fun processIncomingEnvelope(
        envelope: String,
        remoteAddress: String,
        remotePort: Int
    ) {
        val peekSenderId = HandoffSigner.peekSenderDeviceId(envelope) ?: return
        val localState = pairingStore.state.value
        if (peekSenderId == localState.localDeviceId) return

        val now = wallClockEpochMs()
        val peerSecret = pairingStore.getPeerSecret(peekSenderId)
        val verified: HandoffMessage?
        if (peerSecret != null) {
            verified = HandoffSigner.verify(envelope, peerSecret, now, replayCache)
        } else {
            val pairingSecret = pairingStore.getLocalPairingSecretOrNull() ?: return
            verified = HandoffSigner.verify(envelope, pairingSecret, now, replayCache)
            if (verified != null) {
                val newPeer = PairedPeer(
                    deviceId = verified.senderDeviceId,
                    displayName = verified.senderName.ifBlank { "OPPO Peer" },
                    tailscaleIp = if (isTailscaleIp(remoteAddress)) remoteAddress else "",
                    lanHost = if (remoteAddress.isNotBlank() && !isTailscaleIp(remoteAddress)) remoteAddress else "",
                    port = port,
                    lastSeenEpochMs = now
                )
                pairingStore.savePeerSecret(verified.senderDeviceId, pairingSecret)
                pairingStore.upsertPeer(newPeer)
            }
        }

        val msg = verified ?: return
        if (remoteAddress.isNotBlank()) {
            pairingStore.updatePeerEndpoints(
                deviceId = msg.senderDeviceId,
                tailscaleIp = if (isTailscaleIp(remoteAddress)) remoteAddress else null,
                lanHost = if (!isTailscaleIp(remoteAddress)) remoteAddress else null,
                lastSeenEpochMs = now,
                displayName = msg.senderName
            )
        } else {
            pairingStore.updatePeerEndpoints(
                deviceId = msg.senderDeviceId,
                lastSeenEpochMs = now,
                displayName = msg.senderName
            )
        }

        _peerStatuses.update { current ->
            val updated = LinkedHashMap(current)
            val prev = updated[msg.senderDeviceId]
            updated[msg.senderDeviceId] = PeerPresence(
                deviceId = msg.senderDeviceId,
                displayName = msg.senderName.ifBlank { prev?.displayName ?: "OPPO Peer" },
                isOnline = true,
                lastSeenEpochMs = now,
                holdsAudio = msg.holdsAudio,
                inVoiceCall = msg.inVoiceCall,
                activeAddress = remoteAddress.ifBlank { prev?.activeAddress }
            )
            updated
        }

        _incomingMessages.emit(
            IncomingPeerMessage(
                message = msg,
                remoteAddress = remoteAddress,
                remotePort = remotePort
            )
        )
    }

    private fun sweepOfflinePeers() {
        val now = wallClockEpochMs()
        val configured = pairingStore.state.value.peers.associateBy { it.deviceId }
        _peerStatuses.update { current ->
            val next = LinkedHashMap<String, PeerPresence>()
            for ((id, peer) in configured) {
                val existing = current[id]
                if (existing != null) {
                    val online = (now - existing.lastSeenEpochMs) <= PEER_OFFLINE_THRESHOLD_MS
                    next[id] = existing.copy(
                        displayName = peer.displayName.ifBlank { existing.displayName },
                        isOnline = online
                    )
                } else {
                    next[id] = PeerPresence(
                        deviceId = id,
                        displayName = peer.displayName,
                        isOnline = false,
                        lastSeenEpochMs = peer.lastSeenEpochMs,
                        activeAddress = peer.lanHost.ifBlank { peer.tailscaleIp.ifBlank { null } }
                    )
                }
            }
            next
        }
    }

    private fun syncPeerStatusSeed() {
        val configured = pairingStore.state.value.peers
        _peerStatuses.update { current ->
            val next = LinkedHashMap(current)
            for (peer in configured) {
                if (!next.containsKey(peer.deviceId)) {
                    next[peer.deviceId] = PeerPresence(
                        deviceId = peer.deviceId,
                        displayName = peer.displayName,
                        isOnline = false,
                        lastSeenEpochMs = peer.lastSeenEpochMs,
                        activeAddress = peer.lanHost.ifBlank { peer.tailscaleIp.ifBlank { null } }
                    )
                }
            }
            next
        }
    }

    private fun buildCandidateHosts(peer: PairedPeer): List<String> {
        val result = LinkedHashSet<String>()
        _peerStatuses.value[peer.deviceId]?.activeAddress?.trim()?.takeIf { it.isNotEmpty() }?.let {
            result.add(it)
        }
        peer.lanHost.trim().takeIf { it.isNotEmpty() }?.let { result.add(it) }
        peer.tailscaleIp.trim().takeIf { it.isNotEmpty() }?.let { result.add(it) }
        return result.toList()
    }

    private fun sendTcpEnvelope(host: String, targetPort: Int, envelope: String): Boolean {
        if (host.isBlank() || targetPort !in 1..65535) return false
        var socket: Socket? = null
        return try {
            socket = Socket()
            socket.connect(InetSocketAddress(host, targetPort), TCP_CONNECT_TIMEOUT_MS)
            socket.soTimeout = SOCKET_TIMEOUT_MS
            val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))
            writer.write(envelope)
            writer.write("\n")
            writer.flush()
            true
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { socket?.close() }
        }
    }

    private fun sendUdpEnvelope(host: String, targetPort: Int, envelope: String): Boolean {
        if (host.isBlank() || targetPort !in 1..65535) return false
        return try {
            val socket = udpSocket ?: return false
            val bytes = envelope.toByteArray(Charsets.UTF_8)
            val address = InetAddress.getByName(host)
            socket.send(DatagramPacket(bytes, bytes.size, address, targetPort))
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun readBoundedLine(reader: BufferedReader, maxChars: Int): String? {
        val sb = StringBuilder(minOf(maxChars, 512))
        while (true) {
            val ch = reader.read()
            if (ch == -1 || ch == '\n'.code) break
            if (ch != '\r'.code) {
                if (sb.length >= maxChars) {
                    return null
                }
                sb.append(ch.toChar())
            }
        }
        return sb.toString().trim().takeIf { it.isNotEmpty() }
    }

    /**
     * Android 17 shows a system "choose a device on your local network" picker for every NSD
     * discovery an app starts without local network access. Only search when it can help: at least
     * one phone is paired and none has been reachable through its saved LAN or Tailscale address for
     * [NSD_START_GRACE_MS]. Once started, discovery keeps running until [stop], so a peer flapping
     * between online and offline cannot bring the picker back.
     */
    private suspend fun startNsdWhenNeeded() {
        combine(pairingStore.state, _peerStatuses) { pairing, statuses ->
            lanDiscoveryNeeded(pairing.peers, statuses)
        }
            .distinctUntilChanged()
            .collectLatest { needed ->
                if (needed) {
                    delay(NSD_START_GRACE_MS)
                    startNsdSafely()
                }
            }
    }

    private fun startNsdSafely() {
        val manager = nsdManager ?: return
        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_NETWORK_STATE) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        synchronized(lifecycleLock) {
            if (transportJob?.isActive != true) return
            if (registrationListener != null || discoveryListener != null) return

            val serviceName = "apods-${pairingStore.state.value.localDeviceId.take(8)}"
            val serviceInfo = NsdServiceInfo().apply {
                this.serviceName = serviceName
                this.serviceType = NSD_SERVICE_TYPE
                this.port = this@PeerNetworkTransport.port
            }

            val regListener = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(info: NsdServiceInfo) = Unit
                override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                    synchronized(lifecycleLock) {
                        if (registrationListener === this) registrationListener = null
                    }
                }
                override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
                override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
            }
            registrationListener = regListener
            runCatching {
                manager.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, regListener)
            }.onFailure {
                registrationListener = null
            }

            val discListener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) = Unit
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                    synchronized(lifecycleLock) {
                        if (discoveryListener === this) discoveryListener = null
                    }
                }
                override fun onDiscoveryStopped(serviceType: String) = Unit

                override fun onServiceFound(service: NsdServiceInfo) {
                    if (service.serviceName == serviceName) return
                    registerServiceResolution(manager, service)
                }

                override fun onServiceLost(service: NsdServiceInfo) {
                    discoveredLanHosts.remove(service.serviceName)
                    activeServiceCallbacks.remove(service.serviceName)?.let { cb ->
                        runCatching { manager.unregisterServiceInfoCallback(cb) }
                    }
                }
            }
            discoveryListener = discListener
            runCatching {
                manager.discoverServices(NSD_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discListener)
            }.onFailure {
                discoveryListener = null
            }
        }
    }

    private fun registerServiceResolution(manager: NsdManager, service: NsdServiceInfo) {
        val name = service.serviceName ?: return
        synchronized(lifecycleLock) {
            if (transportJob?.isActive != true) return
            if (activeServiceCallbacks.containsKey(name)) return
            val callback = object : NsdManager.ServiceInfoCallback {
                override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                    activeServiceCallbacks.remove(name)
                }

                override fun onServiceUpdated(serviceInfo: NsdServiceInfo) {
                    val ipv4 = serviceInfo.hostAddresses
                        .firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
                        ?: serviceInfo.hostAddresses.firstOrNull { !it.isLoopbackAddress }
                    if (ipv4 != null) {
                        discoveredLanHosts[name] = ipv4
                        transportScope?.launch(ioDispatcher) {
                            runCatching { sendHeartbeats() }
                        }
                    }
                }

                override fun onServiceLost() {
                    discoveredLanHosts.remove(name)
                }

                override fun onServiceInfoCallbackUnregistered() {
                    activeServiceCallbacks.remove(name)
                }
            }
            activeServiceCallbacks[name] = callback
            runCatching {
                manager.registerServiceInfoCallback(service, nsdExecutor, callback)
            }.onFailure {
                activeServiceCallbacks.remove(name)
            }
        }
    }

    private fun stopNsdSafelyLocked() {
        val manager = nsdManager ?: return
        discoveryListener?.let { listener ->
            runCatching { manager.stopServiceDiscovery(listener) }
            discoveryListener = null
        }
        registrationListener?.let { listener ->
            runCatching { manager.unregisterService(listener) }
            registrationListener = null
        }
        for (callback in activeServiceCallbacks.values) {
            runCatching { manager.unregisterServiceInfoCallback(callback) }
        }
        activeServiceCallbacks.clear()
        discoveredLanHosts.clear()
    }

    private companion object {
        const val NSD_SERVICE_TYPE = "_apods-handoff._tcp."
        const val HEARTBEAT_INTERVAL_MS = 60_000L
        // Longer than one heartbeat round so a peer reachable over a saved address shows online first.
        const val NSD_START_GRACE_MS = 20_000L
        const val PEER_OFFLINE_THRESHOLD_MS = 180_000L
        const val MAX_PACKET_BYTES = 8192
        const val SOCKET_TIMEOUT_MS = 3_500
        const val TCP_CONNECT_TIMEOUT_MS = 1_800
        const val RETRY_BIND_DELAY_MS = 2_000L
    }
}
