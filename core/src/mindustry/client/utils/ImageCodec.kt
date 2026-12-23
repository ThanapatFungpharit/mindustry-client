// Encoding, decoding and pasting images.
@file:JvmMultifileClass
@file:JvmName("ClientUtils")

package mindustry.client.utils

import arc.graphics.*
import arc.util.*
import mindustry.Vars.*
import mindustry.client.*
import mindustry.ui.fragments.ChatFragment.*
import java.io.*
import java.net.*
import java.nio.*
import java.util.*
import java.util.zip.*

fun pixmapFromClipboard(): Pixmap? {
    try {
        val tkClass = Class.forName("java.awt.Toolkit")
        val tk = tkClass.getMethod("getDefaultToolkit").invoke(null)

        val clipboard = tkClass.getMethod("getSystemClipboard").invoke(tk)
        val clipboardClass = Class.forName("java.awt.datatransfer.Clipboard")

        val content = clipboardClass.getMethod("getContents", Object::class.java)
            .invoke(clipboard, null)

        val flavorClass = Class.forName("java.awt.datatransfer.DataFlavor")
        val transferClass = Class.forName("java.awt.datatransfer.Transferable")
        val img = transferClass.getMethod("getTransferData", flavorClass)
            .invoke(content, flavorClass.getField("imageFlavor").get(null))

        val width = img::class.java.getMethod("getWidth").invoke(img) as Int
        val height = img::class.java.getMethod("getHeight").invoke(img) as Int

        val array = IntArray(width * height)

        img::class.java.getMethod(
            "getRGB",
            Int::class.java,
            Int::class.java,
            Int::class.java,
            Int::class.java,
            IntArray::class.java,
            Int::class.java,
            Int::class.java
        ).invoke(img, 0, 0, width, height, array, 0, width)

        val buffer = ByteBuffer.allocateDirect(4 * width * height)

        for (item in array) {
            buffer.put((item shr 16).toByte())
            buffer.put((item shr 8).toByte())
            buffer.put(item.toByte())
            buffer.put((item shr 24).toByte())
        }

        return Pixmap(buffer, width, height)
    } catch (e: Exception) {
        return null
    }
}

private val bytes = ByteArrayOutputStream()

fun compressImage(img: Pixmap): ByteArray {
    if (ClientVars.jpegQuality == 0f) {
        return compressImageAsPng(img)
    }
    try {
        val imgIO = Class.forName("javax.imageio.ImageIO")
        val writers =
            imgIO.getMethod("getImageWritersByFormatName", String::class.java).invoke(null, "jpeg") as Iterator<*>
        val writer = writers.next()
        val writerCls = Class.forName("javax.imageio.ImageWriter")
        bytes.reset()
        val memCacheOutCls = Class.forName("javax.imageio.stream.MemoryCacheImageOutputStream")
        val out = memCacheOutCls.getConstructor(OutputStream::class.java).newInstance(bytes)
        writerCls.getMethod("setOutput", Object::class.java).invoke(writer, out)

        val bufImCls = Class.forName("java.awt.image.BufferedImage")
        val im = bufImCls.getConstructor(Int::class.java, Int::class.java, Int::class.java)
            .newInstance(img.width, img.height, bufImCls.getField("TYPE_INT_RGB").get(null))

        val imArray = IntArray(img.width * img.height)
        for (x in 0 until img.width) {
            for (y in 0 until img.height) {
                val rgb = img[x, y]
                imArray[x + (y * img.width)] = (rgb ushr 8) or (rgb shl (32 - 8))
            }
        }
        bufImCls.getMethod(
            "setRGB",
            Int::class.java,
            Int::class.java,
            Int::class.java,
            Int::class.java,
            IntArray::class.java,
            Int::class.java,
            Int::class.java
        )
            .invoke(im, 0, 0, img.width, img.height, imArray, 0, img.width)

        val jpgParamCls = Class.forName("javax.imageio.plugins.jpeg.JPEGImageWriteParam")
        val param = jpgParamCls.getConstructor(Locale::class.java).newInstance(Locale.US)

        jpgParamCls.getMethod("setCompressionMode", Int::class.java)
            .invoke(param, Class.forName("javax.imageio.ImageWriteParam").getField("MODE_EXPLICIT").get(null))
        jpgParamCls.getMethod("setCompressionQuality", Float::class.java).invoke(param, ClientVars.jpegQuality)

        val imgTypeSpec = Class.forName("javax.imageio.ImageTypeSpecifier")
        val paramCls = Class.forName("javax.imageio.ImageWriteParam")

        val defMetadata = writerCls.getMethod("getDefaultImageMetadata", imgTypeSpec, paramCls)

        val renderedImg = Class.forName("java.awt.image.RenderedImage")
        val spec = imgTypeSpec.getMethod("createFromRenderedImage", renderedImg).invoke(null, im)

        val metadata = defMetadata.invoke(writer, spec, param)
        val metadataCls = Class.forName("javax.imageio.metadata.IIOMetadata")
        val iioimgCls = Class.forName("javax.imageio.IIOImage")

        val iioimg = iioimgCls.getConstructor(renderedImg, List::class.java, metadataCls)
            .newInstance(im, emptyList<Any>(), metadata)

        writerCls.getMethod("write", metadataCls, iioimgCls, paramCls).invoke(writer, metadata, iioimg, param)
        writerCls.getMethod("dispose").invoke(writer)
        memCacheOutCls.getMethod("flush").invoke(out)

        return bytes.toByteArray()
    } catch (e: ClassNotFoundException) {
        Log.err(e)
        return compressImageAsPng(img)
    }
}

