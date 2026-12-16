package com.wasimaster.wmkeyboard.core.input.composer

import java.io.DataInputStream

/** mmBERT BPE restricted to the single, unspaced Han runs used by LibIME. */
internal class PumpkinTokenizer(input: DataInputStream) {
    private val unitCount = input.readInt()
    private val symbolCount = input.readInt()
    private val pairCount = input.readInt()
    private val units = HashMap<String, Int>(unitCount)
    private val symbols = IntArray(symbolCount)
    private val tokens = IntArray(symbolCount)
    private val pairs = LongArray(pairCount)
    private val ranks = IntArray(pairCount)
    private val merged = IntArray(pairCount)

    init {
        repeat(unitCount) { units[input.readUTF()] = input.readInt() }
        repeat(symbolCount) {
            symbols[it] = input.readInt()
            tokens[it] = input.readInt()
        }
        repeat(pairCount) {
            pairs[it] = key(input.readInt(), input.readInt())
            ranks[it] = input.readInt()
            merged[it] = input.readInt()
        }
    }

    private fun key(a: Int, b: Int) = (a.toLong() shl 32) or b.toLong()

    fun unit(syllable: String): Int? = units["f:$syllable"] ?: units["p:$syllable"]

    // Skip unsupported text rather than passing unknown IDs to the model.
    fun encode(text: String): LongArray? {
        if (text.isEmpty()) return longArrayOf()
        val ids = IntArray(text.length + 1)
        var size = 0
        var offset = -1
        while (offset < text.length) {
            val cp = if (offset < 0) '▁'.code else text.codePointAt(offset)
            val index = symbols.binarySearch(cp)
            if (index < 0) return null
            ids[size++] = tokens[index]
            offset += Character.charCount(cp)
        }
        while (size > 1) {
            var pos = -1
            var best = -1
            for (i in 0 until size - 1) {
                val pair = pairs.binarySearch(key(ids[i], ids[i + 1]))
                if (pair >= 0 && (best < 0 || ranks[pair] < ranks[best])) {
                    best = pair
                    pos = i
                }
            }
            if (pos < 0) break
            ids[pos] = merged[best]
            ids.copyInto(ids, pos + 1, pos + 2, size)
            size--
        }
        return LongArray(size) { ids[it].toLong() }
    }
}
