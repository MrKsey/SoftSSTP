package vn.unlimit.softether.model

import android.os.Parcel
import android.os.Parcelable

/**
 * Authentication method for SoftEther VPN connection
 */
enum class AuthMethod {
    AUTO,           // Auto-detect: password if non-empty, else anonymous
    ANONYMOUS,      // Anonymous authentication (no password)
    PASSWORD,       // Hashed password authentication (CLIENT_AUTHTYPE_PASSWORD)
    PLAIN_PASSWORD  // Plain text password for RADIUS authentication (CLIENT_AUTHTYPE_PLAIN_PASSWORD)
}

/**
 * Configuration for SoftEther VPN connection
 */
data class ConnectionConfig(
    val serverHost: String,
    val serverPort: Int = 443,
    val username: String,
    val password: String,
    val virtualHub: String = "VPN",
    val sessionName: String = "SoftEther VPN",
    val localAddress: String = "10.21.0.2",
    val prefixLength: Int = 24,
    val dnsServer: String = "8.8.8.8",
    val secondaryDnsServer: String = "8.8.4.4",
    val mtu: Int = 1500,
    val routes: List<Route> = listOf(Route("0.0.0.0", 0)), // Default route all traffic
    val localAddressV6: String = "",
    val prefixLengthV6: Int = 128,
    val dnsServerV6: String = "2001:4860:4860::8888",
    val routesV6: List<Route> = listOf(Route("::", 0)),
    val excludedApps: List<String> = emptyList(), // Apps excluded from VPN (bypass VPN tunnel)
    // Apps allowed to use the VPN tunnel (split tunnelling, allow-list). When
    // non-empty it takes precedence over [excludedApps], mirroring the Android
    // builder rule that allowed and disallowed applications cannot be mixed.
    val allowedApps: List<String> = emptyList(),
    val isMetered: Boolean = false,
    val useTcp: Boolean = true,
    val useUdp: Boolean = false,
    val udpPort: Int = 0, // SoftEther UDP port (seUdpPort); enables the direct R-UDP stage
    val udpOnly: Boolean = false, // seTcpPort <= 0; skips the doomed direct-TCP attempt
    val connectTimeoutMs: Int = 30000,
    val keepAliveIntervalMs: Int = 60000,
    val country: String = "",
    val isL2TPSupport: Boolean = false,
    val isSSTPSupport: Boolean = false,
    val authMethod: AuthMethod = AuthMethod.AUTO,
    val clientProductName: String = "VPN Gate Connector",
    val clientVersion: String = "1.0.0",
    val clientBuild: Int = 1,
    // Optional client MAC address ("AA:BB:CC:DD:EE:FF"). When empty the native
    // side derives a stable MAC from the server identity.
    val clientMac: String = "",
    // SoftEther session options (Windows-client equivalents). maxConnections is
    // the number of TCP connections (1-8); establishIntervalMs is the delay
    // between additional-connection attempts; useEncrypt / useCompress / qos are
    // the login-PACK request flags.
    val maxConnections: Int = 4,
    val establishIntervalMs: Int = 1000,
    val useEncrypt: Boolean = true,
    val useCompress: Boolean = false,
    val qos: Boolean = true,
    // Energy saving: raises the native receive-loop idle wait and slows the
    // per-second housekeeping cycles, so an idle tunnel wakes the CPU less
    // often. Data still arrives at once (poll() returns on the first byte).
    val powerSaving: Boolean = false,
    // Automatic reconnection after a drop, mirroring the profile's
    // "Reconnection" section. When disabled, a dropped tunnel is reported as
    // an error instead of being rebuilt.
    val reconnectionEnabled: Boolean = false,
    val reconnectionCount: Int = 3,
    val reconnectionInterval: Int = 10,
    // Verify the server TLS certificate chain against the system CA store and
    // optional imported CAs. Off by default: public VPN Gate servers usually use
    // self-signed certificates, so enabling it breaks connections to them.
    val verifyCert: Boolean = false,
    // Verify that the certificate matches the connected hostname/IP. Independent
    // of verifyCert, mirroring the SSTP profile option.
    val verifyHost: Boolean = false,
    // TLS version selection: AUTO (TLS 1.0-1.3), TLSv1, TLSv1_1, TLSv1_2, TLSv1_3.
    val sslVersion: String = "AUTO",
    // Override the TLS SNI sent during the handshake.
    val useCustomSni: Boolean = false,
    val customSni: String = "",
    // Ask the server for DNS servers via DHCP. When false only the profile DNS
    // (dnsServer / secondaryDnsServer) is used.
    val requestDns: Boolean = true,
    // True when dnsServer is a user-chosen resolver (Custom DNS in the profile).
    val useCustomDns: Boolean = false,
    // Enable the IPv6 ULA address, DNS and default route on the tunnel.
    val ipv6Enabled: Boolean = true,
    // Extra PEM CA directory imported through the shared Add Certificate flow.
    val caDir: String = ""
) : Parcelable {

    constructor(parcel: Parcel) : this(
        serverHost = parcel.readString() ?: "",
        serverPort = parcel.readInt(),
        username = parcel.readString() ?: "",
        password = parcel.readString() ?: "",
        virtualHub = parcel.readString() ?: "VPN",
        sessionName = parcel.readString() ?: "SoftEther VPN",
        localAddress = parcel.readString() ?: "10.21.0.2",
        prefixLength = parcel.readInt(),
        dnsServer = parcel.readString() ?: "8.8.8.8",
        secondaryDnsServer = parcel.readString() ?: "8.8.4.4",
        mtu = parcel.readInt(),
        routes = parcel.createTypedArrayList(Route.CREATOR) ?: listOf(Route("0.0.0.0", 0)),
        localAddressV6 = parcel.readString() ?: "",
        prefixLengthV6 = parcel.readInt(),
        dnsServerV6 = parcel.readString() ?: "2001:4860:4860::8888",
        routesV6 = parcel.createTypedArrayList(Route.CREATOR) ?: listOf(Route("::", 0)),
        excludedApps = parcel.createStringArrayList() ?: emptyList(),
        allowedApps = parcel.createStringArrayList() ?: emptyList(),
        isMetered = parcel.readByte() != 0.toByte(),
        useTcp = parcel.readByte() != 0.toByte(),
        useUdp = parcel.readByte() != 0.toByte(),
        udpPort = parcel.readInt(),
        udpOnly = parcel.readByte() != 0.toByte(),
        connectTimeoutMs = parcel.readInt(),
        keepAliveIntervalMs = parcel.readInt(),
        country = parcel.readString() ?: "",
        isL2TPSupport = parcel.readByte() != 0.toByte(),
        isSSTPSupport = parcel.readByte() != 0.toByte(),
        authMethod = AuthMethod.valueOf(parcel.readString() ?: AuthMethod.AUTO.name),
        clientProductName = parcel.readString() ?: "VPN Gate Connector",
        clientVersion = parcel.readString() ?: "1.0.0",
        clientBuild = parcel.readInt(),
        clientMac = parcel.readString() ?: "",
        maxConnections = parcel.readInt(),
        establishIntervalMs = parcel.readInt(),
        useEncrypt = parcel.readByte() != 0.toByte(),
        useCompress = parcel.readByte() != 0.toByte(),
        qos = parcel.readByte() != 0.toByte(),
        powerSaving = parcel.readByte() != 0.toByte(),
        reconnectionEnabled = parcel.readByte() != 0.toByte(),
        reconnectionCount = parcel.readInt(),
        reconnectionInterval = parcel.readInt(),
        verifyCert = parcel.readByte() != 0.toByte(),
        verifyHost = parcel.readByte() != 0.toByte(),
        sslVersion = parcel.readString() ?: "AUTO",
        useCustomSni = parcel.readByte() != 0.toByte(),
        customSni = parcel.readString() ?: "",
        requestDns = parcel.readByte() != 0.toByte(),
        useCustomDns = parcel.readByte() != 0.toByte(),
        ipv6Enabled = parcel.readByte() != 0.toByte(),
        caDir = parcel.readString() ?: ""
    )

    override fun writeToParcel(parcel: Parcel, flags: Int) {
        parcel.writeString(serverHost)
        parcel.writeInt(serverPort)
        parcel.writeString(username)
        parcel.writeString(password)
        parcel.writeString(virtualHub)
        parcel.writeString(sessionName)
        parcel.writeString(localAddress)
        parcel.writeInt(prefixLength)
        parcel.writeString(dnsServer)
        parcel.writeString(secondaryDnsServer)
        parcel.writeInt(mtu)
        parcel.writeTypedList(routes)
        parcel.writeString(localAddressV6)
        parcel.writeInt(prefixLengthV6)
        parcel.writeString(dnsServerV6)
        parcel.writeTypedList(routesV6)
        parcel.writeStringList(excludedApps)
        parcel.writeStringList(allowedApps)
        parcel.writeByte(if (isMetered) 1 else 0)
        parcel.writeByte(if (useTcp) 1 else 0)
        parcel.writeByte(if (useUdp) 1 else 0)
        parcel.writeInt(udpPort)
        parcel.writeByte(if (udpOnly) 1 else 0)
        parcel.writeInt(connectTimeoutMs)
        parcel.writeInt(keepAliveIntervalMs)
        parcel.writeString(country)
        parcel.writeByte(if (isL2TPSupport) 1 else 0)
        parcel.writeByte(if (isSSTPSupport) 1 else 0)
        parcel.writeString(authMethod.name)
        parcel.writeString(clientProductName)
        parcel.writeString(clientVersion)
        parcel.writeInt(clientBuild)
        parcel.writeString(clientMac)
        parcel.writeInt(maxConnections)
        parcel.writeInt(establishIntervalMs)
        parcel.writeByte(if (useEncrypt) 1 else 0)
        parcel.writeByte(if (useCompress) 1 else 0)
        parcel.writeByte(if (qos) 1 else 0)
        parcel.writeByte(if (powerSaving) 1 else 0)
        parcel.writeByte(if (reconnectionEnabled) 1 else 0)
        parcel.writeInt(reconnectionCount)
        parcel.writeInt(reconnectionInterval)
        parcel.writeByte(if (verifyCert) 1 else 0)
        parcel.writeByte(if (verifyHost) 1 else 0)
        parcel.writeString(sslVersion)
        parcel.writeByte(if (useCustomSni) 1 else 0)
        parcel.writeString(customSni)
        parcel.writeByte(if (requestDns) 1 else 0)
        parcel.writeByte(if (useCustomDns) 1 else 0)
        parcel.writeByte(if (ipv6Enabled) 1 else 0)
        parcel.writeString(caDir)
    }

    override fun describeContents(): Int = 0

    companion object CREATOR : Parcelable.Creator<ConnectionConfig> {
        override fun createFromParcel(parcel: Parcel): ConnectionConfig {
            return ConnectionConfig(parcel)
        }

        override fun newArray(size: Int): Array<ConnectionConfig?> {
            return arrayOfNulls(size)
        }
    }
}

