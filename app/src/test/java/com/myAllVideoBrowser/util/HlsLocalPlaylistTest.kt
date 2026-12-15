package com.myAllVideoBrowser.util

import com.myAllVideoBrowser.util.downloaders.super_x_downloader.DownloaderUtils
import com.myAllVideoBrowser.util.hls_parser.HlsPlaylistParser
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HlsLocalPlaylistTest {
    @get:Rule val temporary=TemporaryFolder()
    @Test fun encryptedPlaylistKeepsFixedIvAndRotatingKeys() {
        val dir=temporary.newFolder()
        val one=HlsPlaylistParser.HlsEncryptionKey("AES-128","https://cdn.test/key1","0x1234")
        val two=one.copy(uri="https://cdn.test/key2",iv="abc")
        listOf(one,two).forEach { DownloaderUtils.encryptionKeyFile(dir,"segment",it.uri).writeBytes(ByteArray(16)) }
        fun segment(key:HlsPlaylistParser.HlsEncryptionKey, discontinuity:Boolean=false)=HlsPlaylistParser.UrlMediaSegment(
            "https://cdn.test/seg.ts",2.0,null,discontinuity,null,null,emptyList(),key)
        val playlist=DownloaderUtils.createTsPlaylistFile(dir,listOf(segment(one),segment(one),segment(two,true)),"segment_","video.m3u8","video_encryption.key").readText()
        assertTrue(playlist.contains("IV=0x00000000000000000000000000001234"))
        assertTrue(playlist.contains("IV=0x00000000000000000000000000000abc"))
        assertEquals(2,Regex("#EXT-X-KEY:METHOD=AES-128").findAll(playlist).count())
        assertTrue(playlist.contains("#EXT-X-DISCONTINUITY"))
        assertTrue(playlist.endsWith("#EXT-X-ENDLIST\n"))
    }
}
