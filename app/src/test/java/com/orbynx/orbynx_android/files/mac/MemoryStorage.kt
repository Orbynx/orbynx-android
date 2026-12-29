package com.orbynx.orbynx_android.files.mac

import com.google.protobuf.ByteString
import java.io.IOException

/** Keeps downloads in memory. Names have their folders before them. */
class MemoryStorage : DownloadStorage {
    val finished = mutableListOf<Pair<String, String>>()
    val unfinished = mutableListOf<String>()
    var room = Long.MAX_VALUE
    var fails = false
    var cleanUps = 0

    override fun hasRoom(bytes: Long) = bytes <= room

    override fun create(name: String, folders: List<String>): DownloadFile {
        val path = (folders + name).joinToString("/")
        unfinished += path
        return object : DownloadFile {
            val content = StringBuilder()

            override fun write(content: ByteString, position: Long) {
                if (fails) throw IOException("full")
                this.content.replace(position.toInt(), minOf(this.content.length, position.toInt() + content.size()), content.toStringUtf8())
            }

            override fun finish(size: Long): String {
                unfinished -= path
                finished += path to content.substring(0, size.toInt())
                return "file:$path"
            }

            override fun discard() {
                unfinished -= path
            }
        }
    }

    override fun discardLeftovers() {
        cleanUps += 1
    }
}
