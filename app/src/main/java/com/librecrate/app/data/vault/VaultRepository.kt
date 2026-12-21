package com.librecrate.app.data.vault

import com.librecrate.app.keeper.tr
import com.librecrate.app.keeper.trf
import android.content.Context
import com.librecrate.app.data.model.Collection
import com.librecrate.app.util.ErrorLogger
import com.librecrate.app.data.model.Document
import com.librecrate.app.data.model.Tag
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import uniffi.vault_native.*
import java.io.File
import java.util.concurrent.atomic.AtomicLong


class VaultRepository(private val context: Context) {
    @Volatile private var handle: DbHandle? = null
    private val version = AtomicLong(0)
    private val _documents = MutableStateFlow<List<Document>>(emptyList())
    val documents: Flow<List<Document>> = _documents.asStateFlow()
    private val _collections = MutableStateFlow<List<Collection>>(emptyList())
    val collections: Flow<List<Collection>> = _collections.asStateFlow()
    private val _tags = MutableStateFlow<List<Tag>>(emptyList())
    val tags: Flow<List<Tag>> = _tags.asStateFlow()
    val filesDir: File get() = File(context.filesDir, "files")
    val encryptionDir: File get() = File(context.filesDir, "encryption")
    val databaseDir: File get() = context.getDatabasePath("librecrate.db").parentFile
        ?: File(context.filesDir, "databases")
    suspend fun open(masterKey: ByteArray): Boolean = withContext(VaultDispatcher.dispatcher) {
        try {
            val dbPath = context.getDatabasePath("librecrate.db").absolutePath
            File(dbPath).parentFile?.mkdirs()
            handle = DbHandle.createEncrypted(dbPath, masterKey)
            // перестройка индекса без секретов не удалась — хранилище открыто, причина — в журнал
            runCatching { takeFtsUpgradeError() }.getOrNull()?.let { ErrorLogger.logWarning(context, TAG, "FTS upgrade failed: $it") }
            refreshAll()
            true
        } catch (e: Exception) {
            ErrorLogger.logException(context, TAG, "Failed to open DB", e)
            false
        }
    }
    suspend fun reopen(masterKey: ByteArray): Boolean = withContext(VaultDispatcher.dispatcher) {
        close()
        open(masterKey)
    }
    /**
     * Закрыть ядро. Само закрытие (затирание ключа, закрытие базы) — на потоке ядра, после уже начатой операции:
     * ядро никогда не работает из двух потоков сразу. Новые вызовы ручку уже не видят.
     */
    fun close() {
        val h = handle
        handle = null
        if (h != null) {
            if (VaultDispatcher.onVaultThread()) h.close()
            else VaultDispatcher.executor.execute { runCatching { h.close() } }
        }
        // keeper: расшифрованные списки (номера, ФИО в описаниях) не остаются в памяти после блокировки
        _documents.value = emptyList(); _collections.value = emptyList(); _tags.value = emptyList()
    }
    fun invalidate() {
        version.incrementAndGet()
    }
    // -----------------------------------------------------------------------
    // Documents
    // -----------------------------------------------------------------------
    suspend fun listDocuments(): List<Document> = withContext(VaultDispatcher.dispatcher) {
        val h = handle ?: return@withContext emptyList()
        h.listDocuments().map { it.toUiModel() }
    }
    suspend fun listDocumentsFiltered(
        limit: Long,
        offset: Long,
        collectionId: String? = null,
        favoriteOnly: Boolean = false,
        tagId: String? = null,
    ): List<Document> = withContext(VaultDispatcher.dispatcher) {
        val h = handle ?: return@withContext emptyList()
        h.listDocumentsFiltered(limit, offset, collectionId, favoriteOnly, tagId)
            .map { it.toUiModel() }
    }
    suspend fun getDocument(id: String): Document? = withContext(VaultDispatcher.dispatcher) {
        handle?.getDocument(id)?.toUiModel()
    }
    suspend fun findDocumentByHash(hash: String): Document? = withContext(VaultDispatcher.dispatcher) {
        handle?.findDocumentByHash(hash)?.toUiModel()
    }
    suspend fun addDocument(doc: Document): Boolean = withContext(VaultDispatcher.dispatcher) {
        try {
            handle?.addDocument(doc.toFfi())
            refreshAll()
            true
        } catch (e: Exception) {
            ErrorLogger.logException(context, TAG, "addDocument failed", e); false
        }
    }
    suspend fun addDocumentFull(doc: Document, textContent: String?): Boolean = withContext(VaultDispatcher.dispatcher) {
        try {
            handle?.addDocumentFull(doc.toFfi(), textContent)
            refreshAll()
            true
        } catch (e: Exception) {
            ErrorLogger.logException(context, TAG, "addDocumentFull failed", e); false
        }
    }
    suspend fun deleteDocument(id: String): Boolean = withContext(VaultDispatcher.dispatcher) {
        val deleted = handle?.deleteDocument(id) ?: false
        if (deleted) refreshAll()
        deleted
    }
    suspend fun documentCount(): Int = withContext(VaultDispatcher.dispatcher) {
        listDocuments().size
    }
    suspend fun listCollections(): List<Collection> = withContext(VaultDispatcher.dispatcher) {
        handle?.listCollections()?.map { it.toUiModel() } ?: emptyList()
    }
    suspend fun listTags(): List<Tag> = withContext(VaultDispatcher.dispatcher) {
        handle?.listTags()?.map { it.toUiModel() } ?: emptyList()
    }
    // -----------------------------------------------------------------------
    // Rich updates
    // -----------------------------------------------------------------------
    suspend fun updateDocument(
        id: String, title: String, isFavorite: Boolean,
    ): Boolean = withContext(VaultDispatcher.dispatcher) {
        try {
            val result = handle?.updateDocument(id, title, isFavorite) ?: false
            if (result) refreshAll()
            result
        } catch (e: Exception) {
            ErrorLogger.logException(context, TAG, "updateDocument failed", e); false
        }
    }
    suspend fun updateDocumentFull(
        id: String, title: String, author: String, description: String,
        collectionId: String?, isFavorite: Boolean, isConflict: Boolean,
        conflictWith: String?, currentPage: Int, readingPosition: String?,
    ): Boolean = withContext(VaultDispatcher.dispatcher) {
        try {
            val result = handle?.updateDocumentFull(
                id, title, author, description, collectionId,
                isFavorite, isConflict, conflictWith, currentPage, readingPosition,
            ) ?: false
            if (result) refreshAll()
            result
        } catch (e: Exception) {
            ErrorLogger.logException(context, TAG, "updateDocumentFull failed", e); false
        }
    }
    suspend fun setReadingPosition(id: String, position: String): Boolean = withContext(VaultDispatcher.dispatcher) {
        try {
            handle?.setReadingPosition(id, position) ?: false
        } catch (e: Exception) {
            ErrorLogger.logException(context, TAG, "setReadingPosition failed", e); false
        }
    }
    suspend fun setCurrentPage(id: String, page: Int): Boolean = withContext(VaultDispatcher.dispatcher) {
        try {
            handle?.setCurrentPage(id, page) ?: false
        } catch (e: Exception) {
            ErrorLogger.logException(context, TAG, "setCurrentPage failed", e); false
        }
    }
    // -----------------------------------------------------------------------
    // Collections
    // -----------------------------------------------------------------------
    suspend fun addCollection(collection: Collection): Boolean = withContext(VaultDispatcher.dispatcher) {
        try {
            handle?.addCollection(collection.toFfi())
            refreshAll(); true
        } catch (e: Exception) {
            ErrorLogger.logException(context, TAG, "addCollection failed", e); false
        }
    }
    suspend fun getCollection(id: String): Collection? = withContext(VaultDispatcher.dispatcher) {
        handle?.getCollection(id)?.toUiModel()
    }
    suspend fun updateCollection(
        id: String, name: String, icon: String, sortOrder: Int, parentId: String?,
    ): Boolean = withContext(VaultDispatcher.dispatcher) {
        try {
            handle?.updateCollection(id, name, icon, sortOrder, parentId) ?: false
        } catch (e: Exception) {
            ErrorLogger.logException(context, TAG, "updateCollection failed", e); false
        }
    }
    suspend fun deleteCollection(id: String): Boolean = withContext(VaultDispatcher.dispatcher) {
        val deleted = handle?.deleteCollection(id) ?: false
        if (deleted) refreshAll()
        deleted
    }
    // -----------------------------------------------------------------------
    // Tags
    // -----------------------------------------------------------------------
    suspend fun addTag(tag: Tag): Boolean = withContext(VaultDispatcher.dispatcher) {
        try {
            handle?.addTag(tag.toFfi())
            refreshAll(); true
        } catch (e: Exception) {
            ErrorLogger.logException(context, TAG, "addTag failed", e); false
        }
    }
    suspend fun updateTag(id: String, name: String, color: Long): Boolean = withContext(VaultDispatcher.dispatcher) {
        try {
            handle?.updateTag(id, name, color) ?: false
        } catch (e: Exception) {
            ErrorLogger.logException(context, TAG, "updateTag failed", e); false
        }
    }
    suspend fun deleteTag(id: String): Boolean = withContext(VaultDispatcher.dispatcher) {
        val deleted = handle?.deleteTag(id) ?: false
        if (deleted) refreshAll()
        deleted
    }
    suspend fun linkDocumentTag(documentId: String, tagId: String): Boolean = withContext(VaultDispatcher.dispatcher) {
        try {
            handle?.linkDocumentTag(documentId, tagId)
            true
        } catch (e: Exception) {
            ErrorLogger.logException(context, TAG, "linkDocumentTag failed", e); false
        }
    }
    suspend fun unlinkDocumentTag(documentId: String, tagId: String): Boolean = withContext(VaultDispatcher.dispatcher) {
        try {
            handle?.unlinkDocumentTag(documentId, tagId) ?: false
        } catch (e: Exception) {
            ErrorLogger.logException(context, TAG, "unlinkDocumentTag failed", e); false
        }
    }
    suspend fun getTagsForDocument(documentId: String): List<Tag> = withContext(VaultDispatcher.dispatcher) {
        handle?.getTagsForDocument(documentId)?.map { it.toUiModel() } ?: emptyList()
    }
    suspend fun getDocumentsForTag(tagId: String): List<Document> = withContext(VaultDispatcher.dispatcher) {
        handle?.getDocumentsForTag(tagId)?.map { it.toUiModel() } ?: emptyList()
    }
    // -----------------------------------------------------------------------
    // Search
    // -----------------------------------------------------------------------
    suspend fun searchDocuments(query: String): List<FtsResult> = withContext(VaultDispatcher.dispatcher) {
        handle?.searchDocuments(query) ?: emptyList()
    }
    suspend fun searchDocumentsWithSnippet(query: String): List<FtsSnippetResult> = withContext(VaultDispatcher.dispatcher) {
        handle?.searchDocumentsWithSnippet(query) ?: emptyList()
    }
    suspend fun searchDocumentsWithAllMatches(query: String): List<MultiMatchResult> = withContext(VaultDispatcher.dispatcher) {
        handle?.searchDocumentsWithAllMatches(query) ?: emptyList()
    }
    suspend fun searchInDocument(documentId: String, query: String): List<FtsSnippetResult> = withContext(VaultDispatcher.dispatcher) {
        handle?.searchInDocument(documentId, query) ?: emptyList()
    }
    suspend fun rebuildFtsIndex(): Boolean = withContext(VaultDispatcher.dispatcher) {
        try {
            handle?.rebuildFtsIndex()
            true
        } catch (e: Exception) {
            ErrorLogger.logException(context, TAG, "rebuildFtsIndex failed", e); false
        }
    }
    // -----------------------------------------------------------------------
    // Storage
    // -----------------------------------------------------------------------
    suspend fun importDocument(
        id: String, title: String, fileData: ByteArray,
        mimeType: String, author: String, description: String,
        textContent: String?,
    ): String? = withContext(VaultDispatcher.dispatcher) {
        try {
            val result = handle?.importDocument(
                context.filesDir.absolutePath, id, title, fileData,
                mimeType, author, description, textContent,
            )
            refreshAll()
            result
        } catch (e: Exception) {
            ErrorLogger.logException(context, TAG, "importDocument failed", e); null
        }
    }
    /** keeper: импорт файла по пути — читает ядро (файл не проходит через кучу приложения). */
    suspend fun importDocumentFromFile(
        id: String, title: String, path: String,
        mimeType: String, author: String, description: String,
        textContent: String?,
    ): String? = withContext(VaultDispatcher.dispatcher) {
        try {
            val result = handle?.importDocumentFromFile(
                context.filesDir.absolutePath, id, title, path,
                mimeType, author, description, textContent,
            )
            refreshAll()
            result
        } catch (e: Exception) {
            ErrorLogger.logException(context, TAG, "importDocumentFromFile failed", e); null
        }
    }
    suspend fun exportDocumentFile(id: String): ByteArray? = withContext(VaultDispatcher.dispatcher) {
        try {
            handle?.exportDocumentFile(context.filesDir.absolutePath, id)
        } catch (e: Exception) {
            ErrorLogger.logException(context, TAG, "exportDocumentFile failed", e); null
        }
    }
    suspend fun deleteDocumentFull(id: String): Boolean = withContext(VaultDispatcher.dispatcher) {
        try {
            val deleted = handle?.deleteDocumentFull(context.filesDir.absolutePath, id) ?: false
            if (deleted) refreshAll()
            deleted
        } catch (e: Exception) {
            ErrorLogger.logException(context, TAG, "deleteDocumentFull failed", e); false
        }
    }
    suspend fun storeThumbnail(id: String, data: ByteArray): Boolean = withContext(VaultDispatcher.dispatcher) {
        try {
            handle?.storeThumbnail(context.filesDir.absolutePath, id, data)
            true
        } catch (e: Exception) {
            ErrorLogger.logException(context, TAG, "storeThumbnail failed", e); false
        }
    }
    suspend fun loadThumbnail(id: String): ByteArray? = withContext(VaultDispatcher.dispatcher) {
        try {
            handle?.loadThumbnail(context.filesDir.absolutePath, id)
        } catch (e: Exception) {
            ErrorLogger.logException(context, TAG, "loadThumbnail failed", e); null
        }
    }
    // -----------------------------------------------------------------------
    // Schema version
    // -----------------------------------------------------------------------
    suspend fun getSchemaVersion(): Long = withContext(VaultDispatcher.dispatcher) {
        handle?.getSchemaVersion() ?: 0
    }
    suspend fun setSchemaVersion(version: Long) = withContext(VaultDispatcher.dispatcher) {
        handle?.setSchemaVersion(version)
    }
    // -----------------------------------------------------------------------
    // Import
    // -----------------------------------------------------------------------
    fun isOpen(): Boolean = handle != null
    /** keeper: перечитать списки после правок, которые сами их не обновляют (updateCollection). */
    suspend fun refresh() = withContext(VaultDispatcher.dispatcher) { if (handle != null) refreshAll() }
    suspend fun mergeBackup(backupData: ByteArray, backupPassword: String): MergeStats? =
        withContext(VaultDispatcher.dispatcher) {
            try {
                val stats = handle?.mergeBackup(
                    context.filesDir.absolutePath,
                    backupData,
                    backupPassword,
                )
                if (stats != null) refreshAll()
                stats
            } catch (e: Exception) {
                ErrorLogger.logException(context, TAG, "mergeBackup failed", e); null
            }
        }
    /** keeper: снять согласованную копию прямо в файл (под замком ядра). Возвращает размер или null. */
    suspend fun exportBackupFile(out: java.io.File, password: String): Long? = withContext(VaultDispatcher.dispatcher) {
        val h = handle ?: return@withContext null
        try {
            h.exportBackupFile(encryptionDir.absolutePath, databaseDir.absolutePath, filesDir.absolutePath, password, out.absolutePath).toLong()
        } catch (e: kotlin.Exception) { ErrorLogger.logException(context, TAG, "exportBackupFile failed", e); null }
    }

