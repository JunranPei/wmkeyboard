package com.wasimaster.wmkeyboard.core.input.composer

import android.content.Context
import android.os.Build
import android.os.Trace
import android.util.Log
import java.io.DataInputStream
import java.io.File

/** One W8 session per IME process, shared by live previews and committed input. */
internal object PumpkinReranker {
    private const val TAG = "PumpkinW8"
    private const val PAGE_SIZE = 8
    private const val MAX_TOKENS = 16
    private const val MAX_BONUS = 1.5
    private class Loaded(val kind: PumpkinModelStore.ModelKind, val tokenizer: PumpkinTokenizer)
    @Volatile private var loaded: Loaded? = null
    private var nativeOpen = false
    @Volatile private var reported = false

    @Synchronized
    fun initialize(context: Context, model: File, kind: PumpkinModelStore.ModelKind) {
        if (loaded?.kind == kind) return
        clear()
        // On multi-core x86 emulators the translated ARM runtime can crash
        // inside dlopen, before Kotlin can catch a load failure.
        if (Build.SUPPORTED_ABIS.firstOrNull()?.startsWith("x86") == true &&
            context.applicationInfo.nativeLibraryDir.substringAfterLast('/').startsWith("arm") &&
            Runtime.getRuntime().availableProcessors() > 1
        ) {
            Log.i(TAG, "Using LibIME on multi-core x86 ARM translation")
            return
        }
        try {
            val bpeAsset = kind.bpeAsset ?: return
            val bpe = DataInputStream(context.assets.open(bpeAsset).buffered()).use {
                PumpkinTokenizer(it)
            }
            PumpkinNative.open(model.absolutePath)
            nativeOpen = true
            loaded = Loaded(kind, bpe)
            CjkDictionaries.invalidate()
            Log.i(TAG, "${kind.displayName} W8 ready")
        } catch (e: Exception) {
            Log.w(TAG, "Cannot load W8, using LibIME", e)
        } catch (e: LinkageError) {
            Log.w(TAG, "W8 runtime unavailable, using LibIME", e)
        }
    }

    @Synchronized
    fun clear() {
        if (!nativeOpen) return
        loaded = null
        nativeOpen = false
        PumpkinNative.close()
        CjkDictionaries.invalidate()
    }

    fun rerank(
        sentences: List<Lattice.Cand>,
        context: String?,
        kind: PumpkinModelStore.ModelKind,
    ): List<Lattice.Cand> {
        val active = loaded?.takeIf { it.kind == kind } ?: return sentences
        val bpe = active.tokenizer
        if (sentences.size < 2) return sentences
        val first = sentences.first()
        val reading = first.segmentedReading ?: return sentences
        val syllables = reading.split("'")
        if (syllables.size < 2 || syllables.size != first.text.length) return sentences
        // Preserve the spelling chosen by gesture evidence and any explicit locks.
        // Compare complete sentences before the UI reduces them to a single item.
        val page = sentences.asSequence().filter {
            it.segmentedReading == reading && it.text.length == first.text.length &&
                first.score - it.score < MAX_BONUS
        }.take(PAGE_SIZE).toList()
        if (page.size < 2) return sentences
        val prior = bpe.encode(context.orEmpty()) ?: return sentences
        val head = longArrayOf(2) + prior + 1L
        val ids = LongArray(syllables.size + 2 + page.size * (MAX_TOKENS + 1))
        val units = LongArray(ids.size)
        for ((index, syllable) in syllables.withIndex()) {
            ids[index] = 4
            units[index] = bpe.unit(syllable)?.toLong() ?: return sentences
        }
        var size = syllables.size
        ids[size++] = 1
        val positions = LongArray(page.size)
        val encoded = HashSet<List<Long>>()
        for ((index, cand) in page.withIndex()) {
            val tokens = bpe.encode(cand.text) ?: return sentences
            // A common long prefix would hide the disputed characters at the
            // model's 16-token boundary. Keep the full LibIME ranking in that case.
            if (!encoded.add(tokens.take(MAX_TOKENS))) return sentences
            positions[index] = size.toLong()
            ids[size++] = 4
            val count = minOf(tokens.size, MAX_TOKENS)
            tokens.copyInto(ids, size, 0, count)
            size += count
        }
        ids[size++] = 1
        Trace.beginSection("WM:pumpkin/choice")
        val logits = try {
            synchronized(this) {
                if (loaded !== active) return sentences
                try {
                    PumpkinNative.score(head, ids.copyOf(size), units.copyOf(size), positions)
                } catch (e: Exception) {
                    clear()
                    throw e
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "W8 scoring failed, using LibIME", e)
            return sentences
        } finally {
            Trace.endSection()
        }
        if (logits.size != page.size || logits.any { !it.isFinite() }) return sentences
        // Combine word-choice evidence with the existing LM and local context.
        // Keep the adjustment bounded so a low-probability path cannot dominate.
        val ranked = page.mapIndexed { i, cand ->
            val bonus = ((logits[i] - logits[0]) * 0.5).coerceIn(0.0, MAX_BONUS)
            cand.copy(score = cand.score + bonus)
        }.sortedByDescending { it.score }
        if (!reported) {
            reported = true
            Log.i(TAG, "W8 scored ${page.size} candidates")
        }
        val replacements = ranked.iterator()
        return sentences.map { if (it in page) replacements.next() else it }
    }
}

internal object PumpkinNative {
    init {
        System.loadLibrary("onnxruntime")
        System.loadLibrary("wm_pumpkin")
    }
    external fun open(path: String)
    external fun close()
    external fun score(head: LongArray, ids: LongArray, units: LongArray, positions: LongArray): FloatArray
}
