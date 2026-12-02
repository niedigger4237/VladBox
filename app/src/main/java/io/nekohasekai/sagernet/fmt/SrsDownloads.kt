package io.nekohasekai.sagernet.fmt

import io.nekohasekai.sagernet.database.BackupAssets
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.SagerNet
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.suspendCancellableCoroutine
import libcore.Libcore
import java.io.File

/** Shared bounded SRS transfer and validated, revision-fenced publication. */
internal object SrsDownloads {
    /** An online catalog selection may install a missing asset or update
     * its recorded source. Changing an existing source requires Assign source. */
    suspend fun installCatalog(name: String, source: String, label: String): Boolean {
        require(BackupAssets.validName(name) && !SrsSourcePolicy.protectedLocal(name))
        val url = SrsSourcePolicy.exact(source)
        val file = File(SagerNet.application.externalAssets, name)
        val admission = BackupAssets.admission(name)
        check(SrsSourcePolicy.mayDownload(admission.exists, admission.source, url)) {
            "Existing SRS has a different or unknown source. Use Assign source in Assets first."
        }
        return install(file, url, label, admission)
    }

    suspend fun install(file: File, source: String, label: String,
                                               admission: BackupAssets.Admission): Boolean {
        require(!SrsSourcePolicy.protectedLocal(file.name)) { "Built-in local SRS cannot be downloaded" }
        BackupAssets.requireCurrent(admission.ticket)
        return withDownloadedSrs(file, source) { temp ->
            val operation = currentCoroutineContext()
            runInterruptible { SrsCoreValidation.requireValid(temp) }
            BackupAssets.withLock {
                operation.ensureActive()
                BackupAssets.install(temp, file.name, SrsSourcePolicy.exact(source), label, admission.ticket)
            }
        }
    }

    suspend fun <T> withDownloadedSrs(file: File, source: String, consume: suspend (File) -> T): T {
        val url = SrsSourcePolicy.exact(source)
        currentCoroutineContext().ensureActive()
        val temp = File.createTempFile("srs-", ".download", file.parentFile)
        try {
            // The cancellation handler can interrupt Go's network context even
            // while the synchronous gomobile call is running on Dispatchers.IO.
            suspendCancellableCoroutine<Unit> { continuation ->
                val download = Libcore.newSrsDownload()
                continuation.invokeOnCancellation { download.cancel() }
                try {
                    download.download(url, temp.absolutePath, DataStore.mixedPort)
                    continuation.resumeWith(Result.success(Unit))
                } catch (e: Exception) {
                    continuation.resumeWith(Result.failure(e))
                } finally { download.cancel() }
            }
            currentCoroutineContext().ensureActive()
            return consume(temp)
        } finally { temp.delete() }
    }
}
