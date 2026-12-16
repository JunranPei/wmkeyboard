package com.wasimaster.wmkeyboard.core.input.composer

import android.content.Context
import android.util.Log
import java.io.File
import java.security.MessageDigest

/** Installs the bundled, versioned data atomically before opening it; call on a worker. */
object LibimeAssets {
    @Synchronized
    fun initialize(context: Context): Boolean {
        val model = PumpkinModelStore.verifiedModelFile(context.filesDir, PumpkinModelStore.ModelKind.KENLM)
        if (model == null) {
            if (LibimePinyin.available) LibimePinyin.close()
            PumpkinReranker.clear()
            return false
        }
        if (LibimePinyin.available) {
            initializePumpkin(context)
            return true
        }
        return try {
            val directory = File(context.filesDir, "cjk/libime-1.1.18").apply { check(isDirectory || mkdirs()) }
            fun data(name: String, sha256: String): File {
                val file = File(directory, name)
                fun digest(input: File): String = input.inputStream().use { stream ->
                    val hash = MessageDigest.getInstance("SHA-256")
                    val bytes = ByteArray(64 * 1024)
                    while (true) {
                        val read = stream.read(bytes)
                        if (read < 0) break
                        hash.update(bytes, 0, read)
                    }
                    hash.digest().joinToString("") { "%02x".format(it) }
                }
                if (!file.isFile || digest(file) != sha256) {
                    val temporary = File.createTempFile(name, ".tmp", directory)
                    try {
                        context.assets.open("libime/$name").use { input -> temporary.outputStream().use { input.copyTo(it) } }
                        check(digest(temporary) == sha256) { "LibIME data checksum mismatch: $name" }
                        check(temporary.renameTo(file)) { "Cannot install LibIME data: $name" }
                    } finally { temporary.delete() }
                }
                return file
            }
            if (HanLevels.table.isEmpty) {
                runCatching {
                    context.assets.open("dictionaries/han_levels.txt").bufferedReader().useLines {
                        HanLevels.table = HanLevels.parse(it)
                    }
                }
            }
            if (LibimePinyin.sentenceContext == null) {
                runCatching {
                    context.assets.open("dictionaries/pinyin_sentence_context.tsv").bufferedReader().useLines {
                        LibimePinyin.sentenceContext = PinyinSentenceContext(it)
                    }
                }.onFailure { Log.w("LibimePinyin", "Sentence context unavailable", it) }
            }
            val dictionary = data("sc.dict", "38b9ca9a350b68fb3c4dd1028ccb9a4f4fb9a14d01a6a71839aa074bdd34ef10")
            LibimePinyin.initialize(model, dictionary).also {
                if (!it) Log.w("LibimePinyin", "LibIME unavailable: ${LibimePinyin.lastError}")
                else initializePumpkin(context)
            }
        } catch (error: Exception) {
            Log.w("LibimePinyin", "Cannot install LibIME data", error)
            false
        }
    }

    @Synchronized
    fun initializePumpkin(context: Context) {
        val kind = CjkConfig.pinyinDecodingMode.wordChoiceModel
        val model = kind?.let { PumpkinModelStore.verifiedModelFile(context.filesDir, it) }
        if (kind != null && model != null) PumpkinReranker.initialize(context, model, kind)
        else PumpkinReranker.clear()
    }
}
