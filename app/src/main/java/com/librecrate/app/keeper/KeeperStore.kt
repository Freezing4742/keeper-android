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

    /** Номер поколения данных: растёт при каждом изменении. Синхронизация выгружает копию, пока её номер отстаёт. */
    fun generation(): Long = prefs().getLong("gen", 1)
    /** Отметить изменение (и для синхронизации, и для подписчиков) — без зависимости от экрана. */
    fun touched() { prefs().edit().putLong("gen", generation() + 1).commit(); _changed.tryEmit(Unit) }

    /** Выполнить блок, пока никакая операция «Хранителя» не идёт (снятие копии, слияние). */
    suspend fun <T> exclusive(block: suspend () -> T): T = lock.withLock { block() }

    /**
     * categories — показываемые на главной; all — все живые категории (и скрытые: их документы открываются из поиска,
     * а сами категории возвращаются из каталога); state — состояние постоянных категорий ("hidden"/"removed"/"shown");
     * config — свои поля, порядок и напоминание категорий.
     */
    data class Snapshot(
        val categories: List<Pair<CategoryDef, Collection>>, val cards: List<Card>,
        val all: List<Pair<CategoryDef, Collection>> = categories,
        val state: Map<String, String> = emptyMap(),
        val config: Map<String, CatConfig> = emptyMap(),
    ) {
        fun def(catId: String?): CategoryDef? = all.firstOrNull { it.second.id == catId }?.first
        fun cfg(catId: String?): CatConfig? = config[catId]
        fun isHidden(catId: String) = state[catId] == STATE_HIDDEN
    }

    val snapshot: Flow<Snapshot> = combine(vault.collections, vault.documents) { cols, docs ->
        val tombs = docs.filter { it.mimeType == MIME_TOMB }.map { it.title }.toSet()
        val revived = revivedCategories(docs)
        // имя категории — из служебного документа (сливается «последняя правка побеждает»), иначе из самой категории
        val names = docs.filter { it.mimeType == MIME_CATNAME }.associate { it.id.removePrefix(CATNAME_PREFIX) to it.title }
        val state = docs.filter { it.mimeType == MIME_CATSTATE }.associate { it.id.removePrefix(CATSTATE_PREFIX) to it.title }
        val config = buildCatConfigs(docs)
        val all = cols.filter { "col:${it.id}" !in tombs || it.id in revived }.map { c -> names[c.id]?.takeIf { it.isNotBlank() }?.let { c.copy(name = it) } ?: c }
            .sortedWith(compareBy({ it.sortOrder }, { it.name })).map { categoryDef(it) to it }
        val visible = all.filter { state[it.second.id] != STATE_HIDDEN && state[it.second.id] != STATE_REMOVED }
        Snapshot(visible, buildCards(docs.filter { it.id !in tombs }), all, state, config)
    }

    /** Постоянные категории, возвращённые из каталога после удаления надгробием (версии до 1.3 удаляли так). */
    private fun revivedCategories(docs: List<Document>): Set<String> {
        val tombAt = docs.filter { it.mimeType == MIME_TOMB && it.title.startsWith("col:") }
            .groupBy { it.title.removePrefix("col:") }.mapValues { (_, l) -> l.maxOf { it.modifiedAt } }
        return docs.filter { it.mimeType == MIME_CATSTATE && it.title == STATE_SHOWN }
            .map { it.id.removePrefix(CATSTATE_PREFIX) to it.modifiedAt }
            .filter { (id, at) -> isFixedCategory(id) && (tombAt[id] ?: Long.MAX_VALUE) < at }.map { it.first }.toSet()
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
        touched(); id
    }

    suspend fun renameCategory(c: Collection, name: String) = lock.withLock {
        val n = name.trim()
        vault.updateCollection(c.id, n, c.icon, c.sortOrder, c.parentId)
        // переименование — служебным документом с постоянным id: при слиянии побеждает более поздняя правка
        val id = CATNAME_PREFIX + c.id
        val doc = vault.getDocument(id) ?: vault.importDocument(id, n, "keeper-catname:${c.id}".toByteArray(), MIME_CATNAME, "", "", null)?.let { vault.getDocument(it) }
        doc?.let { save(it, n, "", null) }
        vault.refresh(); touched()
    }

    /** Удалить можно только пустую категорию. Постоянную (базовую или из каталога) — только убрать с главной. */
    suspend fun deleteCategory(c: Collection, cards: List<Card>): Boolean = lock.withLock {
        if (cards.any { it.categoryId == c.id }) return@withLock false
        if (isFixedCategory(c.id)) { setStateLocked(c.id, STATE_REMOVED); vault.refresh(); touched(); return@withLock true }
        tombLocked("col:${c.id}")
        vault.deleteCollection(c.id).also { touched() }
    }

    /** Скрыть категорию с документами (данные остаются; вернуть — в каталоге). */
    suspend fun hideCategory(id: String) = lock.withLock { setStateLocked(id, STATE_HIDDEN); vault.refresh(); touched() }

    /** Показать скрытую или добавить из каталога (категория с постоянным id создаётся, если её ещё нет). */
    suspend fun showCategory(id: String) = lock.withLock {
        val cols = vault.listCollections()
        val docs = vault.listDocuments()
        val tombed = docs.any { it.mimeType == MIME_TOMB && it.title == "col:$id" }
        if (cols.none { it.id == id }) {
            val def = knownCategory(id) ?: return@withLock
            vault.addCollection(Collection(id = id, name = def.name, icon = def.icon, sortOrder = (cols.maxOfOrNull { it.sortOrder } ?: 0) + 1))
        }
        // отметка «показана» нужна, только если категорию раньше скрывали/убирали или удаляли надгробием
        if (tombed || docs.any { it.id == CATSTATE_PREFIX + id }) setStateLocked(id, STATE_SHOWN)
        vault.refresh(); touched()
    }

    /**
     * Изменить настройки полей категории (свои поля, скрытые, порядок, напоминание): [changes] накладываются на
     * текущие (пустое значение — удаление), у изменённых — новая отметка времени (слияние по полям).
     */
    suspend fun saveCatConfig(catId: String, changes: Map<String, String>) = lock.withLock {
        val id = CATFIELDS_PREFIX + catId
        val doc = vault.getDocument(id) ?: vault.importDocument(id, catId, "keeper-catfields:$catId".toByteArray(), MIME_CATFIELDS, "", "", null)?.let { vault.getDocument(it) }
            ?: return@withLock false
        val cur = buildCards(listOf(doc.copy(mimeType = MIME_CARD))).firstOrNull()
        val old = cur?.fields ?: emptyMap()
        val values = (old + changes).filterValues { it.isNotBlank() }
        val times = stampFields(old, values, cur?.fieldTimes ?: emptyMap())
        save(doc, catId, cardJson(values, 0, emptyList(), emptyMap(), times), null).also { touched() }
    }

    private suspend fun setStateLocked(id: String, state: String) {
        val did = CATSTATE_PREFIX + id
        val doc = vault.getDocument(did) ?: vault.importDocument(did, state, "keeper-catstate:$id".toByteArray(), MIME_CATSTATE, "", "", null)?.let { vault.getDocument(it) }
        doc?.let { save(it, state, "", null) }
    }

    private fun buildCatConfigs(docs: List<Document>): Map<String, CatConfig> =
        docs.filter { it.mimeType == MIME_CATFIELDS }.mapNotNull { d ->
            val f = buildCards(listOf(d.copy(mimeType = MIME_CARD))).firstOrNull()?.fields ?: return@mapNotNull null
            d.id.removePrefix(CATFIELDS_PREFIX) to CatConfig.parse(f)
        }.toMap()

    suspend fun createCard(categoryId: String, fields: Map<String, String>, remindDays: Int): String? = lock.withLock {
        val id = UUID.randomUUID().toString()
        val title = titleOf(categoryId, fields) ?: tr("Документ")
        val times = stampFields(emptyMap(), fields, emptyMap())
        val json = cardJson(fields, remindDays, emptyList(), emptyMap(), times)
        val got = vault.importDocument(
            id = id, title = title, fileData = "keeper-card:$id".toByteArray(), mimeType = MIME_CARD,
            author = "", description = json, textContent = searchText(fields),
        ) ?: return@withLock null
        val doc = vault.getDocument(got) ?: return@withLock null
        save(doc, title, json, categoryId)
        touched(); got
    }

    /**
     * Сохранить правку карточки. [changed] — только поля, которые человек изменил в форме: они накладываются на
     * текущие поля карточки (форма, открытая до синхронизации, не затирает пришедшие с другого устройства правки).
     */
    suspend fun updateCard(card: Card, categoryId: String?, changed: Map<String, String>, remindDays: Int,
                           order: List<String>? = null,
                           labels: Map<String, String>? = null) = lock.withLock {
        val fresh = vault.getDocument(card.id) ?: return@withLock false
        val cur = buildCards(listOf(fresh)).firstOrNull() ?: card
        val fields = cur.fields + changed
        val times = stampFields(cur.fields, fields, cur.fieldTimes)
        val ord = order ?: card.pages.map { it.doc.id }
        val lab = labels ?: card.pages.associate { it.doc.id to it.label }
        val cat = categoryId ?: fresh.collectionId
        val ok = save(fresh, titleOf(cat, fields) ?: tr("Документ"), cardJson(fields, remindDays, ord, lab, times), cat)
        // страницы переезжают вместе с карточкой в другую категорию
        if (categoryId != null && categoryId != fresh.collectionId) card.pages.forEach { p ->
            vault.getDocument(p.doc.id)?.let { save(it, it.title, it.description, categoryId, it.author) }
        }
        touched(); ok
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
        val cur = buildCards(listOf(fresh)).firstOrNull() ?: card
        save(fresh, fresh.title, cardJson(cur.fields, cur.remindDays, order, labels, cur.fieldTimes), fresh.collectionId)
        touched(); AddResult.Ok(doc.id)
    }

    suspend fun deletePage(card: Card, page: Page) = lock.withLock {
        tombLocked(page.doc.id)
        vault.deleteDocumentFull(page.doc.id)
        vault.getDocument(card.id)?.let { fresh ->
            val rest = card.pages.filter { it.doc.id != page.doc.id }
            val cur = buildCards(listOf(fresh)).firstOrNull() ?: card
            save(fresh, fresh.title, cardJson(cur.fields, cur.remindDays, rest.map { it.doc.id }, rest.associate { it.doc.id to it.label }, cur.fieldTimes), fresh.collectionId)
        }
        touched()
    }

    suspend fun deleteCard(card: Card) = lock.withLock {
        card.pages.forEach { tombLocked(it.doc.id); vault.deleteDocumentFull(it.doc.id) }
        tombLocked(card.id)
        vault.deleteDocumentFull(card.id)
        touched()
    }

    /**
     * После слияния с копией из облака: применить удаления, сделанные на других устройствах, и навести порядок.
     * Возвращает число карточек, удалённых здесь по чужому удалению (показываем человеку).
     */
    suspend fun applyTombstones(): Int = lock.withLock { applyTombstonesLocked() }

    private suspend fun applyTombstonesLocked(): Int {
        var removedCards = 0
        val docs = vault.listDocuments()
        val ids = docs.associateBy { it.id }
        val tombs = docs.filter { it.mimeType == MIME_TOMB }.map { it.title }.toSet()
        val cols = vault.listCollections().map { it.id }.toSet()
        val revived = revivedCategories(docs)
        tombs.forEach { t ->
            if (t.startsWith("col:")) { val c = t.removePrefix("col:"); if (c in cols && c !in revived) vault.deleteCollection(c) }
            else ids[t]?.let { d -> if (d.mimeType == MIME_CARD) removedCards++; vault.deleteDocumentFull(t) }
        }
        // порядок после слияния: страницы удалённых карточек — удалить; карточки без существующей категории
        // (категорию удалили на другом устройстве, пока сюда добавляли документ) — в «Восстановленные», а не в никуда
        val left = vault.listDocuments()
        val liveCols = vault.listCollections().map { it.id }.toSet() - (tombs.filter { it.startsWith("col:") }.map { it.removePrefix("col:") }.toSet() - revived)
        val cardIds = left.filter { it.mimeType == MIME_CARD }.map { it.id }.toSet()
        left.filter { it.author.startsWith(PAGE_PREFIX) && it.author.removePrefix(PAGE_PREFIX) !in cardIds }.forEach { p ->
            tombLocked(p.id); vault.deleteDocumentFull(p.id)
        }
        val homeless = left.filter { it.mimeType == MIME_CARD && (it.collectionId == null || it.collectionId !in liveCols) }
        if (homeless.isNotEmpty()) {
            if (RESTORED_ID !in liveCols) vault.addCollection(Collection(id = RESTORED_ID, name = tr("Восстановленные"), icon = "folder", sortOrder = 999))
            homeless.forEach { c ->
                save(c, c.title, c.description, RESTORED_ID)
                left.filter { it.author == PAGE_PREFIX + c.id }.forEach { p -> save(p, p.title, p.description, RESTORED_ID, p.author) }
            }
        }
        vault.refresh()
        return removedCards
    }

    /** При запуске: подобрать остатки операций, прерванных падением (страницы без карточки, карточка без категории). */
    suspend fun tidy() = lock.withLock { if (vault.isOpen()) applyTombstonesLocked() }

    suspend fun pageBytes(page: Page): ByteArray? = vault.exportDocumentFile(page.doc.id)
    suspend fun thumbnail(docId: String): ByteArray? = vault.loadThumbnail(docId)

    // ------------------------------------------------------------------ внутреннее

    private suspend fun tombLocked(id: String) {
        val tid = "t-" + UUID.randomUUID()
        vault.importDocument(tid, id, "tomb:$id".toByteArray(), MIME_TOMB, "", "", null)
    }

    private suspend fun save(d: Document, title: String, description: String, collectionId: String?, author: String = d.author) =
        vault.updateDocumentFull(d.id, title, author, description, collectionId, d.isFavorite, false, null, d.currentPage, d.readingPosition)

    /** Текст для поиска ядра: без секретов ("s.") и описаний своих полей ("~"). */
    private fun searchText(f: Map<String, String>) = searchableValues(f).joinToString("\n")

    suspend fun current(): Snapshot = snapshot.first()
}
