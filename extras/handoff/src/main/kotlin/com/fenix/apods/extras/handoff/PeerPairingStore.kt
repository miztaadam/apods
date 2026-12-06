package com.fenix.apods.extras.handoff

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import androidx.core.content.edit
import androidx.core.graphics.createBitmap
import com.fenix.apods.engine.store.MagicKeyStore
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Base64
import java.util.UUID

data class PairedPeer(
    val deviceId: String,
    val displayName: String,
    val tailscaleIp: String = "",
    val lanHost: String = "",
    val port: Int = PeerPairingStore.HANDOFF_PORT,
    val lastSeenEpochMs: Long = 0L
)

data class PeerPairingState(
    val localDeviceId: String = "",
    val localDeviceName: String = "",
    val handoffEnabled: Boolean = true,
    val customAdvertiseIp: String = "",
    val peers: List<PairedPeer> = emptyList(),
    val ignoredPackages: Set<String> = emptySet()
)

interface HandoffSecretStore {
    suspend fun putSecret(key: String, value: String)
    suspend fun getSecret(key: String): String?
    suspend fun deleteSecret(key: String)
}

class MagicKeyStoreSecretStore(
    private val keyStore: MagicKeyStore
) : HandoffSecretStore {
    override suspend fun putSecret(key: String, value: String) {
        keyStore.putSecret(key, value)
    }

    override suspend fun getSecret(key: String): String? = keyStore.getSecret(key)

    override suspend fun deleteSecret(key: String) {
        keyStore.deleteSecret(key)
    }
}

interface PeerConfigPersistence {
    var localDeviceId: String
    var localDeviceName: String
    var handoffEnabled: Boolean
    var customAdvertiseIp: String
    fun loadPeers(): List<PairedPeer>
    fun savePeers(peers: List<PairedPeer>)
    fun loadIgnoredPackages(): Set<String>
    fun saveIgnoredPackages(packages: Set<String>)
}

/**
 * Non-secret SharedPreferences storage for peer device metadata and ignored short-clip packages.
 * All 256-bit HMAC secrets are stored strictly in encrypted [MagicKeyStore] via [HandoffSecretStore].
 */
class SharedPreferencesPeerConfigPersistence(context: Context) : PeerConfigPersistence {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override var localDeviceId: String
        get() {
            val existing = prefs.getString(KEY_LOCAL_DEVICE_ID, null)?.trim().orEmpty()
            if (existing.isNotEmpty()) return existing
            val generated = UUID.randomUUID().toString()
            prefs.edit { putString(KEY_LOCAL_DEVICE_ID, generated) }
            return generated
        }
        set(value) {
            prefs.edit { putString(KEY_LOCAL_DEVICE_ID, value.trim()) }
        }

    override var localDeviceName: String
        get() {
            val existing = prefs.getString(KEY_LOCAL_DEVICE_NAME, null)?.trim().orEmpty()
            if (existing.isNotEmpty()) return existing
            return defaultDeviceName()
        }
        set(value) {
            prefs.edit { putString(KEY_LOCAL_DEVICE_NAME, value.trim()) }
        }

    override var handoffEnabled: Boolean
        get() = prefs.getBoolean(KEY_HANDOFF_ENABLED, true)
        set(value) {
            prefs.edit { putBoolean(KEY_HANDOFF_ENABLED, value) }
        }

    override var customAdvertiseIp: String
        get() = prefs.getString(KEY_CUSTOM_ADVERTISE_IP, "").orEmpty().trim()
        set(value) {
            prefs.edit { putString(KEY_CUSTOM_ADVERTISE_IP, value.trim()) }
        }

