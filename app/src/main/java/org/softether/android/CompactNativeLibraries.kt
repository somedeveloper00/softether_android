package org.softether.android

import android.content.Context
import org.tukaani.xz.XZInputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal object CompactNativeLibraries {
    private val libraries = listOf("libmayaqua.so", "libcedar.so", "libsoftether.so")

    fun load(context: Context): File {
        val directory = File(context.codeCacheDir, "softether")
        check(directory.isDirectory || directory.mkdirs()) { "Could not create the SoftEther cache." }
        val ready = File(directory, "ready")
        val hamcore = File(directory, "hamcore.se2")
        if (!ready.isFile || !hamcore.isFile || libraries.any { !File(directory, it).isFile }) {
            unpack(context, directory, hamcore)
            ready.writeText("1")
        }
        // Resolve the bridge's DT_NEEDED dependencies in the same linker namespace.
        for (name in libraries) System.load(File(directory, name).absolutePath)
        return hamcore
    }

    private fun unpack(context: Context, directory: File, hamcore: File) {
        context.assets.open("softether-arm64.xz").buffered().use { asset ->
            DataInputStream(XZInputStream(asset)).use { input ->
                val buffer = ByteArray(64 * 1024)
                for (name in libraries) {
                    var remaining = input.readInt()
                    check(remaining in 1..16_000_000) { "Invalid SoftEther library length." }
                    writeAtomically(File(directory, name)) { output ->
                        while (remaining > 0) {
                            val count = minOf(remaining, buffer.size)
                            input.readFully(buffer, 0, count)
                            output.write(buffer, 0, count)
                            remaining -= count
                        }
                    }
                }
                check(input.read() == -1) { "Unexpected data in the SoftEther library archive." }
            }
        }
        context.assets.open("hamcore.se2").use { asset ->
            writeAtomically(hamcore) { asset.copyTo(it) }
        }
    }

    private fun writeAtomically(target: File, write: (FileOutputStream) -> Unit) {
        val temporary = File.createTempFile(target.name, ".tmp", target.parentFile)
        try {
            FileOutputStream(temporary).use { output ->
                check(temporary.setReadOnly()) { "Could not make the SoftEther cache file read-only." }
                write(output)
            }
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temporary.delete()
        }
    }
}