    sealed class MergeOutcome {
        data class Ok(val stats: MergeStats) : MergeOutcome()
        /** Копию не расшифровать паролем (на другом устройстве сменили пароль). */
        object WrongPassword : MergeOutcome()
        data class Failed(val reason: String) : MergeOutcome()
    }

    /** keeper: слить копию из файла; различает «не тот пароль» и прочие сбои. */
    suspend fun mergeBackupFile(f: java.io.File, password: String): MergeOutcome = withContext(VaultDispatcher.dispatcher) {
        val h = handle ?: return@withContext MergeOutcome.Failed(tr("хранилище заблокировано"))
        try {
            val st = h.mergeBackupFile(context.filesDir.absolutePath, f.absolutePath, password)
            refreshAll(); MergeOutcome.Ok(st)
        } catch (e: uniffi.vault_native.Exception.AuthenticationFailed) {
            MergeOutcome.WrongPassword
        } catch (e: kotlin.Exception) {
            ErrorLogger.logException(context, TAG, "mergeBackupFile failed", e); MergeOutcome.Failed(e.javaClass.simpleName)
        }
    }

    // -----------------------------------------------------------------------
    // Internal helpers
    // -----------------------------------------------------------------------
    private suspend fun refreshAll() {
        _documents.value = listDocuments()
        _collections.value = listCollectionsInternal()
        _tags.value = listTagsInternal()
    }
    private suspend fun listCollectionsInternal(): List<Collection> = withContext(VaultDispatcher.dispatcher) {
        handle?.listCollections()?.map { it.toUiModel() } ?: emptyList()
    }
    private suspend fun listTagsInternal(): List<Tag> = withContext(VaultDispatcher.dispatcher) {
        handle?.listTags()?.map { it.toUiModel() } ?: emptyList()
    }
    companion object {
        private const val TAG = "VaultRepository"
    }
}
// ---------------------------------------------------------------------------
// Mapping extensions between FFI types and UI models
// ---------------------------------------------------------------------------
fun DocumentRow.toUiModel() = Document(
    id = id,
    title = title,
    fileName = fileName,
    mimeType = mimeType,
    filePath = filePath,
    fileSize = fileSize,
    pageCount = pageCount,
    author = author,
    description = description,
    thumbnailPath = thumbnailPath,
    importedAt = importedAt,
    lastOpenedAt = lastOpenedAt,
    modifiedAt = modifiedAt,
    isFavorite = isFavorite,
    isConflict = isConflict,
    conflictWith = conflictWith,
    collectionId = collectionId,
    encryptionIv = encryptionIv,
    currentPage = currentPage,
    readingPosition = readingPosition,
    barcodeFormat = barcodeFormat,
    barcodeValue = barcodeValue,
    contentHash = contentHash,
)
fun Document.toFfi() = DocumentRow(
    id = id,
    title = title,
    fileName = fileName,
    mimeType = mimeType,
    filePath = filePath,
    fileSize = fileSize,
    pageCount = pageCount,
    author = author,
    description = description,
    thumbnailPath = thumbnailPath,
    importedAt = importedAt,
    lastOpenedAt = lastOpenedAt,
    modifiedAt = modifiedAt,
    isFavorite = isFavorite,
    isConflict = isConflict,
    conflictWith = conflictWith,
    collectionId = collectionId,
    encryptionIv = encryptionIv,
    currentPage = currentPage,
    readingPosition = readingPosition,
    barcodeFormat = barcodeFormat,
    barcodeValue = barcodeValue,
    contentHash = contentHash,
)
fun CollectionRow.toUiModel() = Collection(
    id = id,
    name = name,
    icon = icon,
    sortOrder = sortOrder,
    parentId = parentId,
)
fun Collection.toFfi() = CollectionRow(
    id = id,
    name = name,
    icon = icon,
    sortOrder = sortOrder,
    parentId = parentId,
)
fun TagRow.toUiModel() = Tag(
    id = id,
    name = name,
    color = color,
)
fun Tag.toFfi() = TagRow(
    id = id,
    name = name,
    color = color,
)
