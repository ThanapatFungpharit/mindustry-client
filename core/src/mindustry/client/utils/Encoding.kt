// Turning values into bytes or text and back, and compressing them.
@file:JvmMultifileClass
@file:JvmName("ClientUtils")

package mindustry.client.utils

import arc.util.serialization.*
import mindustry.Vars.*
import mindustry.client.communication.*
import java.io.*
import java.net.*
import java.nio.*
import java.time.*
import java.util.zip.*

fun ByteBuffer.remainingBytes(): ByteArray {
    return bytes(remaining())
}

fun ByteBuffer.bytes(num: Int): ByteArray {
    val bytes = ByteArray(num)
    get(bytes)
    return bytes
}

fun ByteArray.base64(): String = Base64Coder.encode(this).concatToString()

fun String.base64(): ByteArray? = try { Base64Coder.decode(this) } catch (e: IllegalArgumentException) { null }

fun Int.toBytes() = byteArrayOf((this shr 24).toByte(), (this shr 16).toByte(), (this shr 8).toByte(), (this).toByte())

fun Short.toBytes() = byteArrayOf((toInt() shr 8).toByte(), (this).toByte())

fun Long.toBytes() = byteArrayOf((this shr 56).toByte(), (this shr 48).toByte(), (this shr 40).toByte(), (this shr 32).toByte(), (this shr 24).toByte(), (this shr 16).toByte(), (this shr 8).toByte(), (this).toByte())

fun ByteArray.base32768(): String = Base32768Coder.encode(this)

fun String.base32768(): ByteArray? = try { Base32768Coder.decode(this) } catch (e: IOException) { null }

fun ByteArray.buffer(): ByteBuffer = ByteBuffer.wrap(this)

object Compression {
    fun compress(input: ByteArray): ByteArray {
        val deflater = DeflaterInputStream(input.inputStream())
        val output = deflater.readBytes()
        deflater.close()
        return output
    }

    /** @throws IOException If inflated output exceeds [maxSize] */
    fun inflate(input: ByteArray, maxSize: Int = Int.MAX_VALUE): ByteArray {
        InflaterInputStream(input.inputStream()).use { inflater ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val read = inflater.read(buffer)
                if (read == -1) return output.toByteArray()
                if (output.size() + read > maxSize) throw IOException("Inflated data exceeds $maxSize bytes")
                output.write(buffer, 0, read)
            }
        }
    }
}

fun ByteArray.compress() = Compression.compress(this)

fun ByteArray.inflate(maxSize: Int = Int.MAX_VALUE) = Compression.inflate(this, maxSize)

fun <T> Iterable<T>.escape(escapement: T, vararg escape: T): List<T> {
    val output = mutableListOf<T>()
    for (item in this) {
        if (item in escape || item == escapement) {
            output.add(escapement)
        }
        output.add(item)
    }
    return output
}

fun <T> Iterable<T>.unescape(escapement: T, vararg escape: T): List<T> {
    val output = mutableListOf<T>()
    var previousWasEscapement = false
    for (item in this) {
        previousWasEscapement = when {
            previousWasEscapement -> {
                if (item in escape || item == escapement) {
                    output.add(item)
                }
                false
            }
            item == escapement -> {
                true
            }
            else -> {
                output.add(item)
                false
            }
        }
    }

    return output
}

fun ByteBuffer.putString(string: String) { putByteArray(string.encodeToByteArray()) }

val ByteBuffer.string get() = byteArray.decodeToString()

fun ByteBuffer.putByteArray(bytes: ByteArray) {
    putInt(bytes.size)
    put(bytes)
}

val ByteBuffer.byteArray get() = bytes(int)

fun ByteBuffer.putInstantSeconds(instant: Instant) { putLong(instant.epochSecond) }

val ByteBuffer.instant get() = long.toInstant()
