package com.librecrate.app.keeper

import android.content.Context
import android.net.Uri
import com.librecrate.app.data.import.DocumentImporter
import com.librecrate.app.data.model.Collection
import com.librecrate.app.data.model.Document
import com.librecrate.app.data.vault.VaultRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/** Операции «Хранителя» над зашифрованным хранилищем. Все вызовы — из корутин; хранилище открыто (сессия разблокирована). */
class KeeperStore(
    private val context: Context,
    private val vault: VaultRepository,
    private val importer: DocumentImporter,
) {
    private val lock = Mutex()
    private val _changed = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    /** Срабатывает после каждого локального изменения — по нему запускается синхронизация. */
    val changed: SharedFlow<Unit> = _changed.asSharedFlow()

    data class Snapshot(val categories: List<Pair<CategoryDef, Collection>>, val cards: List<Card>)

    val snapshot: Flow<Snapshot> = combine(vault.collections, vault.documents) { cols, docs ->
        val tombs = docs.filter { it.mimeType == MIME_TOMB }.map { it.title }.toSet()
        val cats = cols.filter { "col:${it.id}" !in tombs }.sortedWith(compareBy({ it.sortOrder }, { it.name })).map { categoryDef(it) to it }
        Snapshot(cats, buildCards(docs.filter { it.id !in tombs }))
    }

    private fun prefs() = context.getSharedPreferences("keeper", Context.MODE_PRIVATE)

    /** Базовые категории с постоянными id — один раз на устройство (удалённые пользователем не возвращаем). */
    suspend fun seedCategories() = lock.withLock {
        if (prefs().getBoolean("seeded", false)) return@withLock
        val have = vault.listCollections().map { it.id }.toSet()
        BASE_CATEGORIES.forEachIndexed { i, c ->
            if (c.id !in have) vault.addCollection(Collection(id = c.id, name = c.name, icon = c.icon, sortOrder = i))
        }
        prefs().edit().putBoolean("seeded", true).apply()
    }

    suspend fun addCategory(name: String): String = lock.withLock {
        val id = "c-" + UUID.randomUUID()
        val order = (vault.listCollections().maxOfOrNull { it.sortOrder } ?: 0) + 1
        vault.addCollection(Collection(id = id, name = name.trim(), icon = "folder", sortOrder = order))
        _changed.tryEmit(Unit); id
    }

    suspend fun renameCategory(c: Collection, name: String) = lock.withLock {
        vault.updateCollection(c.id, name.trim(), c.icon, c.sortOrder, c.parentId); vault.refresh(); _changed.tryEmit(Unit)
    }

    /** Удалить можно только пустую категорию. */
    suspend fun deleteCategory(c: Collection, cards: List<Card>): Boolean = lock.withLock {
        if (cards.any { it.categoryId == c.id }) return@withLock false
        tombLocked("col:${c.id}")
        vault.deleteCollection(c.id).also { _changed.tryEmit(Unit) }
    }

    suspend fun createCard(categoryId: String, fields: Map<String, String>, remindDays: Int): String? = lock.withLock {
        val id = UUID.randomUUID().toString()
        val title = titleOf(fields)
        val got = vault.importDocument(
            id = id, title = title, fileData = "keeper-card:$id".toByteArray(), mimeType = MIME_CARD,
            author = "", description = cardJson(fields, remindDays, emptyList(), emptyMap()), textContent = searchText(fields),
        ) ?: return@withLock null
        val doc = vault.getDocument(got) ?: return@withLock null
        save(doc, title, cardJson(fields, remindDays, emptyList(), emptyMap()), categoryId)
        _changed.tryEmit(Unit); got
    }

    suspend fun updateCard(card: Card, categoryId: String?, fields: Map<String, String>, remindDays: Int,
                           order: List<String> = card.pages.map { it.doc.id },
                           labels: Map<String, String> = card.pages.associate { it.doc.id to it.label }) = lock.withLock {
        val fresh = vault.getDocument(card.id) ?: return@withLock false
        val ok = save(fresh, titleOf(fields), cardJson(fields, remindDays, order, labels), categoryId ?: fresh.collectionId)
        // страницы переезжают вместе с карточкой в другую категорию
        if (categoryId != null && categoryId != fresh.collectionId) card.pages.forEach { p ->
            vault.getDocument(p.doc.id)?.let { save(it, it.title, it.description, categoryId, it.author) }
        }
        _changed.tryEmit(Unit); ok
    }

    sealed class AddResult { data class Ok(val pageId: String) : AddResult(); object Failed : AddResult(); object ElsewhereDuplicate : AddResult() }

    /** Добавить страницу (фото или PDF) к карточке. Файл шифруется ядром; временные копии удаляет импортёр/вызывающий. */
    suspend fun addPage(card: Card, uri: Uri, mime: String, label: String): AddResult = lock.withLock {
        val res = importer.importDocument(uri, mime) ?: return@withLock AddResult.Failed
        val doc = when (res) {
            is DocumentImporter.ImportResult.Success -> res.document
            is DocumentImporter.ImportResult.Duplicate -> {
                val d = res.document
                if (d.author.startsWith(PAGE_PREFIX) && d.author != PAGE_PREFIX + card.id) return@withLock AddResult.ElsewhereDuplicate
                d
            }
        }
        save(doc, label.ifBlank { doc.title }, "", card.categoryId, PAGE_PREFIX + card.id)
        val fresh = vault.getDocument(card.id) ?: return@withLock AddResult.Failed
        val order = card.pages.map { it.doc.id }.filter { it != doc.id } + doc.id
        val labels = card.pages.associate { it.doc.id to it.label } + (doc.id to label)
        save(fresh, fresh.title, cardJson(card.fields, card.remindDays, order, labels), fresh.collectionId)
        _changed.tryEmit(Unit); AddResult.Ok(doc.id)
    }

    suspend fun deletePage(card: Card, page: Page) = lock.withLock {
        tombLocked(page.doc.id)
        vault.deleteDocumentFull(page.doc.id)
        vault.getDocument(card.id)?.let { fresh ->
            val rest = card.pages.filter { it.doc.id != page.doc.id }
            save(fresh, fresh.title, cardJson(card.fields, card.remindDays, rest.map { it.doc.id }, rest.associate { it.doc.id to it.label }), fresh.collectionId)
        }
        _changed.tryEmit(Unit)
    }

    suspend fun deleteCard(card: Card) = lock.withLock {
        card.pages.forEach { tombLocked(it.doc.id); vault.deleteDocumentFull(it.doc.id) }
        tombLocked(card.id)
        vault.deleteDocumentFull(card.id)
        _changed.tryEmit(Unit)
    }

    /** После слияния с копией из облака: применить удаления, сделанные на других устройствах. */
    suspend fun applyTombstones() = lock.withLock {
        val docs = vault.listDocuments()
        val ids = docs.associateBy { it.id }
        val tombs = docs.filter { it.mimeType == MIME_TOMB }.map { it.title }
        val cols = vault.listCollections().map { it.id }.toSet()
        tombs.forEach { t ->
            if (t.startsWith("col:")) { val c = t.removePrefix("col:"); if (c in cols) vault.deleteCollection(c) }
            else if (ids.containsKey(t)) vault.deleteDocumentFull(t)
        }
    }

    suspend fun pageBytes(page: Page): ByteArray? = vault.exportDocumentFile(page.doc.id)
    suspend fun thumbnail(docId: String): ByteArray? = vault.loadThumbnail(docId)

    // ------------------------------------------------------------------ внутреннее

    private suspend fun tombLocked(id: String) {
        val tid = "t-" + UUID.randomUUID()
        vault.importDocument(tid, id, "tomb:$id".toByteArray(), MIME_TOMB, "", "", null)
    }

    private suspend fun save(d: Document, title: String, description: String, collectionId: String?, author: String = d.author) =
        vault.updateDocumentFull(d.id, title, author, description, collectionId, d.isFavorite, false, null, d.currentPage, d.readingPosition)

    private fun titleOf(f: Map<String, String>) =
        listOf("owner", "title", "model", "address", "number").firstNotNullOfOrNull { f[it]?.trim()?.takeIf { s -> s.isNotEmpty() } } ?: "Документ"

    private fun searchText(f: Map<String, String>) = f.values.joinToString("\n")

    suspend fun current(): Snapshot = snapshot.first()
}
