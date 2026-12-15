package com.myAllVideoBrowser.util

import java.io.File

/** Sniff the container rather than trusting a server-supplied .mp4 suffix. */
object MediaContainer {
    fun needsMp4Remux(file: File): Boolean {
        if (!file.isFile || file.length() < 12) return false
        val header = ByteArray(564)
        val size = file.inputStream().use { it.read(header) }
        if (size >= 8 && String(header, 4, 4, Charsets.US_ASCII) == "ftyp") return false
        if (size >= 3 && String(header, 0, 3, Charsets.US_ASCII) == "FLV") return true
        return (0 until minOf(188, size)).any { offset ->
            offset + 376 < size && header[offset] == 0x47.toByte() &&
                header[offset + 188] == 0x47.toByte() && header[offset + 376] == 0x47.toByte()
        }
    }
}
