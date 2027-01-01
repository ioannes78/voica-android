package io.github.ioannes78.voica

import android.app.Application
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.system.Os
import android.system.OsConstants
import java.io.FilterInputStream
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** No provider open, URI persistence, download, extraction or native runtime until a deliberate stage action. */
internal class CoreQaAndroidModelImportBackend(private val application: Application) : CoreQaModelImportBackend {
    private val catalog = CoreQaPinnedModelCatalog.read(
        application.assets.open(CoreQaPinnedModelCatalog.ASSET_NAME),
    )
    private val quarantine = CoreQaPinnedModelQuarantine(
        application.packageName, application.noBackupFilesDir, catalog,
    )

    override fun inspect() = quarantine.inspect()
    override fun stage(source: CoreQaModelImportSource, cancellation: CoreQaImportCancellation,
        progress: (Long, Long) -> Unit): CoreQaQuarantineReceipt {
        check(CoreQaPolicy.allowsProductGemmaImport(application.packageName)) { CoreQaPolicy.EXECUTION_DENIED }
        cancellation.check()
        return quarantine.stage({ source.open(cancellation) }, cancellation::check, progress)
    }
    override fun discard() {
        check(CoreQaPolicy.allowsProductGemmaDiscard(application.packageName)) { CoreQaPolicy.EXECUTION_DENIED }
        quarantine.discard()
    }

    override fun hasLocalInstallState(): Boolean {
        val root = application.noBackupFilesDir.toPath()
        return !java.nio.file.Files.notExists(root.resolve("model-install-journal"), java.nio.file.LinkOption.NOFOLLOW_LINKS) ||
            !java.nio.file.Files.notExists(root.resolve("models"), java.nio.file.LinkOption.NOFOLLOW_LINKS)
    }

    override fun installRetainedGemma(cancellation: CoreQaImportCancellation): CoreQaProductInstallEvidence {
        check(CoreQaPolicy.allowsProductModelInstallation(application.packageName)) { CoreQaPolicy.EXECUTION_DENIED }
        cancellation.check()
        val transaction = CoreQaProductInstallTransaction.fromPinnedLocalProductManifest(
            application.packageName, application.noBackupFilesDir,
            application.assets.open(CoreQaPinnedModelCatalog.ASSET_NAME),
        )
        return transaction.installUnconfirmedLocalProduct(cancellation::check)
    }

    override fun importSpeechPackage(modelId: String, source: CoreQaModelImportSource,
        cancellation: CoreQaImportCancellation): CoreQaQuarantineReceipt {
        check(CoreQaPolicy.allowsProductSpeechImport(application.packageName)) { CoreQaPolicy.EXECUTION_DENIED }
        cancellation.check()
        val transaction = CoreQaProductInstallTransaction.fromPinnedLocalSpeechManifest(
            application, application.assets.open(CoreQaPinnedModelCatalog.ASSET_NAME), modelId,
        )
        return transaction.importLocalSpeechPackage({ source.open(cancellation) }, cancellation::check)
    }

    override fun reviewSpeechPackage(modelId: String, cancellation: CoreQaImportCancellation): CoreQaProductInstallEvidence {
        check(CoreQaPolicy.allowsProductSpeechImport(application.packageName)) { CoreQaPolicy.EXECUTION_DENIED }
        cancellation.check()
        val transaction = CoreQaProductInstallTransaction.fromPinnedLocalSpeechManifest(
            application, application.assets.open(CoreQaPinnedModelCatalog.ASSET_NAME), modelId,
        )
        return transaction.inspectUnconfirmedLocalSpeechPackage(cancellation::check)
    }

    override fun installSpeechPackage(modelId: String, cancellation: CoreQaImportCancellation): CoreQaProductInstallEvidence {
        check(CoreQaPolicy.allowsProductModelInstallation(application.packageName)) { CoreQaPolicy.EXECUTION_DENIED }
        cancellation.check()
        val transaction = CoreQaProductInstallTransaction.fromPinnedLocalSpeechManifest(
            application, application.assets.open(CoreQaPinnedModelCatalog.ASSET_NAME), modelId,
        )
        return transaction.installUnconfirmedLocalSpeechPackage(cancellation::check)
    }
}

/**
 * Single-use read-only local document. Provider metadata is only an early reject,
 * not provenance or integrity proof. The R6 writer verifies the actual bytes.
 */