fun compressImageAsPng(img: Pixmap): ByteArray {
    bytes.reset()
    val writer = PixmapIO.PngWriter() // FINISHME: Just initialize the writer once
    writer.setFlipY(false)
    writer.setCompression(Deflater.BEST_COMPRESSION)
    writer.write(bytes, img)
    writer.dispose()
    return bytes.toByteArray()
}

private val pngHeader = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
private val jpegHeader = byteArrayOf(0xFF.toByte(), 0xD8.toByte())

private fun ByteArray.startsWith(prefix: ByteArray, offset: Int, length: Int) = length >= prefix.size && prefix.indices.all { this[offset + it] == prefix[it] }

/** Reads the size of an image from the header. This feels like wizardry, I had to do too much googling for this.
 * @return (width, height), or null if the data is neither format, or the header is malformed. May be negative (png sizes unsigned int). */
private fun imageSize(array: ByteArray, offset: Int, length: Int): Pair<Int, Int>? {
    val buf = ByteBuffer.wrap(array, offset, length) // Big-endian, as are both formats
    runCatching { // Catch exceptions caused by malformed headers.
        if (array.startsWith(pngHeader, offset, length)) {
            buf.position(offset + pngHeader.size)
            val chunkLength = buf.int
            val chunkType = buf.int
            if (chunkLength != 13 || chunkType != 0x49484452) return null // IHDR chunk: length and type are always the same.
            return buf.int to buf.int // After the IHDR chunk label is the size of the image.
        }

        if (array.startsWith(jpegHeader, offset, length)) {
            buf.position(offset + jpegHeader.size)
            while (true) {
                if (buf.get().toUByte().toInt() != 0xFF) return null // All JPEG markers start with this byte
                var marker = buf.get().toUByte().toInt()
                while (marker == 0xFF) marker = buf.get().toUByte().toInt() // The marker may be repeated for padding reasons

                val segmentLength = buf.short.toUShort().toInt() // Includes the length field itself
                if (marker in 0xC0..0xC2) { // Baseline/extended/progressive type JPEG start of frame markers
                    buf.get() // Sample precision
                    val height = buf.short.toUShort().toInt()
                    val width = buf.short.toUShort().toInt()
                    return width to height
                }
                if (segmentLength < Short.SIZE_BYTES) return null // If we don't have another segment, we don't have a size anywhere.
                buf.position(buf.position() + segmentLength - Short.SIZE_BYTES) // Check the next segment as this was not the start of frame segment.
            }
        }
    }
    return null
}

/** Decodes only PNG or JPEG. Other formats or images above [maxPixels] are rejected before any memory is allocated. */
fun inflateUntrustedImage(array: ByteArray, offset: Int, length: Int, maxPixels: Int): Pixmap? {
    val (width, height) = imageSize(array, offset, length) ?: run { Log.err("Failed to decode image: Invalid PNG/JPEG"); return null }
    if (width <= 0 || height <= 0 || width.toLong() * height > maxPixels) {
        Log.err("Rejected @x@ image as it is too large (@/@)", width, height, width * height, maxPixels)
        return null
    }
    return try { Pixmap(array, offset, length) } catch (e: Exception) { Log.err("Failed to decode image", e); null }
}
