package com.dfdx047.dragonrage.data

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal class WishProfile(private val saves: File, private val settings: File) {
    private val card = File(saves, "card1/BASLUS-21678DBZT3/BASLUS-21678DBZT3")
    private val migrated = File(saves, ".wish-locks-v1")
    private val requested = File(saves, ".wish-unlock-request")
    private val codeWishes = (1 shl 0) or (1 shl 6) or (1 shl 10) or (1 shl 14)

    fun requestUnlock() = replace(requested, byteArrayOf(1))

    // Runs before the engine opens the card. Keep the request and marker as the final
    // writes so interruption can only replay idempotent changes, before play resumes.
    fun apply() {
        val oldSettings = if (settings.isFile) settings.readText(Charsets.ISO_8859_1) else ""
        val legacy = setting("dr_unlock_all")
        val queued = legacy.findAll(oldSettings).lastOrNull()?.groupValues?.get(2) == "1"
        if (queued && !requested.isFile) requestUnlock()
        val unlock = requested.isFile && card.isFile
        if (!unlock && (migrated.isFile || requested.isFile)) {
            if (queued) replace(settings, legacy.replace(oldSettings) { it.groupValues[1] + "0" }
                .toByteArray(Charsets.ISO_8859_1))
            return
        }

        val edits = mutableMapOf<File, ByteArray>()
        if (card.isFile) edits[card] = editCard(card.readBytes(), unlock)
        val newSettings = editSettings(legacy.replace(oldSettings) { it.groupValues[1] + "0" }, unlock)
        if (newSettings != oldSettings) edits[settings] = newSettings.toByteArray(Charsets.ISO_8859_1)

        for (slot in 0..1) {
            val record = File(saves, "achievements-$slot.dat")
            if (record.isFile) {
                val original = record.readText()
                val updated = editRecord(original, unlock)
                if (original != updated) edits[record] = updated.toByteArray()
            } else if (unlock) {
                edits[record] = recordText(0u, 0u, 0u, codeWishes.toUInt()).toByteArray()
            }
        }
        edits.forEach { (file, data) -> replace(file, data) }
        if (!migrated.isFile) replace(migrated, byteArrayOf(1))
        if (unlock) Files.delete(requested.toPath())
    }

    private fun editCard(bytes: ByteArray, unlock: Boolean): ByteArray {
        check(bytes.size == 16384) { "Unexpected memory card size" }
        val card = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun checksum(): Int = (8 until bytes.size step 2).sumOf {
            card.getShort(it).toInt() and 0xffff
        } and 0xffff
        val oldSum = checksum()
        check(card.getInt(0) == oldSum shr 8 && card.getInt(4) == oldSum and 255) {
            "Invalid memory card checksum"
        }
        for (bit in listOf(60, 165, 166, 167, 168, 169, 170)) {
            setByteBits(bytes, 0xc10 + bit / 8, 1 shl (bit % 8), unlock)
        }
        setByteBits(bytes, 0xc2f, 15, unlock)
        if (unlock) {
            // include/sys/save.h: ownership only. Keep balls (unlockFlags),
            // rankings, money, story/tournament slots and item status intact.
            for (bit in 0 until 161) setByteBits(bytes, 0xc10 + bit / 8, 1 shl (bit % 8), true)
            for (bit in 0 until 35) setByteBits(bytes, 0xc28 + bit / 8, 1 shl (bit % 8), true)
            for (bit in 0 until 20) setByteBits(bytes, 0xc30 + bit / 8, 1 shl (bit % 8), true)
            for (index in 0 until 350) setByteBits(bytes, 0x2ec8 + index, 1, true)
        }
        val sum = checksum()
        card.putInt(0, sum shr 8)
        card.putInt(4, sum and 255)
        return bytes
    }

    private fun editSettings(source: String, unlock: Boolean): String {
        val codes = setting("bulma_codes")
        val formerCodes = codes.findAll(source).lastOrNull()?.groupValues?.get(2)?.toInt() ?: 0
        var result = codes.replace(source) { it.groupValues[1] + withBits(it.groupValues[2].toInt(), 15, unlock) }
        if (unlock && !codes.containsMatchIn(result)) {
            return result + (if (result.isEmpty() || result.endsWith("\n")) "" else "\n") + "bulma_codes=15\n"
        }
        if (unlock) return result
        result = setting("bulma_rules").replace(result) { it.groupValues[1] + (it.groupValues[2].toInt() and 3.inv()) }
        return setting("game_speed").replace(result) {
            val speed = it.groupValues[2].toInt()
            if (speed == 150 && formerCodes and 2 != 0 || speed == 75 && formerCodes and 1 != 0) {
                it.groupValues[1] + "100"
            } else it.value
        }
    }

    private fun editRecord(original: String, unlock: Boolean): String {
        val fields = original.trim().split(Regex("\\s+"))
        val version = when (fields.first()) {
            "BT3ACH1" -> 1
            "BT3ACH2" -> 2
            "BT3ACH3" -> 3
            else -> error("Unknown achievement record")
        }
        check(fields.size == version + 3)
        val seq = fields[1].toUInt()
        val low = fields[2].toUInt()
        val high = if (version >= 2) fields[3].toUInt() else 0u
        val wishes = if (version == 3) fields[4].toUInt() else 0u
        var expected = 0x42543341u xor seq xor (low * 2654435761u)
        if (version >= 2) expected = expected xor 0x32414348u xor (high * 2246822519u)
        if (version == 3) expected = expected xor 0x57495348u xor (wishes * 3266489917u)
        check(expected == fields.last().toUInt(16)) { "Invalid achievement checksum" }
        val updated = withBits(wishes.toInt(), codeWishes, unlock).toUInt()
        return if (updated == wishes) original else recordText(seq, low, high, updated)
    }

    private fun recordText(seq: UInt, low: UInt, high: UInt, wishes: UInt): String {
        val hash = 0x42543341u xor seq xor (low * 2654435761u) xor
            0x32414348u xor (high * 2246822519u) xor 0x57495348u xor (wishes * 3266489917u)
        return "BT3ACH3 $seq $low $high $wishes ${hash.toString(16).padStart(8, '0')}\n"
    }

    private fun setting(key: String) = Regex("(?m)^([ \\t]*$key[ \\t]*=[ \\t]*)([0-9]+)(?=[ \\t]*\\r?$)")
    private fun setByteBits(bytes: ByteArray, offset: Int, mask: Int, enabled: Boolean) {
        bytes[offset] = withBits(bytes[offset].toInt(), mask, enabled).toByte()
    }

    private fun withBits(value: Int, mask: Int, enabled: Boolean): Int =
        if (enabled) value or mask else value and mask.inv()

    companion object {
        fun replace(file: File, data: ByteArray) {
            val parent = requireNotNull(file.parentFile)
            parent.mkdirs()
            val tmp = File.createTempFile(".wish-", ".tmp", parent)
            try {
                tmp.outputStream().use {
                    it.write(data)
                    it.fd.sync()
                }
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } finally {
                tmp.delete()
            }
        }
    }
}
