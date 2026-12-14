package com.wisperno.phone.link

/**
 * What the laptop's pairing QR code holds: "WPL1:" + base64url(JSON {v, n, h, p, d, k}).
 * n = laptop name, h = addresses to try (Tailscale IP, MagicDNS name), p = port,
 * d = this phone's device id on the laptop, k = the 32-byte pairing key (base64url).
 */
data class PairingInfo(
    val laptopName: String,
    val hosts: List<String>,
    val port: Int,
    val deviceId: String,
    val key: ByteArray,
) {
    companion object {
        const val PREFIX = "WPL1:"

        fun parse(text: String): PairingInfo {
            val t = text.trim().replace("\\s".toRegex(), "")
            if (!t.startsWith(PREFIX)) throw IllegalArgumentException("That isn't a Wisperno pairing code.")
            val obj = try {
                MiniJson.parseObject(String(LinkCrypto.b64d(t.substring(PREFIX.length)), Charsets.UTF_8))
            } catch (e: Exception) {
                throw IllegalArgumentException("The pairing code is damaged. Try scanning it again.")
            }
            val v = (obj["v"] as? Number)?.toInt() ?: 0
            if (v != LinkCrypto.PROTOCOL_VERSION) throw IllegalArgumentException("This code is from a newer Phone Link. Update the app.")
            val hosts = (obj["h"] as? List<*>)?.mapNotNull { (it as? String)?.takeIf { s -> s.isNotBlank() } } ?: emptyList()
            val key = LinkCrypto.b64d(obj.str("k"))
            val deviceId = obj.str("d")
            val port = (obj["p"] as? Number)?.toInt() ?: 0
            if (hosts.isEmpty() || key.size != 32 || deviceId.isEmpty() || port !in 1..65535)
                throw IllegalArgumentException("The pairing code is incomplete.")
            return PairingInfo(obj.str("n", "Laptop"), hosts, port, deviceId, key)
        }
    }

    override fun equals(other: Any?): Boolean =
        other is PairingInfo && laptopName == other.laptopName && hosts == other.hosts && port == other.port &&
            deviceId == other.deviceId && key.contentEquals(other.key)

    override fun hashCode(): Int = deviceId.hashCode()
}
