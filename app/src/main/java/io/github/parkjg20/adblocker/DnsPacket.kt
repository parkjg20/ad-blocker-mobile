package io.github.parkjg20.adblocker

/** IPv4/UDP DNS packets as they appear on the VPN interface. */
object DnsPacket {
    private const val IP_HEADER = 20
    private const val UDP_HEADER = 8
    private const val DNS_HEADER = 12
    private const val TYPE_A = 1
    private const val TYPE_AAAA = 28
    private const val CLASS_IN = 1

    class Query(
        val srcIp: ByteArray,
        val dstIp: ByteArray,
        val srcPort: Int,
        val dstPort: Int,
        val dns: ByteArray,
    )

    class Question(val name: String, val type: Int, val end: Int)

    /** Returns the DNS query carried by [packet], or null if it is not IPv4 UDP to port 53. */
    fun parseUdpQuery(packet: ByteArray, length: Int): Query? {
        if (length < IP_HEADER || u8(packet, 0) shr 4 != 4) return null
        val ipHeader = (u8(packet, 0) and 0x0F) * 4
        if (ipHeader < IP_HEADER || u8(packet, 9) != 17) return null
        // A fragment (more-fragments flag or a non-zero offset) does not hold a whole datagram.
        if (u16(packet, 6) and 0x3FFF != 0) return null
        val totalLength = u16(packet, 2)
        if (totalLength > length || totalLength < ipHeader + UDP_HEADER + DNS_HEADER) return null
        val udpLength = u16(packet, ipHeader + 4)
        if (ipHeader + udpLength != totalLength) return null
        val dstPort = u16(packet, ipHeader + 2)
        if (dstPort != 53) return null
        return Query(
            srcIp = packet.copyOfRange(12, 16),
            dstIp = packet.copyOfRange(16, 20),
            srcPort = u16(packet, ipHeader),
            dstPort = dstPort,
            dns = packet.copyOfRange(ipHeader + UDP_HEADER, ipHeader + udpLength),
        )
    }

    /** Reads the question of a standard one-question, class IN query; null for anything else. */
    fun parseQuestion(dns: ByteArray): Question? {
        if (dns.size < DNS_HEADER || u16(dns, 4) != 1) return null
        if (u8(dns, 2) and 0xF8 != 0) return null // a response, or not a standard query
        val name = StringBuilder()
        var pos = DNS_HEADER
        while (true) {
            if (pos >= dns.size) return null
            val labelLength = u8(dns, pos)
            pos++
            if (labelLength == 0) break
            // Names in a question are never compressed.
            if (labelLength > 63 || pos + labelLength > dns.size) return null
            if (name.isNotEmpty()) name.append('.')
            for (i in 0 until labelLength) name.append((u8(dns, pos + i)).toChar().lowercaseChar())
            pos += labelLength
        }
        if (pos + 4 > dns.size || u16(dns, pos + 2) != CLASS_IN) return null
        return Question(name.toString(), u16(dns, pos), pos + 4)
    }

    /**
     * Answers [question] with the unspecified address (0.0.0.0 or ::) so the app fails fast.
     * Other record types get an empty answer.
     */
    fun blockedResponse(dns: ByteArray, question: Question): ByteArray {
        val addressLength = when (question.type) {
            TYPE_A -> 4
            TYPE_AAAA -> 16
            else -> 0
        }
        val answer = if (addressLength == 0) ByteArray(0) else ByteArray(12 + addressLength).also {
            it[0] = 0xC0.toByte(); it[1] = DNS_HEADER.toByte() // pointer to the question name
            put16(it, 2, question.type)
            put16(it, 4, CLASS_IN)
            put16(it, 8, 60) // TTL, low 16 bits
            put16(it, 10, addressLength)
        }
        val response = dns.copyOf(question.end) + answer
        // QR=1, keep opcode and RD; RA=1, rcode 0.
        response[2] = (0x80 or (u8(dns, 2) and 0x79)).toByte()
        response[3] = 0x80.toByte()
        put16(response, 4, 1)
        put16(response, 6, if (addressLength == 0) 0 else 1)
        put16(response, 8, 0)
        put16(response, 10, 0)
        return response
    }

    /** Wraps a DNS response in IPv4/UDP headers addressed back to the sender of [query]. */
    fun wrapResponse(query: Query, dns: ByteArray): ByteArray {
        val udpLength = UDP_HEADER + dns.size
        val packet = ByteArray(IP_HEADER + udpLength)
        packet[0] = 0x45
        put16(packet, 2, packet.size)
        packet[8] = 64 // TTL
        packet[9] = 17 // UDP
        query.dstIp.copyInto(packet, 12)
        query.srcIp.copyInto(packet, 16)
        put16(packet, 10, ipChecksum(packet))
        put16(packet, IP_HEADER, query.dstPort)
        put16(packet, IP_HEADER + 2, query.srcPort)
        put16(packet, IP_HEADER + 4, udpLength)
        // UDP checksum stays 0: optional over IPv4.
        dns.copyInto(packet, IP_HEADER + UDP_HEADER)
        return packet
    }

    private fun ipChecksum(packet: ByteArray): Int {
        var sum = 0
        for (i in 0 until IP_HEADER step 2) sum += u16(packet, i)
        while (sum shr 16 != 0) sum = (sum and 0xFFFF) + (sum shr 16)
        return sum.inv() and 0xFFFF
    }

    private fun u8(b: ByteArray, i: Int) = b[i].toInt() and 0xFF
    private fun u16(b: ByteArray, i: Int) = (u8(b, i) shl 8) or u8(b, i + 1)
    private fun put16(b: ByteArray, i: Int, v: Int) {
        b[i] = (v shr 8).toByte()
        b[i + 1] = v.toByte()
    }
}
