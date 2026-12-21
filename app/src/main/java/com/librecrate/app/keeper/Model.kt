package com.librecrate.app.keeper

import androidx.compose.ui.graphics.Color
import com.librecrate.app.data.model.Collection
import com.librecrate.app.data.model.Document
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/*
 * Модель «Хранителя» поверх хранилища LibreCrate (всё лежит в зашифрованной SQLCipher-базе и зашифрованных файлах):
 *  - категория = коллекция LibreCrate; базовые категории имеют постоянные id, чтобы на разных устройствах не плодились копии;
 *  - карточка документа = служебный документ MIME_CARD; поля карточки — JSON в description (переносится при синхронизации,
 *    побеждает более свежая правка — см. merge.rs);
 *  - страница (фото/PDF) = обычный документ LibreCrate с author = "kp:<id карточки>";
 *  - удаление = служебный документ MIME_TOMB с title = id удалённого (на других устройствах удаление применяется после слияния).
 */
const val MIME_CARD = "application/x-keeper-card"
const val MIME_TOMB = "application/x-keeper-tomb"
const val PAGE_PREFIX = "kp:"
/** Имя категории: служебный документ с id CATNAME_PREFIX + id категории, title = имя. */
const val MIME_CATNAME = "application/x-keeper-catname"
const val CATNAME_PREFIX = "cn-"
/** Категория для карточек, чья категория удалена на другом устройстве. */
const val RESTORED_ID = "k-restored"

data class FieldDef(val key: String, val label: String, val kind: FieldKind = FieldKind.TEXT, val wide: Boolean = false)
enum class FieldKind { TEXT, DATE, MULTILINE, NUMBER }

data class CatStyle(val bg: Color, val fg: Color)

data class CategoryDef(
    val id: String, val name: String, val icon: String, val style: CatStyle,
    val fields: List<FieldDef>, val note: Boolean = false, val defaultRemindDays: Int = 90,
)

private val F_OWNER = FieldDef("owner", tr("ФИО"), wide = true)
private val F_NUMBER = FieldDef("number", tr("Номер"))
private val F_ISSUED = FieldDef("issued", tr("Выдан"), FieldKind.DATE)
private val F_EXPIRES = FieldDef("expires", tr("Действует до"), FieldKind.DATE)
private val F_NOTE = FieldDef("note", tr("Заметка"), FieldKind.MULTILINE, wide = true)

object Icons {
    val paths = mapOf(
        "pass" to "M6 3h10a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H6zM12 13a3 3 0 1 0 0-6 3 3 0 0 0 0 6zM9 17h6",
        "id" to "M3 6h18v12H3zM8.5 13a2 2 0 1 0 0-4 2 2 0 0 0 0 4zM6 16c.6-1.4 1.6-2 2.5-2s1.9.6 2.5 2M14 10h4M14 13h3",
        "car" to "M5 16l1.5-5h11L19 16M4 16h16v3H4zM7 19v1.5M17 19v1.5M7.5 13.5h.01M16.5 13.5h.01",
        "note" to "M6 3h9l4 4v14H6zM14 3v5h5M9 13h6M9 17h4",
        "visa" to "M4 5h16v14H4zM8 9l2 6 2-6M14 9h3M14 12h3M14 15h3",
        "med" to "M12 21s-7-4.5-7-10a4 4 0 0 1 7-2.6A4 4 0 0 1 19 11c0 5.5-7 10-7 10zM12 9v5M9.5 11.5h5",
        "auto" to "M4 7h12l4 4v6H4zM7.5 19.5a1.5 1.5 0 1 0 0-3 1.5 1.5 0 0 0 0 3zM16.5 19.5a1.5 1.5 0 1 0 0-3 1.5 1.5 0 0 0 0 3zM4 11h16",
        "card" to "M3 6h18v12H3zM3 10h18M7 15h4",
        "deal" to "M7 3h10v18H7zM10 8h4M10 12h4M10 16h2",
        "home" to "M4 11l8-7 8 7v9H4zM10 20v-5h4v5",
        "folder" to "M3 6h6l2 2h10v11H3z",
    )
    fun of(key: String) = Ic.path("cat-$key", paths[key] ?: paths.getValue("folder"))
}

