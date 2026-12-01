package com.example

import com.example.network.NetworkUtils
import com.example.network.TlsCertManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class TlsCertManagerTest {

    @Test
    fun selfSignedTlsServerSocketFactoryInitializesCleanly() {
        val factory = TlsCertManager.getServerSslSocketFactory("LocalPulse Test")
        assertNotNull(factory)
        val sslContext = TlsCertManager.getLanClientSslContext()
        assertNotNull(sslContext)
    }

    @Test
    fun quickHashIsDeterministicAndDetectsTailChanges() {
        val payloadA = ByteArray(200_000) { (it % 251).toByte() }
        val payloadB = payloadA.copyOf()
        payloadB[payloadB.lastIndex] = (payloadB[payloadB.lastIndex].toInt() xor 0xFF).toByte()

        val hashA1 = NetworkUtils.computeQuickHash(payloadA)
        val hashA2 = NetworkUtils.computeQuickHash(payloadA)
        val hashB = NetworkUtils.computeQuickHash(payloadB)

        assertEquals(hashA1, hashA2)
        assertNotEquals(hashA1, hashB)
    }
}
