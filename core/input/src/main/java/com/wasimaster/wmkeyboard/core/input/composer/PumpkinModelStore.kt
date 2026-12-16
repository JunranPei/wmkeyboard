package com.wasimaster.wmkeyboard.core.input.composer

import com.wasimaster.wmkeyboard.core.download.FileDownloader
import com.wasimaster.wmkeyboard.core.netlog.NetSource
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Optional word-choice weights. The APK keeps only the small per-model BPE tables. */
object PumpkinModelStore {
    enum class ModelKind(
        val displayName: String,
        val fileName: String,
        val bpeAsset: String?,
        val url: String,
        val size: Long,
        val sha256: String,
    ) {
        KENLM(
            "LibIME KenLM",
            "libime-1.1.18/zh_CN.lm",
            null,
            "https://raw.githubusercontent.com/JunranPei/wmkeyboard/6e6931d0c298828e622a8bb5e940746c9e0236ca/core/input/src/main/assets/libime/zh_CN.lm",
            34_736_327L,
            "3588b3942c8fd62e1a6bd3bae8c7cadc0faf928c175b245224ed475862218387",
        ),
        FLASH(
            "Flash E73M",
            "flash-e73m-w8.onnx",
            "flash-bpe.bin",
            "https://huggingface.co/zhiyi-ime/zhiyi-ml-flash-E73M/resolve/a186c62e08372738bf16896bd7cf9273a4af7d2f/onnx/int8/laya.one.next.w8.onnx",
            116_191_490L,
            "5ac775ab0494fd043e015223f6bd5eac5896dbd6c832eb5057f6e9361611a272",
        ),
        PUMPKIN(
            "Pumpkin E88M",
            "pumpkin-e88m-w8.onnx",
            "pumpkin-bpe.bin",
            "https://huggingface.co/zhiyi-ime/zhiyi-ml-pumpkin-E88M/resolve/f9a337aff0b434f9b0245d190d9ddfef12038d50/onnx/int8/laya.one.next.w8.onnx",
            130_587_961L,
            "d48f4e6c08fc94873d7d4940225b4fdb90dbb9174b4c9110bdd1e6f6cff5d035",
        ),
    }

    sealed interface Status {
        data object NotDownloaded : Status
        data class Downloading(val bytes: Long, val total: Long) : Status
        data class Paused(val bytes: Long, val total: Long) : Status
        data object Downloaded : Status
        data class Failed(val detail: String) : Status
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _statuses = MutableStateFlow<Map<ModelKind, Status>>(emptyMap())
    val statuses: StateFlow<Map<ModelKind, Status>> = _statuses.asStateFlow()
    private val jobs = mutableMapOf<ModelKind, Job>()

    fun modelFile(filesDir: File, kind: ModelKind): File? =
        modelPath(filesDir, kind).takeIf { it.isFile && it.length() == kind.size }

    /** A completed file is usable only after the pinned digest has been checked. */
    fun verifiedModelFile(filesDir: File, kind: ModelKind): File? =
        modelFile(filesDir, kind)?.takeIf { FileDownloader.sha256(it).equals(kind.sha256, ignoreCase = true) }

    @Synchronized
    fun refresh(filesDir: File) {
        val kinds = ModelKind.entries.filter { kind ->
            if (jobs[kind]?.isCompleted != false) {
                true
            } else {
                false
            }
        }
        scope.launch {
            kinds.forEach { kind -> set(kind, diskStatus(filesDir, kind)) }
        }
    }

    @Synchronized
    fun start(filesDir: File, kind: ModelKind) {
        if (jobs[kind]?.isCompleted == false || modelFile(filesDir, kind) != null) return
        val target = modelPath(filesDir, kind)
        val part = partPath(filesDir, kind)
        set(kind, Status.Downloading(FileDownloader.bytesDone(part), kind.size))
        jobs[kind] = scope.launch(start = kotlinx.coroutines.CoroutineStart.ATOMIC) {
            try {
                FileDownloader.fetchVerified(
                    url = kind.url,
                    target = target,
                    size = kind.size,
                    sha256 = kind.sha256,
                    source = NetSource.DOWNLOAD_CJK,
                    part = part,
                    what = "${kind.displayName} model",
                ) { bytes -> set(kind, Status.Downloading(bytes, kind.size)) }
                set(kind, Status.Downloaded)
            } catch (e: CancellationException) {
                set(kind, diskStatus(filesDir, kind))
                throw e
            } catch (e: Exception) {
                set(kind, Status.Failed(e.message.orEmpty().ifBlank { "download failed" }))
            }
        }
    }

    @Synchronized
    fun cancel(kind: ModelKind) { jobs[kind]?.cancel() }

    @Synchronized
    fun delete(filesDir: File, kind: ModelKind) {
        if (jobs[kind]?.isCompleted == false) return
        val file = modelPath(filesDir, kind)
        if (file.exists() && !file.delete()) return
        FileDownloader.discard(partPath(filesDir, kind))
        set(kind, Status.NotDownloaded)
    }

    private fun diskStatus(filesDir: File, kind: ModelKind): Status {
        val part = partPath(filesDir, kind)
        return when {
            modelFile(filesDir, kind)?.let { file ->
                if (FileDownloader.sha256(file).equals(kind.sha256, ignoreCase = true)) {
                    true
                } else {
                    file.delete()
                    false
                }
            } == true -> Status.Downloaded
            part.isFile -> Status.Paused(FileDownloader.bytesDone(part), kind.size)
            else -> Status.NotDownloaded
        }
    }

    private fun set(kind: ModelKind, status: Status) { _statuses.update { it + (kind to status) } }
    private fun modelPath(filesDir: File, kind: ModelKind) = File(filesDir, "cjk/${kind.fileName}")
    private fun partPath(filesDir: File, kind: ModelKind) = File(filesDir, "cjk/${kind.fileName}.part")
}
