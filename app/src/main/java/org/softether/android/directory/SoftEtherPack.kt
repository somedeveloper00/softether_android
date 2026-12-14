package org.softether.android.directory

import java.nio.ByteBuffer

// SoftEther PACK stores a column as a type and a sequence of length-prefixed or fixed-width values.
internal fun readPackFields(bytes: ByteArray, wanted: Set<String>): Map<String, List<ByteArray>> {
    val input = ByteBuffer.wrap(bytes)
    fun nextInt(): Int {
        require(input.remaining() >= 4)
        return input.int
    }
    fun take(size: Int): ByteArray {
        require(size in 0..input.remaining())
        return ByteArray(size).also(input::get)
    }
    return buildMap {
        repeat(nextInt().also { require(it in 1..256) }) {
            val name = take(nextInt().also { require(it in 2..256) } - 1).decodeToString()
            val type = nextInt()
            val count = nextInt()
            require(count in 1..4096)
            val values = if (name in wanted) ArrayList<ByteArray>(count) else null
            repeat(count) {
                val length = when (type) {
                    0 -> 4
                    4 -> 8
                    1, 2, 3 -> nextInt()
                    else -> throw IllegalArgumentException("Unknown PACK value type")
                }
                require(length in 0..input.remaining())
                if (values == null) input.position(input.position() + length) else values.add(take(length))
            }
            if (values != null) require(put(name, values) == null)
        }
        require(!input.hasRemaining())
    }
}