    override fun loadPeers(): List<PairedPeer> {
        val raw = prefs.getString(KEY_PEERS_SERIALIZED, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        return raw.lineSequence()
            .filter { it.isNotBlank() }
            .mapNotNull { decodePeerLine(it) }
            .toList()
    }

    override fun savePeers(peers: List<PairedPeer>) {
        val serialized = peers.joinToString(separator = "\n") { encodePeerLine(it) }
        prefs.edit { putString(KEY_PEERS_SERIALIZED, serialized) }
    }

    override fun loadIgnoredPackages(): Set<String> =
        prefs.getStringSet(KEY_IGNORED_PACKAGES, emptySet())
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.toSet()
            ?: emptySet()

    override fun saveIgnoredPackages(packages: Set<String>) {
        val clean = packages.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        prefs.edit { putStringSet(KEY_IGNORED_PACKAGES, clean) }
    }

    private fun encodePeerLine(peer: PairedPeer): String = listOf(
        encodeField(peer.deviceId),
        encodeField(peer.displayName),
        encodeField(peer.tailscaleIp),
        encodeField(peer.lanHost),
        peer.port.toString(),
        peer.lastSeenEpochMs.toString()
    ).joinToString("|")

    private fun decodePeerLine(line: String): PairedPeer? {
        val parts = line.split('|')
        if (parts.size != 6) return null
        val deviceId = decodeField(parts[0])?.takeIf { it.isNotBlank() } ?: return null
        val displayName = decodeField(parts[1]) ?: return null
        val tailscaleIp = decodeField(parts[2]).orEmpty()
        val lanHost = decodeField(parts[3]).orEmpty()
        val port = parts[4].toIntOrNull()?.takeIf { it in 1..65535 } ?: PeerPairingStore.HANDOFF_PORT
        val lastSeen = parts[5].toLongOrNull() ?: 0L
        return PairedPeer(
            deviceId = deviceId,
            displayName = displayName,
            tailscaleIp = tailscaleIp,
            lanHost = lanHost,
            port = port,
            lastSeenEpochMs = lastSeen
        )
    }

    private fun encodeField(raw: String): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(raw.toByteArray(Charsets.UTF_8))

    private fun decodeField(encoded: String): String? = runCatching {
        String(Base64.getUrlDecoder().decode(encoded), Charsets.UTF_8)
    }.getOrNull()

    private companion object {
        const val PREFS_NAME = "apods_handoff_prefs"
        const val KEY_LOCAL_DEVICE_ID = "local_device_id"
        const val KEY_LOCAL_DEVICE_NAME = "local_device_name"
        const val KEY_HANDOFF_ENABLED = "handoff_enabled"
        const val KEY_CUSTOM_ADVERTISE_IP = "custom_advertise_ip"
        const val KEY_PEERS_SERIALIZED = "peers_serialized"
        const val KEY_IGNORED_PACKAGES = "ignored_packages"
    }
}

/**
 * Manages local device identity, paired peers, ignored short-clip packages, QR/URI pairing, and
 * encrypted 256-bit HMAC shared secrets backed by [MagicKeyStore].
 */
class PeerPairingStore(
    private val persistence: PeerConfigPersistence,
    private val secretStore: HandoffSecretStore
) {
    private val secretMutex = Mutex()
    private val configLock = Any()

    private val _state = MutableStateFlow(
        PeerPairingState(
            localDeviceId = persistence.localDeviceId,
            localDeviceName = persistence.localDeviceName,
            handoffEnabled = persistence.handoffEnabled,
            customAdvertiseIp = persistence.customAdvertiseIp,
            peers = persistence.loadPeers(),
            ignoredPackages = persistence.loadIgnoredPackages()
        )
    )
    val state: StateFlow<PeerPairingState> = _state.asStateFlow()

    suspend fun getOrCreateLocalPairingSecret(): ByteArray = secretMutex.withLock {
        val existing = secretStore.getSecret(LOCAL_PAIRING_SECRET_KEY)
            ?.let(::decodeSecretFlexible)
            ?.takeIf { it.size == SECRET_KEY_BYTES }
        if (existing != null) return@withLock existing

        val generated = HandoffSigner.generateSecretKey()
        secretStore.putSecret(LOCAL_PAIRING_SECRET_KEY, Base64.getEncoder().encodeToString(generated))
        generated
    }

    suspend fun getLocalPairingSecretOrNull(): ByteArray? = secretMutex.withLock {
        secretStore.getSecret(LOCAL_PAIRING_SECRET_KEY)
            ?.let(::decodeSecretFlexible)
            ?.takeIf { it.size == SECRET_KEY_BYTES }
    }

    suspend fun rotateLocalPairingSecret(): ByteArray = secretMutex.withLock {
        rotateLocalPairingSecretLocked()
    }

    private suspend fun rotateLocalPairingSecretLocked(): ByteArray {
        val generated = HandoffSigner.generateSecretKey()
        secretStore.putSecret(LOCAL_PAIRING_SECRET_KEY, Base64.getEncoder().encodeToString(generated))
        return generated
    }

    suspend fun buildPairingUri(
        advertiseIp: String,
        port: Int = HANDOFF_PORT
    ): String {
        val current = _state.value
        val secret = getOrCreateLocalPairingSecret()
        val secretUrlSafe = Base64.getUrlEncoder().withoutPadding().encodeToString(secret)
        val cleanPort = port.coerceIn(1, 65535)
        return buildString {
            append(PAIRING_URI_PREFIX)
            append("?id=").append(urlEncode(current.localDeviceId))
            append("&name=").append(urlEncode(current.localDeviceName))
            append("&ip=").append(urlEncode(advertiseIp.trim()))
            append("&port=").append(cleanPort)
            append("&secret=").append(urlEncode(secretUrlSafe))
        }
    }

    suspend fun importPairingUri(uri: String): Result<PairedPeer> = try {
        val trimmed = uri.trim()
        require(trimmed.startsWith(PAIRING_URI_PREFIX)) { "Invalid pairing URI scheme" }
        val parsed = URI(trimmed)
        require(parsed.scheme == PAIRING_SCHEME && parsed.host == PAIRING_HOST_V1) {
            "Unsupported pairing URI format"
        }

        val queryParams = parseQueryParams(parsed.rawQuery.orEmpty())
        val peerId = queryParams["id"]?.trim().orEmpty()
        require(peerId.isNotEmpty()) { "Missing peer device ID" }
        require(peerId != _state.value.localDeviceId) { "Cannot pair this device with itself" }

        val peerName = queryParams["name"]?.trim()?.takeIf { it.isNotEmpty() } ?: "OPPO Peer"
        val ip = queryParams["ip"]?.trim().orEmpty()
        val port = queryParams["port"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: HANDOFF_PORT
        val secretRaw = queryParams["secret"]?.trim().orEmpty()
        val secretBytes = decodeSecretFlexible(secretRaw)
        require(secretBytes != null && secretBytes.size == SECRET_KEY_BYTES) {
            "Invalid 256-bit HMAC secret in pairing URI"
        }

        val peer = PairedPeer(
            deviceId = peerId,
            displayName = peerName,
            tailscaleIp = if (isTailscaleIp(ip)) ip else "",
            lanHost = if (ip.isNotEmpty() && !isTailscaleIp(ip)) ip else "",
            port = port,
            lastSeenEpochMs = 0L
        )
        savePeerSecret(peerId, secretBytes)
        upsertPeer(peer)
        Result.success(peer)
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
    }

    suspend fun savePeerSecret(deviceId: String, secretKey: ByteArray) {
        val cleanId = deviceId.trim()
        require(cleanId.isNotEmpty()) { "Peer device ID cannot be blank" }
        require(secretKey.isNotEmpty()) { "Peer secret cannot be empty" }
        secretMutex.withLock {
            secretStore.putSecret(
                peerSecretKey(cleanId),
                Base64.getEncoder().encodeToString(secretKey)
            )
        }
    }

    suspend fun getPeerSecret(deviceId: String): ByteArray? {
        val cleanId = deviceId.trim()
        if (cleanId.isEmpty()) return null
        return secretMutex.withLock {
            secretStore.getSecret(peerSecretKey(cleanId))
                ?.let(::decodeSecretFlexible)
                ?.takeIf { it.isNotEmpty() }
        }
    }

    suspend fun upsertPeer(peer: PairedPeer) {
        synchronized(configLock) {
            val current = _state.value.peers
            val existing = current.firstOrNull { it.deviceId == peer.deviceId }
            val merged = if (existing == null) {
                peer
            } else {
                existing.copy(
                    displayName = peer.displayName.ifBlank { existing.displayName },
                    tailscaleIp = peer.tailscaleIp.ifBlank { existing.tailscaleIp },
                    lanHost = peer.lanHost.ifBlank { existing.lanHost },
                    port = if (peer.port in 1..65535) peer.port else existing.port,
                    lastSeenEpochMs = maxOf(peer.lastSeenEpochMs, existing.lastSeenEpochMs)
                )
            }
            val updatedList = current.filterNot { it.deviceId == peer.deviceId } + merged
            persistence.savePeers(updatedList)
            _state.update { it.copy(peers = updatedList) }
        }
    }

    suspend fun updatePeerEndpoints(
        deviceId: String,
        tailscaleIp: String? = null,
        lanHost: String? = null,
        lastSeenEpochMs: Long? = null,
        displayName: String? = null
    ) {
        synchronized(configLock) {
            val current = _state.value.peers
            val index = current.indexOfFirst { it.deviceId == deviceId }
            if (index < 0) return
            val existing = current[index]
            val updated = existing.copy(
                displayName = displayName?.takeIf { it.isNotBlank() } ?: existing.displayName,
                tailscaleIp = tailscaleIp?.trim() ?: existing.tailscaleIp,
                lanHost = lanHost?.trim() ?: existing.lanHost,
                lastSeenEpochMs = lastSeenEpochMs ?: existing.lastSeenEpochMs
            )
            if (updated == existing) return
            val next = current.toMutableList().apply { set(index, updated) }
            persistence.savePeers(next)
            _state.update { it.copy(peers = next) }
        }
    }

    suspend fun removePeer(deviceId: String) {
        val cleanId = deviceId.trim()
        secretMutex.withLock {
            secretStore.deleteSecret(peerSecretKey(cleanId))
            // Invalidate the shared 1-scan pairing secret before dropping peer metadata so
            // an in-flight packet from the removed peer cannot authenticate during removal.
            rotateLocalPairingSecretLocked()
        }
        synchronized(configLock) {
            val next = _state.value.peers.filterNot { it.deviceId == cleanId }
            persistence.savePeers(next)
            _state.update { it.copy(peers = next) }
        }
    }

    fun setLocalDeviceName(name: String) {
        val clean = name.trim().ifBlank { defaultDeviceName() }
        synchronized(configLock) {
            persistence.localDeviceName = clean
            _state.update { it.copy(localDeviceName = clean) }
        }
    }

    fun setHandoffEnabled(enabled: Boolean) {
        synchronized(configLock) {
            persistence.handoffEnabled = enabled
            _state.update { it.copy(handoffEnabled = enabled) }
        }
    }

    fun setCustomAdvertiseIp(ip: String) {
        val clean = ip.trim()
        synchronized(configLock) {
            persistence.customAdvertiseIp = clean
            _state.update { it.copy(customAdvertiseIp = clean) }
        }
    }

    fun addIgnoredPackage(packageName: String) {
        val clean = packageName.trim()
        if (clean.isEmpty()) return
        synchronized(configLock) {
            val next = _state.value.ignoredPackages + clean
            persistence.saveIgnoredPackages(next)
            _state.update { it.copy(ignoredPackages = next) }
        }
    }

    fun removeIgnoredPackage(packageName: String) {
        val clean = packageName.trim()
        synchronized(configLock) {
            val next = _state.value.ignoredPackages - clean
            persistence.saveIgnoredPackages(next)
            _state.update { it.copy(ignoredPackages = next) }
        }
    }

    fun isPackageIgnored(packageName: String): Boolean =
        _state.value.ignoredPackages.contains(packageName.trim())

    private fun peerSecretKey(deviceId: String): String = "$PEER_SECRET_PREFIX$deviceId"

    private fun decodeSecretFlexible(raw: String): ByteArray? {
        if (raw.isBlank()) return null
        return runCatching { Base64.getUrlDecoder().decode(raw) }.getOrNull()
            ?: runCatching { Base64.getDecoder().decode(raw) }.getOrNull()
    }

    private fun parseQueryParams(rawQuery: String): Map<String, String> {
        if (rawQuery.isBlank()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        for (pair in rawQuery.split('&')) {
            if (pair.isBlank()) continue
            val eq = pair.indexOf('=')
            val key = if (eq >= 0) urlDecode(pair.substring(0, eq)) else urlDecode(pair)
            val value = if (eq >= 0) urlDecode(pair.substring(eq + 1)) else ""
            if (key.isNotEmpty()) {
                result[key] = value
            }
        }
        return result
    }

    private fun urlEncode(value: String): String = URLEncoder.encode(value, "UTF-8")
    private fun urlDecode(value: String): String = URLDecoder.decode(value, "UTF-8")

    companion object {
        const val HANDOFF_PORT: Int = 41827
        const val PEER_SECRET_PREFIX: String = "handoff_peer_secret_"
        private const val LOCAL_PAIRING_SECRET_KEY: String = "handoff_local_pairing_secret"
        private const val PAIRING_SCHEME: String = "apods-pair"
        private const val PAIRING_HOST_V1: String = "v1"
        private const val PAIRING_URI_PREFIX: String = "$PAIRING_SCHEME://$PAIRING_HOST_V1"
        private const val SECRET_KEY_BYTES: Int = 32
    }
}

fun defaultDeviceName(): String {
    val model = runCatching { Build.MODEL }.getOrNull()?.trim().orEmpty()
    return when {
        model.equals("CPH2841", ignoreCase = true) -> "Find X9 Ultra (CPH2841)"
        model.equals("CPH2913", ignoreCase = true) -> "Find X10 Pro Max (CPH2913)"
        model.isNotEmpty() -> model
        else -> "Android Phone"
    }
}

fun isTailscaleIp(host: String): Boolean {
    val parts = host.trim().split('.')
    if (parts.size != 4) return false
    val first = parts[0].toIntOrNull() ?: return false
    val second = parts[1].toIntOrNull() ?: return false
    val third = parts[2].toIntOrNull() ?: return false
    val fourth = parts[3].toIntOrNull() ?: return false
    if (third !in 0..255 || fourth !in 0..255) return false
    return first == 100 && second in 64..127
}

fun detectBestLocalIp(): String {
    return runCatching {
        var lanCandidate: String? = null
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching ""
        for (iface in interfaces) {
            if (!iface.isUp || iface.isLoopback) continue
            val addrs = iface.inetAddresses
            for (addr in addrs) {
                if (addr !is Inet4Address || addr.isLoopbackAddress || addr.isLinkLocalAddress) continue
                val ip = addr.hostAddress.orEmpty()
                if (isTailscaleIp(ip)) return@runCatching ip
                if (lanCandidate == null && addr.isSiteLocalAddress) {
                    lanCandidate = ip
                }
            }
        }
        lanCandidate.orEmpty()
    }.getOrDefault("")
}

fun generateQrBitmap(content: String, sizePx: Int = 512): Bitmap? {
    if (content.isBlank() || sizePx <= 0) return null
    return runCatching {
        val hints = mapOf(
            EncodeHintType.MARGIN to 2,
            EncodeHintType.CHARACTER_SET to "UTF-8"
        )
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val width = matrix.width
        val height = matrix.height
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            val rowOffset = y * width
            for (x in 0 until width) {
                pixels[rowOffset + x] = if (matrix[x, y]) Color.BLACK else Color.WHITE
            }
        }
        createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, width, 0, 0, width, height)
        }
    }.getOrNull()
}
