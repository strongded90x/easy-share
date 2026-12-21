package com.easyshare

import com.easyshare.net.ApkPart
import com.easyshare.net.Protocol
import com.easyshare.net.TransferApp
import com.easyshare.net.receiveExactly
import com.easyshare.util.appsCount
import com.easyshare.util.formatBytes
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProtocolTest {

    @Test
    fun manifestSurvivesTheRoundTrip() {
        val icon = byteArrayOf(1, 2, 3, 4)
        val apps = listOf(
            TransferApp(
                packageName = "org.example.reader",
                label = "Читалка",
                versionName = "2.1",
                versionCode = 2_100_000_000_123,
                minSdk = 26,
                parts = listOf(ApkPart("base.apk", 123), ApkPart("split_config.ru.apk", 45)),
                iconPng = icon,
            ),
        )
        val decoded = Protocol.decodeManifest(Protocol.encodeManifest(apps)).single()
        assertEquals("org.example.reader", decoded.packageName)
        assertEquals("Читалка", decoded.label)
        assertEquals(2_100_000_000_123, decoded.versionCode)
        assertEquals(26, decoded.minSdk)
        assertEquals(listOf(ApkPart("base.apk", 123), ApkPart("split_config.ru.apk", 45)), decoded.parts)
        assertEquals(168L, decoded.totalSize)
        assertArrayEquals(icon, decoded.iconPng)
    }

    @Test
    fun hostilePartNamesAreMadeSafeAndUnique() {
        val manifest = """
            {"apps":[{"package":"a.b","label":"x","parts":[
              {"name":"../../data/evil","size":1},
              {"name":"base.apk","size":1},
              {"name":"base.apk","size":1}
            ]}]}
        """.trimIndent().toByteArray()
        val names = Protocol.decodeManifest(manifest).single().parts.map { it.name }
        assertEquals("evil.apk", names[0])
        assertEquals("base.apk", names[1])
        assertEquals(3, names.toSet().size)
        assertTrue(names.all { it.endsWith(".apk") && '/' !in it })
    }

    @Test(expected = IOException::class)
    fun badPackageNameIsRejected() {
        Protocol.decodeManifest("""{"apps":[{"package":"../x","parts":[{"name":"base.apk","size":1}]}]}""".toByteArray())
    }

    @Test
    fun streamStaysInStepWhenWritingFails() {
        val data = ByteArray(10_000) { it.toByte() }
        val input = ByteArrayInputStream(data)
        val broken = object : OutputStream() {
            var written = 0
            override fun write(b: Int) = throw IOException("disk full")
            override fun write(b: ByteArray, off: Int, len: Int) {
                if (written > 0) throw IOException("disk full")
                written += len
            }
        }
        val error = receiveExactly(input, broken, 6_000, ByteArray(1024)) {}
        assertNotNull(error)
        // The next part starts exactly where it should.
        val next = ByteArrayOutputStream()
        receiveExactly(input, next, 4_000, ByteArray(1024)) {}
        assertArrayEquals(data.copyOfRange(6_000, 10_000), next.toByteArray())
    }

    @Test
    fun russianFormatting() {
        assertEquals("1 приложение", appsCount(1))
        assertEquals("3 приложения", appsCount(3))
        assertEquals("11 приложений", appsCount(11))
        assertEquals("22 приложения", appsCount(22))
        assertEquals("512 Б", formatBytes(512))
        assertTrue(formatBytes(5L * 1024 * 1024).endsWith("МБ"))
    }
}
