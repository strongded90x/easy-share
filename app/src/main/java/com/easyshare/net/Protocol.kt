package com.easyshare.net

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** One APK file of an app (base.apk or a split). */
data class ApkPart(val name: String, val size: Long)

/** An app as described in the transfer manifest. */
class TransferApp(
    val packageName: String,
    val label: String,
    val versionName: String,
    val versionCode: Long,
    val minSdk: Int,
    val parts: List<ApkPart>,
    val iconPng: ByteArray?,
) {
    val totalSize: Long = parts.sumOf { it.size }
}

/**
 * Wire format, over one TCP connection (all numbers big-endian):
 *
 * sender   → MAGIC:int, VERSION:int, senderName:UTF, manifestLength:int, manifest:JSON bytes
 * receiver → response:byte (ACCEPT / REJECT / BUSY / BAD_VERSION)
 *            if ACCEPT: count:int, then one byte per app: 1 = send it, 0 = skip it
 * sender   → for every wanted app, in manifest order, the raw bytes of each of its parts
 *            (sizes are those of the manifest)
 * receiver → RECEIVED_ALL:byte once every byte has arrived
 *
 * The APK bytes are written straight into an Android install session on the receiver,
 * so no APK file is ever saved to shared storage on either device.
 */
object Protocol {
    const val SERVICE_TYPE = "_easyshare._tcp"
    const val DEFAULT_PORT = 47321
    const val MAGIC = 0x45534831 // "ESH1"
    const val VERSION = 1
    const val MAX_MANIFEST_BYTES = 32 * 1024 * 1024

    const val RESPONSE_REJECT = 0
    const val RESPONSE_ACCEPT = 1
    const val RESPONSE_BUSY = 2
    const val RESPONSE_BAD_VERSION = 3
    const val RECEIVED_ALL = 0x7E

    const val BUFFER_SIZE = 256 * 1024
    const val SOCKET_BUFFER = 1024 * 1024

    fun encodeManifest(apps: List<TransferApp>): ByteArray {
        val list = JSONArray()
        for (app in apps) {
            val parts = JSONArray()
            app.parts.forEach { parts.put(JSONObject().put("name", it.name).put("size", it.size)) }
            val entry = JSONObject()
                .put("package", app.packageName)
                .put("label", app.label)
                .put("versionName", app.versionName)
                .put("versionCode", app.versionCode)
                .put("minSdk", app.minSdk)
                .put("parts", parts)
            app.iconPng?.let { entry.put("icon", Base64.encodeToString(it, Base64.NO_WRAP)) }
            list.put(entry)
        }
        return JSONObject().put("apps", list).toString().toByteArray(Charsets.UTF_8)
    }

    fun decodeManifest(bytes: ByteArray): List<TransferApp> {
        val list = JSONObject(String(bytes, Charsets.UTF_8)).getJSONArray("apps")
        val apps = List(list.length()) { i -> decodeApp(list.getJSONObject(i)) }
        return apps.distinctBy { it.packageName }
    }

    private fun decodeApp(entry: JSONObject): TransferApp {
        val packageName = entry.getString("package")
        if (!PACKAGE_NAME.matches(packageName)) throw IOException("Некорректное имя пакета")
        val partsJson = entry.getJSONArray("parts")
        if (partsJson.length() == 0) throw IOException("Нет APK-файлов")
        val usedNames = HashSet<String>()
        val parts = List(partsJson.length()) { j ->
            val part = partsJson.getJSONObject(j)
            val size = part.getLong("size")
            if (size < 0) throw IOException("Некорректный размер файла")
            var name = safePartName(part.getString("name"), j)
            if (!usedNames.add(name)) name = "${j}_$name".also { usedNames.add(it) }
            ApkPart(name, size)
        }
        val icon = entry.optString("icon").takeIf { it.isNotEmpty() }?.let {
            runCatching { Base64.decode(it, Base64.DEFAULT) }.getOrNull()
        }
        return TransferApp(
            packageName = packageName,
            label = entry.optString("label").take(120).ifBlank { packageName },
            versionName = entry.optString("versionName").take(60),
            versionCode = entry.optLong("versionCode"),
            minSdk = entry.optInt("minSdk", 1),
            parts = parts,
            iconPng = icon,
        )
    }

    private fun safePartName(name: String, index: Int): String {
        val cleaned = name.substringAfterLast('/').replace(UNSAFE_CHARS, "_").take(100)
        val base = cleaned.ifBlank { "part$index" }
        return if (base.endsWith(".apk")) base else "$base.apk"
    }

    private val PACKAGE_NAME = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")
    private val UNSAFE_CHARS = Regex("[^A-Za-z0-9._-]")
}

/** The APK on disk no longer matches what was announced (the app was updated or removed meanwhile). */
class ApkChangedException : IOException("Файл приложения изменился во время отправки")

/** Copies exactly [size] bytes; any read or write failure is thrown. */
inline fun copyExactly(
    input: InputStream,
    output: OutputStream,
    size: Long,
    buffer: ByteArray,
    onBytes: (Int) -> Unit,
) {
    var remaining = size
    while (remaining > 0) {
        val n = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
        if (n < 0) throw ApkChangedException()
        output.write(buffer, 0, n)
        remaining -= n
        onBytes(n)
    }
}

/**
 * Reads exactly [size] bytes from the network. They go to [output] until it fails; after that the
 * remaining bytes are read and dropped so the connection stays in step. Returns the write failure,
 * if any. Read failures (a broken connection) are thrown.
 */
inline fun receiveExactly(
    input: InputStream,
    output: OutputStream?,
    size: Long,
    buffer: ByteArray,
    onBytes: (Int) -> Unit,
): IOException? {
    var remaining = size
    var sink = output
    var writeError: IOException? = null
    while (remaining > 0) {
        val n = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
        if (n < 0) throw EOFException("Соединение закрыто отправителем")
        if (sink != null) {
            try {
                sink.write(buffer, 0, n)
            } catch (e: IOException) {
                writeError = e
                sink = null
            }
        }
        remaining -= n
        onBytes(n)
    }
    return writeError
}
