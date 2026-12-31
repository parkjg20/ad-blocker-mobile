package io.github.parkjg20.adblocker

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DnsPacketTest {
    private fun dnsQuery(name: String, type: Int): ByteArray {
        val header = byteArrayOf(0x12, 0x34, 0x01, 0x00, 0, 1, 0, 0, 0, 0, 0, 0)
        val labels = name.split('.').flatMap { listOf(it.length.toByte()) + it.toByteArray().toList() }
        return header + labels.toByteArray() + byteArrayOf(0, 0, type.toByte(), 0, 1)
    }

    private fun u16(b: ByteArray, i: Int) = ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)

    private fun ipUdp(dns: ByteArray, dstPort: Int = 53, protocol: Int = 17): ByteArray {
        val udpLength = 8 + dns.size
        val packet = ByteArray(20 + udpLength)
        packet[0] = 0x45
        packet[2] = (packet.size shr 8).toByte(); packet[3] = packet.size.toByte()
        packet[9] = protocol.toByte()
        byteArrayOf(10, 111, 222.toByte(), 1).copyInto(packet, 12)
        byteArrayOf(10, 111, 222.toByte(), 2).copyInto(packet, 16)
        packet[20] = 0xC3.toByte(); packet[21] = 0x50 // source port 50000
        packet[22] = (dstPort shr 8).toByte(); packet[23] = dstPort.toByte()
        packet[24] = (udpLength shr 8).toByte(); packet[25] = udpLength.toByte()
        dns.copyInto(packet, 28)
        return packet
    }

    @Test
    fun parsesDnsQueryFromIpPacket() {
        val dns = dnsQuery("Ads.Example.com", 1)
        val packet = ipUdp(dns)
        // The read buffer is larger than the packet.
        packet[6] = 0x40 // don't-fragment is not a fragment
        val query = DnsPacket.parseUdpQuery(packet + ByteArray(100), packet.size)!!
        assertEquals(50000, query.srcPort)
        assertArrayEquals(dns, query.dns)
        val question = DnsPacket.parseQuestion(query.dns)!!
        assertEquals("ads.example.com", question.name)
        assertEquals(1, question.type)
        assertEquals(dns.size, question.end)
    }

    @Test
    fun ignoresPacketsThatAreNotWholeDnsQueriesOverUdp() {
        val dns = dnsQuery("example.com", 1)
        val size = 20 + 8 + dns.size
        assertNull(DnsPacket.parseUdpQuery(ipUdp(dns, dstPort = 443), size))
        assertNull(DnsPacket.parseUdpQuery(ipUdp(dns, protocol = 6), size))
        assertNull(DnsPacket.parseUdpQuery(ByteArray(10), 10))
        // Fewer bytes were read than the IP header claims.
        assertNull(DnsPacket.parseUdpQuery(ipUdp(dns), size - 1))
        // The UDP length runs past the IP total length.
        assertNull(DnsPacket.parseUdpQuery(ipUdp(dns).also { it[25]++ }, size))
        // The UDP length stops short of the IP payload.
        assertNull(DnsPacket.parseUdpQuery(ipUdp(dns).also { it[25]-- }, size))
        // Total length 0.
        assertNull(DnsPacket.parseUdpQuery(ipUdp(dns).also { it[2] = 0; it[3] = 0 }, size))
        // A first fragment (more-fragments flag) and a later one (offset 1).
        assertNull(DnsPacket.parseUdpQuery(ipUdp(dns).also { it[6] = 0x20 }, size))
        assertNull(DnsPacket.parseUdpQuery(ipUdp(dns).also { it[7] = 1 }, size))
        // Too short to hold a DNS header.
        assertNull(DnsPacket.parseUdpQuery(ipUdp(ByteArray(4)), 32))
    }

    @Test
    fun rejectsQuestionsItCannotAnswer() {
        assertNull(DnsPacket.parseQuestion(ByteArray(5)))
        assertNull(DnsPacket.parseQuestion(dnsQuery("example.com", 1).copyOf(20)))
        val query = dnsQuery("example.com", 1)
        assertNull(DnsPacket.parseQuestion(query.clone().also { it[12] = 0xC0.toByte() })) // compressed name
        assertNull(DnsPacket.parseQuestion(query.clone().also { it[2] = 0x81.toByte() })) // a response
        assertNull(DnsPacket.parseQuestion(query.clone().also { it[2] = 0x28 })) // opcode 5 (update)
        assertNull(DnsPacket.parseQuestion(query.clone().also { it[5] = 2 })) // two questions
        assertNull(DnsPacket.parseQuestion(query.clone().also { it[it.size - 1] = 3 })) // class CHAOS
    }

    @Test
    fun blockedAddressQueriesGetTheUnspecifiedAddress() {
        for ((type, addressLength) in listOf(1 to 4, 28 to 16)) {
            val dns = dnsQuery("ads.example.com", type)
            val response = DnsPacket.blockedResponse(dns, DnsPacket.parseQuestion(dns)!!)
            assertEquals(0x1234, u16(response, 0)) // same transaction id
            assertEquals(0x8180, u16(response, 2)) // response, recursion desired and available, no error
            assertEquals(1, u16(response, 4)) // one question
            assertEquals(1, u16(response, 6)) // one answer
            assertEquals(dns.size + 12 + addressLength, response.size)
            val answer = dns.size
            assertEquals(0xC00C, u16(response, answer)) // name: pointer to the question
            assertEquals(type, u16(response, answer + 2))
            assertEquals(60, u16(response, answer + 8)) // TTL
            assertEquals(addressLength, u16(response, answer + 10))
            assertArrayEquals(ByteArray(addressLength), response.copyOfRange(answer + 12, response.size))
        }
    }

    @Test
    fun otherBlockedRecordTypesGetAnEmptyAnswer() {
        val dns = dnsQuery("ads.example.com", 65) // HTTPS record, which browsers ask for
        val response = DnsPacket.blockedResponse(dns, DnsPacket.parseQuestion(dns)!!)
        assertEquals(dns.size, response.size)
        assertEquals(0, u16(response, 6))
    }

    @Test
    fun blockedResponseDropsRecordsAfterTheQuestion() {
        val dns = dnsQuery("ads.example.com", 1)
        val withEdns = dns + ByteArray(11).also { it[2] = 41 } // an OPT record
        withEdns[11] = 1 // one additional record
        val response = DnsPacket.blockedResponse(withEdns, DnsPacket.parseQuestion(withEdns)!!)
        assertEquals(dns.size + 16, response.size)
        assertEquals(0, u16(response, 10))
    }

    @Test
    fun responseGoesBackToTheSender() {
        val dns = dnsQuery("example.com", 1)
        val request = ipUdp(dns)
        val query = DnsPacket.parseUdpQuery(request, request.size)!!
        val packet = DnsPacket.wrapResponse(query, dns)

        assertEquals(20 + 8 + dns.size, packet.size)
        assertEquals(packet.size, u16(packet, 2))
        assertArrayEquals(request.copyOfRange(16, 20), packet.copyOfRange(12, 16))
        assertArrayEquals(request.copyOfRange(12, 16), packet.copyOfRange(16, 20))
        assertEquals(53, u16(packet, 20))
        assertEquals(50000, u16(packet, 22))
        assertEquals(8 + dns.size, u16(packet, 24))
        assertArrayEquals(dns, packet.copyOfRange(28, packet.size))

        var sum = 0
        for (i in 0 until 20 step 2) sum += u16(packet, i)
        while (sum shr 16 != 0) sum = (sum and 0xFFFF) + (sum shr 16)
        assertEquals(0xFFFF, sum) // a valid IPv4 header checksum
    }
}