private fun st(bg: Long, fg: Long) = CatStyle(Color(bg), Color(fg))

val BASE_CATEGORIES = listOf(
    CategoryDef("k-pass", tr("Загранпаспорта"), "pass", st(0xFFDCE8FF, 0xFF1B3FBF), listOf(
        F_OWNER, FieldDef("owner_lat", tr("ФИО латиницей"), wide = true), F_NUMBER, FieldDef("country", tr("Страна")),
        F_ISSUED, F_EXPIRES, FieldDef("authority", tr("Кем выдан"), wide = true)), defaultRemindDays = 180),
    CategoryDef("k-id", tr("Паспорта и ID"), "id", st(0xFFD7F3EC, 0xFF0E8A74), listOf(
        F_OWNER, F_NUMBER, FieldDef("birth", tr("Дата рождения"), FieldKind.DATE), F_ISSUED, F_EXPIRES,
        FieldDef("authority", tr("Кем выдан"), wide = true))),
    CategoryDef("k-drive", tr("Водительские права"), "car", st(0xFFFFE9D3, 0xFFC45A00), listOf(
        F_OWNER, F_NUMBER, FieldDef("cats", tr("Категории")), F_ISSUED, F_EXPIRES)),
    CategoryDef("k-notes", tr("Заметки"), "note", st(0xFFECE4FF, 0xFF6A3FD6), listOf(
        FieldDef("title", tr("Заголовок"), wide = true), FieldDef("text", tr("Текст"), FieldKind.MULTILINE, wide = true)), note = true, defaultRemindDays = 0),
    CategoryDef("k-visa", tr("Визы и ВНЖ"), "visa", st(0xFFE2F0FF, 0xFF1F6FB8), listOf(
        F_OWNER, FieldDef("country", tr("Страна")), FieldDef("type", tr("Тип")), F_NUMBER,
        FieldDef("from", tr("Действует с"), FieldKind.DATE), F_EXPIRES)),
    CategoryDef("k-med", tr("Медицина и страховки"), "med", st(0xFFFFE4EA, 0xFFB4234A), listOf(
        F_OWNER, FieldDef("company", tr("Страховая / клиника"), wide = true), FieldDef("number", tr("Номер полиса")),
        FieldDef("phone", tr("Телефон")), F_EXPIRES, F_NOTE)),
    CategoryDef("k-auto", tr("Авто"), "auto", st(0xFFFFF1CC, 0xFF8A6100), listOf(
        FieldDef("model", tr("Марка и модель"), wide = true), FieldDef("plate", tr("Госномер")), FieldDef("vin", "VIN"),
        FieldDef("number", tr("Номер документа")), F_EXPIRES)),
    CategoryDef("k-bank", tr("Банк и карты"), "card", st(0xFFE3F6E0, 0xFF2E7D32), listOf(
        F_OWNER, FieldDef("bank", tr("Банк")), F_NUMBER, F_EXPIRES, F_NOTE)),
    CategoryDef("k-deal", tr("Договоры"), "deal", st(0xFFEEF1F6, 0xFF3E4C66), listOf(
        FieldDef("title", tr("Название"), wide = true), FieldDef("party", tr("Сторона")), F_NUMBER,
        FieldDef("date", tr("Дата"), FieldKind.DATE), F_EXPIRES, F_NOTE)),
    CategoryDef("k-home", tr("Жильё"), "home", st(0xFFE6F7FA, 0xFF0B7285), listOf(
        FieldDef("address", tr("Адрес"), wide = true), F_NUMBER, FieldDef("date", tr("Дата"), FieldKind.DATE), F_EXPIRES, F_NOTE), defaultRemindDays = 30),
)

