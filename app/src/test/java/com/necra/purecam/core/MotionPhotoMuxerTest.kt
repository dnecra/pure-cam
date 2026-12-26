package com.necra.purecam.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

class MotionPhotoMuxerTest {

    @Test
    fun muxInjectsMotionPhotoXmpPreservesExifAndAppendsMp4() {
        // Minimal valid JPEG with an EXIF APP1 orientation segment and EOI.
        val jpeg = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(),
            0xFF.toByte(), 0xE1.toByte(), 0x00, 0x22,
            'E'.code.toByte(), 'x'.code.toByte(), 'i'.code.toByte(), 'f'.code.toByte(), 0, 0,
            'I'.code.toByte(), 'I'.code.toByte(), 0x2A, 0x00, 0x08, 0x00, 0x00, 0x00,
            0x01, 0x00, 0x12, 0x01, 0x03, 0x00, 0x01, 0x00, 0x00, 0x00, 0x06, 0x00, 0x00, 0x00, 0x00, 0x00,
            0xFF.toByte(), 0xDA.toByte(), 0x00, 0x04, 0x01, 0x02,
            0xFF.toByte(), 0xD9.toByte()
        )
        val mp4 = "ftypisom_fake_mp4_payload_12345".toByteArray(StandardCharsets.US_ASCII)

        val muxed = MotionPhotoMuxer.mux(jpeg, mp4)

        // Starts with JPEG SOI and preserves EXIF orientation tag (6 = ROTATE_90).
        assertEquals(0xFF, muxed[0].toInt() and 0xFF)
        assertEquals(0xD8, muxed[1].toInt() and 0xFF)
        assertEquals(JpegExif.ROTATE_90, JpegExif.readOrientation(muxed))

        // Ends with exact MP4 bytes tightly packed at the tail.
        val tail = muxed.copyOfRange(muxed.size - mp4.size, muxed.size)
        assertArrayEquals(mp4, tail)

        // Contains both Android Motion Photo 1.0 and MicroVideo XMP attributes with exact length.
        val text = String(muxed, StandardCharsets.ISO_8859_1)
        assertTrue(text.contains("Camera:MotionPhoto=\"1\""))
        assertTrue(text.contains("Item:Semantic=\"MotionPhoto\""))
        assertTrue(text.contains("Item:Length=\"${mp4.size}\""))
        assertTrue(text.contains("GCamera:MicroVideoOffset=\"${mp4.size}\""))
    }

    @Test
    fun muxReplacesPreExistingXmpApp1Segment() {
        val xmpHeader = "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(StandardCharsets.US_ASCII)
        val oldXml = "<x:xmpmeta>OLD_HARDWARE_XMP</x:xmpmeta>".toByteArray(StandardCharsets.UTF_8)
        val oldSegLen = xmpHeader.size + oldXml.size + 2
        val jpegWithOldXmp = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(),
            0xFF.toByte(), 0xE1.toByte(),
            ((oldSegLen shr 8) and 0xFF).toByte(), (oldSegLen and 0xFF).toByte()
        ) + xmpHeader + oldXml + byteArrayOf(
            0xFF.toByte(), 0xDA.toByte(), 0x00, 0x04, 0x01, 0x02,
            0xFF.toByte(), 0xD9.toByte()
        )
        val mp4 = "ftypmp42_motion_clip_bytes".toByteArray(StandardCharsets.US_ASCII)

        val muxed = MotionPhotoMuxer.mux(jpegWithOldXmp, mp4)
        val text = String(muxed, StandardCharsets.ISO_8859_1)

        assertTrue("New MotionPhoto XMP must be present", text.contains("Camera:MotionPhoto=\"1\""))
        assertTrue("Pre-existing XMP must be stripped", !text.contains("OLD_HARDWARE_XMP"))
        assertEquals(
            "Only one XMP APP1 header should exist",
            1,
            text.split("http://ns.adobe.com/xap/1.0/").size - 1
        )
    }
}