/**
 * Route configuration for VPN tunnel
 */
data class Route(
    val address: String,
    val prefixLength: Int
) : Parcelable {

    constructor(parcel: Parcel) : this(
        address = parcel.readString() ?: "",
        prefixLength = parcel.readInt()
    )

    override fun writeToParcel(parcel: Parcel, flags: Int) {
        parcel.writeString(address)
        parcel.writeInt(prefixLength)
    }

    override fun describeContents(): Int = 0

    companion object CREATOR : Parcelable.Creator<Route> {
        override fun createFromParcel(parcel: Parcel): Route {
            return Route(parcel)
        }

        override fun newArray(size: Int): Array<Route?> {
            return arrayOfNulls(size)
        }
    }
}

/**
 * Server information from VPNGate or other sources
 */
data class ServerInfo(
    val ip: String,
    val port: Int,
    val hostname: String = "",
    val country: String = "",
    val score: Int = 0,
    val ping: Int = 0,
    val speed: Long = 0,
    val sessionCount: Int = 0,
    val uptime: Long = 0,
    val operator: String = "",
    val message: String = "",
    val supportsSoftEther: Boolean = true
)

/**
 * Connection state enumeration
 */
enum class ConnectionState {
    DISCONNECTED,
    CONNECTING,
    TLS_HANDSHAKE,
    PROTOCOL_HANDSHAKE,
    AUTHENTICATING,
    SESSION_SETUP,
    CONNECTED,
    DISCONNECTING,
    ERROR
}