private val CUSTOM_STYLES = listOf(st(0xFFDCE8FF, 0xFF1B3FBF), st(0xFFD7F3EC, 0xFF0E8A74), st(0xFFFFE9D3, 0xFFC45A00), st(0xFFECE4FF, 0xFF6A3FD6), st(0xFFFFE4EA, 0xFFB4234A))
private val CUSTOM_FIELDS = listOf(F_OWNER, F_NUMBER, F_EXPIRES, F_NOTE)

/** Категория для показа: базовая (по id) или своя (поля по умолчанию). */
fun categoryDef(c: Collection): CategoryDef =
    BASE_CATEGORIES.firstOrNull { it.id == c.id }?.copy(name = c.name)
        ?: CategoryDef(c.id, c.name, if (Icons.paths.containsKey(c.icon)) c.icon else "folder",
            CUSTOM_STYLES[Math.floorMod(c.id.hashCode(), CUSTOM_STYLES.size)], CUSTOM_FIELDS)

data class Page(val doc: Document, val label: String) {
    val isPdf get() = doc.mimeType == "application/pdf"
}

data class Card(
    val doc: Document,
    val fields: Map<String, String>,
    val remindDays: Int,
    val pages: List<Page>,
    /** Время правки каждого поля (мс). */
    val fieldTimes: Map<String, Long> = emptyMap(),
) {
    val id get() = doc.id
    val categoryId get() = doc.collectionId
    val title: String get() = fields["owner"]?.takeIf { it.isNotBlank() } ?: fields["title"]?.takeIf { it.isNotBlank() }
        ?: fields["model"]?.takeIf { it.isNotBlank() } ?: fields["address"]?.takeIf { it.isNotBlank() } ?: doc.title.ifBlank { tr("Без названия") }
    val expires: LocalDate? get() = fields["expires"]?.let { parseDate(it) }
    fun daysLeft(today: LocalDate = LocalDate.now()): Long? = expires?.let { ChronoUnit.DAYS.between(today, it) }
    val isExpired get() = (daysLeft() ?: 1) < 0
    val isExpiringSoon get() = remindDays > 0 && daysLeft().let { it != null && it in 0..remindDays.toLong() }
    val maskedNumber: String? get() = fields["number"]?.trim()?.takeIf { it.isNotEmpty() }?.let { mask(it) }

    /** JSON карточки для description. */
    fun toJson(order: List<String> = pages.map { it.doc.id }, labels: Map<String, String> = pages.associate { it.doc.id to it.label }) =
        cardJson(fields, remindDays, order, labels)
}

fun cardJson(fields: Map<String, String>, remindDays: Int, order: List<String>, labels: Map<String, String>, times: Map<String, Long> = emptyMap()): String =
    JSONObject().apply {
        put("v", 1)
        put("f", JSONObject().apply { fields.forEach { (k, v) -> if (v.isNotBlank()) put(k, v.trim()) } })
        // время правки каждого поля: при синхронизации карточка сливается по полям (ядро, merge.rs)
        put("ft", JSONObject().apply { times.forEach { (k, t) -> put(k, t) } })
        put("remind", remindDays)
        put("pages", JSONArray(order))
        put("labels", JSONObject().apply { labels.forEach { (k, v) -> if (v.isNotBlank()) put(k, v) } })
    }.toString()

/** Разбор всех документов хранилища в карточки. Страницы без карточки и сломанный JSON не роняют список. */
fun buildCards(docs: List<Document>): List<Card> {
    val pagesByCard = docs.filter { it.author.startsWith(PAGE_PREFIX) }.groupBy { it.author.removePrefix(PAGE_PREFIX) }
    return docs.filter { it.mimeType == MIME_CARD }.map { d ->
        val j = runCatching { JSONObject(d.description) }.getOrNull() ?: JSONObject()
        val f = j.optJSONObject("f")
        val fields = buildMap { f?.keys()?.forEach { k -> put(k, f.optString(k)) } }
        val order = j.optJSONArray("pages")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList()
        val labels = j.optJSONObject("labels")
        val own = pagesByCard[d.id].orEmpty()
        val sorted = own.sortedWith(compareBy<Document>({ order.indexOf(it.id).let { i -> if (i < 0) Int.MAX_VALUE else i } }, { it.importedAt }))
        val ft = j.optJSONObject("ft")
        val times = buildMap { ft?.keys()?.forEach { k -> put(k, ft.optLong(k)) } }
        Card(d, fields, j.optInt("remind", 90), sorted.mapIndexed { i, p ->
            Page(p, labels?.optString(p.id)?.takeIf { it.isNotBlank() } ?: if (p.mimeType == "application/pdf") "PDF" else trf("Стр. {0}", i + 1))
        }, times)
    }
}

