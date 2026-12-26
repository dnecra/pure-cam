package com.necra.purecam.core

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

/**
 * Pure Kotlin Android Motion Photo 1.0 (Google Camera Live Photo) muxer.
 *
 * Injects a standards-compliant XMP APP1 segment (supporting both Android Motion Photo 1.0
 * `Camera:MotionPhoto` + `Container:Directory` and legacy `GCamera:MicroVideo` attributes for
 * maximum gallery compatibility) right after EXIF, replacing any pre-existing XMP APP1 block so
 * hardware-encoded JPEGs never contain conflicting duplicate XMP segments, and tightly appends the
 * MP4 clip bytes at EOF.
 */
object MotionPhotoMuxer {

    private val EXIF_HEADER = "Exif\u0000\u0000".toByteArray(StandardCharsets.US_ASCII)
    private val XMP_NAMESPACE_HEADER = "http://ns.adobe.com/xap/1.0/\u0000"
        .toByteArray(StandardCharsets.US_ASCII)

    /**
     * Combines [jpegBytes] and [mp4Bytes] into a single Motion Photo JPEG container.
     * Returns [jpegBytes] unchanged if either input is invalid.
     */
    fun mux(
        jpegBytes: ByteArray,
        mp4Bytes: ByteArray,
        presentationTimestampUs: Long = 0L
    ): ByteArray {
        if (jpegBytes.size < 4 || mp4Bytes.isEmpty()) return jpegBytes
        if ((jpegBytes[0].toInt() and 0xFF) != 0xFF || (jpegBytes[1].toInt() and 0xFF) != 0xD8) {
            return jpegBytes
        }

        val xmpXml = buildXmpPacket(mp4Bytes.size, presentationTimestampUs)
        val xmpBytes = xmpXml.toByteArray(StandardCharsets.UTF_8)
        val segmentPayloadLen = XMP_NAMESPACE_HEADER.size + xmpBytes.size
        val segmentLengthField = segmentPayloadLen + 2
        if (segmentLengthField > 0xFFFF) return jpegBytes

        // Strip any pre-existing standard XMP APP1 segment so Google Photos' XMP parser always
        // reads our MotionPhoto XMP as the single primary XMP block.
        val cleaned = stripExistingXmpSegments(jpegBytes)
        val insertOffset = findInsertOffsetAfterExif(cleaned)

        val out = ByteArrayOutputStream(cleaned.size + segmentLengthField + 2 + mp4Bytes.size)
        out.write(cleaned, 0, insertOffset)
        // APP1 marker + big-endian length + XMP header + XML payload
        out.write(0xFF)
        out.write(0xE1)
        out.write((segmentLengthField shr 8) and 0xFF)
        out.write(segmentLengthField and 0xFF)
        out.write(XMP_NAMESPACE_HEADER)
        out.write(xmpBytes)
        // Remaining JPEG data through EOI (FF D9)
        out.write(cleaned, insertOffset, cleaned.size - insertOffset)
        // Tightly packed MP4 clip at the end of the container
        out.write(mp4Bytes)
        return out.toByteArray()
    }

    /** Builds the Motion Photo 1.0 + MicroVideo XMP RDF packet. */
    fun buildXmpPacket(mp4LengthBytes: Int, presentationTimestampUs: Long = 0L): String =
        """<x:xmpmeta xmlns:x="adobe:ns:meta/" x:xmptk="Adobe XMP Core 5.1.0-jc003">""" +
            """<rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">""" +
            """<rdf:Description rdf:about="" """ +
            """xmlns:Camera="http://ns.google.com/photos/1.0/camera/" """ +
            """xmlns:GCamera="http://ns.google.com/photos/1.0/camera/" """ +
            """xmlns:Container="http://ns.google.com/photos/1.0/container/" """ +
            """xmlns:Item="http://ns.google.com/photos/1.0/container/item/" """ +
            """Camera:MotionPhoto="1" """ +
            """Camera:MotionPhotoVersion="1" """ +
            """Camera:MotionPhotoPresentationTimestampUs="$presentationTimestampUs" """ +
            """GCamera:MicroVideo="1" """ +
            """GCamera:MicroVideoVersion="1" """ +
            """GCamera:MicroVideoOffset="$mp4LengthBytes" """ +
            """GCamera:MicroVideoPresentationTimestampUs="$presentationTimestampUs">""" +
            """<Container:Directory><rdf:Seq>""" +
            """<rdf:li rdf:parseType="Resource">""" +
            """<Container:Item Item:Mime="image/jpeg" Item:Semantic="Primary" Item:Length="0" Item:Padding="0"/>""" +
            """</rdf:li>""" +
            """<rdf:li rdf:parseType="Resource">""" +
            """<Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="$mp4LengthBytes" Item:Padding="0"/>""" +
            """</rdf:li>""" +
            """</rdf:Seq></Container:Directory>""" +
            """</rdf:Description></rdf:RDF></x:xmpmeta>"""

    private fun stripExistingXmpSegments(jpeg: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(jpeg.size)
        out.write(jpeg, 0, 2) // SOI
        var pos = 2
        var strippedAny = false
        while (pos + 4 <= jpeg.size) {
            if ((jpeg[pos].toInt() and 0xFF) != 0xFF) break
            val marker = jpeg[pos + 1].toInt() and 0xFF
            // Start of scan or EOI: copy remaining bytes verbatim.
            if (marker == 0xDA || marker == 0xD9) break
            if (marker == 0x01 || marker in 0xD0..0xD8) {
                out.write(jpeg, pos, 2)
                pos += 2
                continue
            }
            val len = ((jpeg[pos + 2].toInt() and 0xFF) shl 8) or (jpeg[pos + 3].toInt() and 0xFF)
            val segTotal = 2 + len
            if (len < 2 || pos + segTotal > jpeg.size) break

            val isXmpApp1 = marker == 0xE1 &&
                startsWithAt(jpeg, pos + 4, XMP_NAMESPACE_HEADER)
            if (isXmpApp1) {
                strippedAny = true
            } else {
                out.write(jpeg, pos, segTotal)
            }
            pos += segTotal
        }
        if (!strippedAny) return jpeg
        if (pos < jpeg.size) {
            out.write(jpeg, pos, jpeg.size - pos)
        }
        return out.toByteArray()
    }

    private fun findInsertOffsetAfterExif(jpeg: ByteArray): Int {
        var pos = 2
        // Skip APP0 (JFIF) and EXIF APP1 so EXIF orientation metadata remains first.
        while (pos + 4 <= jpeg.size) {
            if ((jpeg[pos].toInt() and 0xFF) != 0xFF) break
            val marker = jpeg[pos + 1].toInt() and 0xFF
            val len = ((jpeg[pos + 2].toInt() and 0xFF) shl 8) or (jpeg[pos + 3].toInt() and 0xFF)
            if (len < 2 || pos + 2 + len > jpeg.size) break
            val keepBeforeXmp = marker == 0xE0 ||
                (marker == 0xE1 && startsWithAt(jpeg, pos + 4, EXIF_HEADER))
            if (!keepBeforeXmp) break
            pos += 2 + len
        }
        return pos
    }

    private fun startsWithAt(data: ByteArray, offset: Int, prefix: ByteArray): Boolean {
        if (offset + prefix.size > data.size) return false
        for (i in prefix.indices) {
            if (data[offset + i] != prefix[i]) return false
        }
        return true
    }
}
