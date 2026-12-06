package com.example.network

import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale

/**
 * Sub-Chunk Delta / Block Deduplication Engine:
 * Computes fast 64-bit truncated SHA-256 block fingerprints (512 KB–1 MB blocks) for large files
 * so repeated syncs of modified backups, archives, or disk images transmit ONLY changed blocks.
 */
object DeltaBlockEngine {
    const val MIN_DELTA_FILE_BYTES = 4L * 1024L * 1024L      // 4 MB minimum for delta check
    const val SMALL_BLOCK_BYTES = 512 * 1024                 // 512 KB blocks for 4 MB–512 MB files
    const val LARGE_BLOCK_BYTES = 1024 * 1024                // 1 MB blocks for >512 MB files
    const val MAX_BLOCKS_LIMIT = 8192                        // Cap manifest size cleanly (<200 KB JSON)

    const val OP_COPY_EXISTING: Int = 0
    const val OP_LITERAL_DATA: Int = 1
    const val OP_EOF: Int = 2

    fun chooseBlockSize(fileSize: Long): Int {
        val base = if (fileSize > 512L * 1024L * 1024L) LARGE_BLOCK_BYTES else SMALL_BLOCK_BYTES
        val minForCap = ((fileSize + MAX_BLOCKS_LIMIT - 1L) / MAX_BLOCKS_LIMIT).toInt()
        return maxOf(base, alignTo64K(minForCap))
    }

    private fun alignTo64K(bytes: Int): Int {
        if (bytes <= 65536) return 65536
        return ((bytes + 65535) / 65536) * 65536
    }

    /**
     * Computes an ordered list of 16-hex-char block hashes for [file].
     */
    fun computeBlockHashes(file: File, blockSize: Int): List<String> {
        if (!file.exists() || !file.isFile || !file.canRead() || file.length() <= 0L) return emptyList()
        FileInputStream(file).use { fis ->
            return computeBlockHashes(fis, blockSize)
        }
    }

    /**
     * Computes an ordered list of 16-hex-char block hashes from [input] using [blockSize].
     */
    fun computeBlockHashes(input: InputStream, blockSize: Int): List<String> {
        val result = ArrayList<String>()
        val buf = ByteArray(blockSize)
        val digest = MessageDigest.getInstance("SHA-256")
        while (true) {
            var filled = 0
            while (filled < blockSize) {
                val n = input.read(buf, filled, blockSize - filled)
                if (n <= 0) break
                filled += n
            }
            if (filled <= 0) break
            digest.reset()
            digest.update(buf, 0, filled)
            result.add(shortHexHash(digest.digest()))
            if (result.size >= MAX_BLOCKS_LIMIT) break
        }
        return result
    }

    fun hashSingleBlock(buf: ByteArray, length: Int, digest: MessageDigest): String {
        digest.reset()
        digest.update(buf, 0, length)
        return shortHexHash(digest.digest())
    }

    private fun shortHexHash(digestBytes: ByteArray): String {
        val sb = StringBuilder(16)
        val count = minOf(8, digestBytes.size)
        for (i in 0 until count) {
            sb.append(String.format(Locale.US, "%02x", digestBytes[i]))
        }
        return sb.toString()
    }
}