internal class CoreQaAndroidLocalModelSource private constructor(
    private val application: Application,
    private val uri: Uri,
    private val scope: CoroutineScope,
    private val expectedName: String?,
    private val expectedBytes: Long,
    private val speech: Boolean,
) : CoreQaModelImportSource {
    constructor(application: Application, uri: Uri, scope: CoroutineScope) :
        this(application, uri, scope, "gemma-4-E2B-it.litertlm", CoreQaPolicy.GEMMA_BYTES, false)

    companion object {
        fun forPinnedSpeechModel(application: Application, uri: Uri, scope: CoroutineScope,
            modelId: String): CoreQaAndroidLocalModelSource {
            check(CoreQaPolicy.allowsProductSpeechImport(application.packageName)) { CoreQaPolicy.EXECUTION_DENIED }
            val descriptor = application.assets.open(CoreQaPinnedModelCatalog.ASSET_NAME).use {
                CoreQaPinnedModelCatalog.readSpeechInstallReviewSnapshot(it, modelId).descriptor
            }
            require(descriptor.sourceType in setOf(io.github.ioannes78.voica.model.ModelSourceType.MANAGED_DOWNLOAD,
                io.github.ioannes78.voica.model.ModelSourceType.BUILTIN_WITH_OVERRIDE))
            requireNotNull(descriptor.packageSha256)
            val bytes = requireNotNull(descriptor.downloadSizeBytes)
            require(bytes > 0)
            return CoreQaAndroidLocalModelSource(application, uri, scope, null, bytes, true)
        }
    }
    private val used = AtomicBoolean(false)

    override fun open(cancellation: CoreQaImportCancellation): InputStream {
        if (speech) check(CoreQaPolicy.allowsProductSpeechImport(application.packageName)) { CoreQaPolicy.EXECUTION_DENIED }
        else check(CoreQaPolicy.allowsProductGemmaImport(application.packageName)) { CoreQaPolicy.EXECUTION_DENIED }
        check(used.compareAndSet(false, true)) { "CoreQA source already consumed" }
        cancellation.check()
        check(CoreQaPolicy.allowsModelDocument(application.packageName, uri.scheme, uri.authority) &&
            DocumentsContract.isDocumentUri(application, uri)) { "CoreQA local document required" }
        val resolver = application.contentResolver
        val signal = CancellationSignal()
        val opened = AtomicReference<InputStream?>(null)
        val registration = cancellation.attachCancellation {
            // Binder cancellation and descriptor closure must never happen on Main.
            scope.launch(Dispatchers.IO) {
                runCatching { signal.cancel() }
                runCatching { opened.get()?.close() }
            }
        }
        try {
            cancellation.check()
            val projection = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
            val cursor = checkNotNull(resolver.query(uri, projection, null, null, null, signal))
            cursor.use {
                check(it.moveToFirst()) { "CoreQA document metadata missing" }
                val nameIndex = it.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)
                val sizeIndex = it.getColumnIndexOrThrow(OpenableColumns.SIZE)
                check(!it.isNull(nameIndex) && (expectedName == null || it.getString(nameIndex) == expectedName))
                check(!it.isNull(sizeIndex) && it.getLong(sizeIndex) == expectedBytes)
            }
            cancellation.check()
            val descriptor = checkNotNull(resolver.openFileDescriptor(uri, "r", signal))
            try {
                val stat = Os.fstat(descriptor.fileDescriptor)
                check(OsConstants.S_ISREG(stat.st_mode) && stat.st_size == expectedBytes) {
                    "CoreQA requires a regular local file of exact pinned length"
                }
                val stream = object : FilterInputStream(ParcelFileDescriptor.AutoCloseInputStream(descriptor)) {
                    private val closed = AtomicBoolean(false)
                    override fun close() {
                        if (closed.compareAndSet(false, true)) {
                            try { super.close() } finally { registration.close() }
                        }
                    }
                }
                opened.set(stream)
                cancellation.check()
                return stream
            } catch (error: Throwable) {
                val stream = opened.get()
                if (stream != null) runCatching { stream.close() }
                else runCatching { descriptor.close() }
                throw error
            }
        } catch (error: Throwable) {
            registration.close()
            throw error
        }
    }
}
