package com.dfdx047.dragonrage.engine

import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

// TagTeamImport.served() keeps unchanged pzs3us2 members inside this bank.
// Use only a missing loose member. A present override must pass the original
// NightData checks, even if its contents differ from the archive.
internal class ImportedBank(private val root: File) : Closeable {
    private var reader: RandomAccessFile? = null
    private var entries: Entries? = null
    internal class Entries(private val fd: RandomAccessFile, private val start: Long, private val size: Long) {
        private val count: Int
        private val table: ByteBuffer
        init {
            check(start >= 0 && size >= 8 && start <= fd.length() - size)
            fd.seek(start)
            check(fd.read() == 65 && fd.read() == 70 && fd.read() == 83)
            fd.readUnsignedByte()
            count = Integer.reverseBytes(fd.readInt())
            check(count in 1..1048576 && 8L + 8L * count <= size)
            val bytes = ByteArray(count * 8)
            fd.readFully(bytes)
            table = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        }
        // Calls are serialized inside NightData.install. No extracted temporary.
        fun open(index: Int, expectedLength: Long): InputStream {
            check(index in 0 until count && index < 64970)
            val offset = table.getInt(index * 8).toLong() and 0xffffffffL
            val length = table.getInt(index * 8 + 4).toLong() and 0xffffffffL
            check(offset >= 8L + 8L * count && length == expectedLength && offset <= size - length)
            fd.seek(start + offset)
            return object : InputStream() {
                var left = length
                override fun read(): Int {
                    if (left == 0L) return -1
                    val byte = fd.readUnsignedByte()
                    left--
                    return byte
                }
                override fun read(buf: ByteArray, off: Int, len: Int): Int {
                    if (len == 0) return 0
                    if (left == 0L) return -1
                    val n = minOf(left,len.toLong()).toInt()
                    fd.readFully(buf,off,n)
                    left -= n
                    return n
                }
            }
        }
    }
    fun open(name: String,length: Long): InputStream {
        val loose = File(root,name)
        check(loose.canonicalFile == loose)
        if (loose.isFile) {
            check(loose.length() == length)
            return loose.inputStream()
        }
        check(!loose.exists() && name.startsWith("gamedata/pzs3us2/") && name.endsWith(".bin"))
        val index = name.substringAfterLast('/').removeSuffix(".bin").toInt()
        if (entries == null) {
            val bank = File(root,"gamedata/disc/DATA/PAK3US2.AFS")
            check(bank.canonicalFile == bank && bank.isFile)
            val fd = RandomAccessFile(bank,"r")
            reader = fd
            entries = Entries(fd,0L,fd.length())
        }
        return entries!!.open(index,length)
    }
    override fun close() { reader?.close() }
}
