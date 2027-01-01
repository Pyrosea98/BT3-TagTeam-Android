package com.dfdx047.dragonrage.engine

import android.content.Context
import android.util.AtomicFile
import com.dfdx047.dragonrage.data.GamePaths
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal object EsenciaMapProfiles {
    private val lock = Mutex()

    suspend fun prepare(context: Context, selection: Int) = withContext(Dispatchers.IO) {
        lock.withLock {
            val profile = listOf("1x", "2x", "4x")[selection - 1]
            val game = GamePaths(context)
            check(game.installedMarker.isFile)
            val root = File(game.gameData.canonicalFile, ".esencia-maps-v1/$profile")
            check(root.canonicalFile == root)
            val ready = File(root, ".ready")
            if (ready.isFile) return@withLock
            val source = "esencia-maps/$profile"
            val manifest = context.assets.open("$source/manifest.json").bufferedReader().use {
                JSONObject(it.readText())
            }
            check(manifest.length() == 79)
            val allowed = Regex("(mods/pak3us1/[0-9]{5}[.]bin|stages/[A-Za-z0-9_-]+[.]unk)")
            for (name in manifest.keys()) {
                ensureActive()
                check(allowed.matches(name))
                val row = manifest.getJSONObject(name)
                val file = File(root, name)
                check(file.canonicalFile == file)
                check(file.parentFile!!.mkdirs() || file.parentFile!!.isDirectory)
                val atomic = AtomicFile(file)
                val output = atomic.startWrite()
                try {
                    val digest = MessageDigest.getInstance("SHA-256")
                    var count = 0L
                    NightData.asset(context.assets,"$source/$name").use { input ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            ensureActive()
                            val bytes = input.read(buffer)
                            if (bytes < 0) break
                            output.write(buffer, 0, bytes)
                            digest.update(buffer, 0, bytes)
                            count += bytes
                        }
                    }
                    val actual = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
                    check(count == row.getLong("bytes") && actual == row.getString("sha256"))
                    atomic.finishWrite(output)
                } catch (e: Exception) {
                    atomic.failWrite(output)
                    throw e
                }
            }
            ensureActive()
            ready.createNewFile()
        }
    }
}
