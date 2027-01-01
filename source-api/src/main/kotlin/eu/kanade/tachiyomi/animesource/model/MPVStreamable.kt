package eu.kanade.tachiyomi.animesource.model

import java.nio.ByteBuffer

/**
 * Stream contract used by current Yuzono/Aniyomi extensions (ext lib 16+):
 * the extension serves the bytes through its own [HttpServer], and mpv reads
 * the localhost URL. Without this interface in the app, every such extension
 * fails to load with NoClassDefFoundError (verified 1 Jan 2027 against all
 * eight Indonesian Yuzono APKs). Signature matches Animiru's definition
 * (Apache-2.0).
 */
interface MPVStreamable {
    fun read(buffer: ByteBuffer): Int
    fun seek(position: Long): Long
    fun size(): Long
    fun cancel()
    fun close()
}