private val RU = DateTimeFormatter.ofPattern("dd.MM.uuuu").withResolverStyle(java.time.format.ResolverStyle.STRICT)
fun parseDate(s: String): LocalDate? = s.trim().let { v ->
    runCatching { LocalDate.parse(v) }.getOrNull() ?: runCatching { LocalDate.parse(v, RU) }.getOrNull()
}
/** Дата для показа — в формате языка: ru/de дд.мм.гггг, en — по стране телефона («Dec 21, 2026» / «21 Dec 2026»). */
fun showDate(s: String): String = parseDate(s)?.let { fmtDate(it) } ?: s
fun fmtDate(d: LocalDate): String = if (I18n.lang == 1)
    d.format(DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM).withLocale(java.util.Locale.getDefault()))
    else d.format(RU)
/** Дата в поле ввода: всегда дд.мм.гггг (как подсказывает маска). */
fun inputDate(s: String): String = parseDate(s)?.format(RU) ?: s

fun mask(n: String): String {
    val clean = n.trim()
    if (clean.length <= 5) return clean
    val head = clean.takeWhile { !it.isDigit() }.trim().take(3)
    return (if (head.isNotEmpty()) "$head " else "") + "••• " + clean.takeLast(4)
}

fun plural(n: Long, one: String, few: String, many: String): String {
    val m10 = n % 10; val m100 = n % 100
    val w = if (!I18n.isRu) (if (n == 1L) one else many)   // en/de: один / много
        else when { m10 == 1L && m100 != 11L -> one; m10 in 2..4 && m100 !in 12..14 -> few; else -> many }
    return "$n $w"
}

fun leftText(days: Long): String = when {
    days < 0 -> tr("истёк")
    days == 0L -> tr("истекает сегодня")
    days < 60 -> tr("через ") + plural(days, tr("день"), tr("дня"), tr("дней"))
    days < 730 -> tr("через ") + plural(days / 30, tr("месяц"), tr("месяца"), tr("месяцев"))
    // по-английски «2+ years», а не «more 2 years»
    else -> if (I18n.lang == 1) "${days / 365}+ " + (if (days / 365 == 1L) "year" else "years")
        else tr("ещё ") + plural(days / 365, tr("год"), tr("года"), tr("лет"))
}

fun docsCount(n: Int, note: Boolean) = if (note) plural(n.toLong(), tr("заметка"), tr("заметки"), tr("заметок")) else plural(n.toLong(), tr("документ"), tr("документа"), tr("документов"))

/** Ввод даты: цифры, точки ставятся сами (дд.мм.гггг). Стирание не мешаем. */
fun dateMask(old: String, new: String): String {
    if (new.length < old.length) return new
    val d = new.filter(Char::isDigit).take(8)
    return buildString { d.forEachIndexed { i, c -> if (i == 2 || i == 4) append('.'); append(c) } }
}

/**
 * Отметки времени полей после правки: изменённые поля (в том числе очищенные) получают новое время,
 * не меньше прежних отметок карточки (часы телефона могут отставать — правка всё равно считается новее).
 */
fun stampFields(old: Map<String, String>, new: Map<String, String>, oldTimes: Map<String, Long>, now: Long = System.currentTimeMillis()): Map<String, Long> {
    val stamp = maxOf(now, (oldTimes.values.maxOrNull() ?: 0L) + 1)
    val keys = old.keys + new.keys
    return oldTimes + keys.filter { (old[it] ?: "").trim() != (new[it] ?: "").trim() }.associateWith { stamp }
}
