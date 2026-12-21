package com.librecrate.app.keeper

import androidx.compose.ui.graphics.Color
import org.json.JSONArray
import org.json.JSONObject

/*
 * Каталог категорий (1.3). На главной по-прежнему 10 прежних категорий; 11 новых не создаются заранее —
 * их добавляют из каталога «+ Категория». Каталожные категории имеют постоянные id (k-pwd и т. д.), чтобы на
 * разных телефонах не плодились копии. Скрыть/убрать с главной — служебный документ ch-<id> (см. KeeperStore).
 */

private fun st(bg: Long, fg: Long) = CatStyle(Color(bg), Color(fg))
private val NOTE = FieldDef("note", tr("Заметка"), FieldKind.MULTILINE, wide = true)

val CATALOG_CATEGORIES: List<CategoryDef> = listOf(
    CategoryDef("k-pwd", tr("Пароли и логины"), "key", st(0xFFFFE8DC, 0xFFC2410C), listOf(
        FieldDef("site", tr("Сайт или сервис"), wide = true, title = true, link = true),
        FieldDef("login", tr("Логин"), wide = true, copy = true),
        FieldDef("s.pass", tr("Пароль"), FieldKind.SECRET, wide = true),
        FieldDef("s.codes", tr("Резервные коды"), FieldKind.SECRET, wide = true),
        NOTE), defaultRemindDays = 0, layout = "pwd", records = true, addLabel = tr("Новая запись"), addCamera = false),
    CategoryDef("k-wifi", "Wi‑Fi", "wifi", st(0xFFDDF6F8, 0xFF0E7490), listOf(
        FieldDef("ssid", tr("Сеть (SSID)"), wide = true, title = true, copy = true),
        FieldDef("s.pass", tr("Пароль"), FieldKind.SECRET, wide = true),
        FieldDef("sec", tr("Защита WPA2/WPA3")), FieldDef("hidden", tr("Скрытая сеть")),
        FieldDef("where", tr("Где"), wide = true), NOTE), defaultRemindDays = 0, layout = "wifi", records = true,
        addLabel = tr("Новая сеть"), addCamera = false),
    CategoryDef("k-lic", tr("Ключи и лицензии"), "lic", st(0xFFE6F4EA, 0xFF2F7D3A), listOf(
        FieldDef("soft", tr("Программа"), wide = true, title = true), FieldDef("plan", tr("Тариф")),
        FieldDef("account", tr("Аккаунт / email"), copy = true), FieldDef("s.key", tr("Ключ"), FieldKind.SECRET, wide = true),
        FieldDef("bought", tr("Куплено"), FieldKind.DATE), FieldDef("expires", tr("Действует до"), FieldKind.DATE),
        FieldDef("shop", tr("Где куплено"), wide = true, link = true), NOTE), defaultRemindDays = 30, layout = "lic",
        addLabel = tr("Добавить лицензию"), addCamera = false),
    CategoryDef("k-seed", tr("Фразы восстановления"), "seed", st(0xFFECEFF3, 0xFF374151), listOf(
        FieldDef("wallet", tr("Кошелёк"), wide = true, title = true), FieldDef("net", tr("Сеть")),
        FieldDef("words", tr("Слов: 12 / 24"), digits = true), FieldDef("addr", tr("Адрес (публичный)"), wide = true, copy = true),
        FieldDef("s.phrase", tr("Фраза восстановления"), FieldKind.SECRET, wide = true, noCopy = true),
        FieldDef("s.pp", tr("Парольная фраза"), FieldKind.SECRET, wide = true, noCopy = true),
        FieldDef("paper", tr("Где бумажная копия"), FieldKind.MULTILINE, wide = true)), defaultRemindDays = 0, layout = "seed",
        records = true, addLabel = tr("Новая фраза"), addCamera = false),
    CategoryDef("k-cert", tr("Свидетельства и дипломы"), "cert", st(0xFFF3E8FF, 0xFF8B2FC9), listOf(
        FieldDef("kind", tr("Вид документа"), wide = true, title = true), FieldDef("owner", tr("ФИО"), wide = true),
        FieldDef("number", tr("Номер"), copy = true, private = true), FieldDef("issued", tr("Дата выдачи"), FieldKind.DATE),
        FieldDef("inst", tr("Учреждение"), wide = true), FieldDef("spec", tr("Специальность"), wide = true)),
        defaultRemindDays = 0, layout = "cert"),
    CategoryDef("k-tax", tr("Налоговые и личные номера"), "tax", st(0xFFE8EEF6, 0xFF334E7A), listOf(
        FieldDef("owner", tr("ФИО"), wide = true, title = true), FieldDef("kind", tr("Вид номера (ИНН, СНИЛС, TIN…)"), wide = true),
        FieldDef("number", tr("Номер"), wide = true, copy = true, private = true), FieldDef("country", tr("Страна")),
        FieldDef("assigned", tr("Дата присвоения"), FieldKind.DATE), NOTE), defaultRemindDays = 0, layout = "tax",
        addLabel = tr("Добавить номер"), addCamera = false),
    CategoryDef("k-sos", tr("Экстренная медкарта"), "sos", st(0xFFFFE2E2, 0xFFC21F1F), listOf(
        FieldDef("owner", tr("ФИО"), wide = true, title = true), FieldDef("birth", tr("Дата рождения"), FieldKind.DATE),
        FieldDef("blood", tr("Группа крови и резус")), FieldDef("hw", tr("Рост и вес"), wide = true),
        FieldDef("allergy", tr("Аллергии"), FieldKind.MULTILINE, wide = true), FieldDef("chronic", tr("Хронические"), FieldKind.MULTILINE, wide = true),
        FieldDef("meds", tr("Лекарства"), FieldKind.MULTILINE, wide = true),
        FieldDef("c1", tr("Контакт 1: имя, кто, телефон"), wide = true), FieldDef("c2", tr("Контакт 2"), wide = true)),
        defaultRemindDays = 0, layout = "sos", records = true, addLabel = tr("Добавить человека"), addCamera = false),
    CategoryDef("k-ins", tr("Страховки"), "umbrella", st(0xFFDFF4FF, 0xFF0369A1), listOf(
        FieldDef("kind", tr("Вид"), title = true), FieldDef("what", tr("Что застраховано / территория"), title = true),
        FieldDef("company", tr("Страховая"), wide = true), FieldDef("number", tr("Номер полиса"), wide = true, copy = true, private = true),
        FieldDef("insured", tr("Застрахованные"), wide = true), FieldDef("cover", tr("Покрытие")),
        FieldDef("from", tr("Действует с"), FieldKind.DATE), FieldDef("expires", tr("Действует до"), FieldKind.DATE),
        FieldDef("phone", tr("Телефон при страховом случае"), wide = true, digits = true), NOTE), defaultRemindDays = 30, layout = "ins"),
    CategoryDef("k-pet", tr("Питомцы"), "paw", st(0xFFFCEBDD, 0xFFA2541A), listOf(
        FieldDef("name", tr("Кличка"), title = true), FieldDef("breed", tr("Вид и порода")),
        FieldDef("birth", tr("Дата рождения"), FieldKind.DATE), FieldDef("chip", tr("Чип"), copy = true, private = true),
        FieldDef("vetpass", tr("Ветпаспорт"), wide = true), FieldDef("vac", tr("Прививки и обработки"), FieldKind.LIST, wide = true),
        FieldDef("vet", tr("Ветклиника и телефон"), wide = true), NOTE), defaultRemindDays = 30, layout = "pet",
        addLabel = tr("Добавить питомца"), addCamera = false),
    CategoryDef("k-warr", tr("Гарантии и чеки"), "receipt", st(0xFFFFF6D6, 0xFF946200), listOf(
        FieldDef("item", tr("Товар"), wide = true, title = true), FieldDef("shop", tr("Магазин")), FieldDef("price", tr("Цена")),
        FieldDef("bought", tr("Куплено"), FieldKind.DATE), FieldDef("expires", tr("Гарантия до"), FieldKind.DATE),
        FieldDef("serial", tr("Серийный номер"), wide = true, copy = true, private = true), NOTE), defaultRemindDays = 30, layout = "warr",
        addLabel = tr("Сфотографировать чек")),
    CategoryDef("k-trip", tr("Билеты и брони"), "ticket", st(0xFFFFE6F1, 0xFFBE185D), listOf(
        FieldDef("kind", tr("Вид: рейс / поезд / отель / событие"), wide = true),
        FieldDef("from", tr("Откуда"), title = true), FieldDef("to", tr("Куда / место"), title = true),
        FieldDef("expires", tr("Дата"), FieldKind.DATE), FieldDef("time", tr("Время"), digits = true),
        FieldDef("booking", tr("Номер брони"), copy = true, private = true), FieldDef("flight", tr("Рейс / поезд")),
        FieldDef("pass", tr("Пассажир / гость"), wide = true), FieldDef("seat", tr("Место")), NOTE),
        defaultRemindDays = 7, layout = "trip", addLabel = tr("Добавить билет"), addCamera = false),
)

/** Группы каталога; прежние категории, убранные с главной, возвращаются через свою группу. */
val CATALOG_GROUPS: List<Pair<String, List<String>>> = listOf(
    tr("Доступы") to listOf("k-pwd", "k-wifi", "k-lic", "k-seed"),
    tr("Документы") to listOf("k-cert", "k-tax", "k-pass", "k-id", "k-drive", "k-visa", "k-bank", "k-deal", "k-home", "k-auto", "k-notes"),
    tr("Здоровье и семья") to listOf("k-sos", "k-ins", "k-pet", "k-med"),
    tr("Покупки и поездки") to listOf("k-warr", "k-trip"),
)

/** Строка полей под названием в каталоге. */
fun catalogPreview(def: CategoryDef): String = when (def.id) {
    "k-pwd" -> tr("Сайт · Логин · Пароль · Резервные коды")
    "k-wifi" -> tr("Сеть · Пароль · Защита · Где")
    "k-lic" -> tr("Программа · Ключ · Куплено · Действует до")
    "k-seed" -> tr("Кошелёк · Сеть · Фраза · Парольная фраза")
    "k-cert" -> tr("Вид · ФИО · Номер · Кем выдан · Дата")
    "k-tax" -> tr("Вид номера · ФИО · Номер · Страна")
    "k-sos" -> tr("Группа крови · Аллергии · Лекарства · Контакты")
    "k-ins" -> tr("Вид · Страховая · Полис · Действует до")
    "k-pet" -> tr("Кличка · Чип · Ветпаспорт · Прививки")
    "k-warr" -> tr("Товар · Магазин · Чек · Гарантия до")
    "k-trip" -> tr("Что · Маршрут · Дата · Номер брони")
    else -> def.fields.take(4).joinToString(" · ") { it.label }
}

// ------------------------------------------------------------------ свои поля

/** Своё поле: id, название, вид. Значение — "x.<id>" (секретное — "s.x.<id>"). */
data class CustomField(val id: String, val name: String, val kind: FieldKind) {
    val descKey get() = "x.$id"
    val valueKey get() = if (kind == FieldKind.SECRET) "s.x.$id" else "x.$id"
    fun toDef() = FieldDef(valueKey, name, kind, wide = kind == FieldKind.MULTILINE || kind == FieldKind.SECRET, custom = true,
        copy = kind == FieldKind.TEXT)
    fun descriptor(): String = JSONObject().put("n", name).put("k", kindCode(kind)).toString()

    companion object {
        fun parse(descKey: String, json: String): CustomField? = runCatching {
            val j = JSONObject(json)
            val id = descKey.removePrefix("~").removePrefix("x.")
            CustomField(id, j.optString("n").ifBlank { return null }, kindOf(j.optString("k")))
        }.getOrNull()
        fun newId(): String = java.util.UUID.randomUUID().toString().replace("-", "").take(10)
    }
}

fun kindCode(k: FieldKind) = when (k) { FieldKind.DATE -> "date"; FieldKind.SECRET -> "secret"; FieldKind.MULTILINE -> "multi"; else -> "text" }
fun kindOf(c: String) = when (c) { "date" -> FieldKind.DATE; "secret" -> FieldKind.SECRET; "multi" -> FieldKind.MULTILINE; else -> FieldKind.TEXT }

/**
 * Настройки полей категории (служебный документ cf-<id>, сливается по полям): свои поля "x.<id>",
 * скрытые поля категории "b.<ключ>" = "hide", порядок "order" (JSON-массив ключей), напоминание "remind".
 */
data class CatConfig(
    val custom: List<CustomField> = emptyList(), val hidden: Set<String> = emptySet(),
    val order: List<String> = emptyList(), val remind: Int? = null,
) {
    companion object {
        fun parse(fields: Map<String, String>): CatConfig {
            val custom = fields.filterKeys { it.startsWith("x.") }.mapNotNull { (k, v) -> CustomField.parse(k, v) }
            val hidden = fields.filter { (k, v) -> k.startsWith("b.") && v == "hide" }.keys.map { it.removePrefix("b.") }.toSet()
            val order = runCatching { JSONArray(fields["order"] ?: "[]").let { a -> (0 until a.length()).map { a.optString(it) } } }.getOrDefault(emptyList())
            return CatConfig(custom, hidden, order, fields["remind"]?.toIntOrNull())
        }
    }
}

/** Напоминание по умолчанию для новых документов категории: из настроек полей, иначе из описания категории. */
fun catRemind(def: CategoryDef, cfg: CatConfig?): Int = cfg?.remind ?: def.defaultRemindDays

/** Поля категории для списка «Поля категории»: встроенные (без скрытых) и свои — в сохранённом порядке. */
fun categoryFields(def: CategoryDef, cfg: CatConfig?): List<FieldDef> {
    val c = cfg ?: CatConfig()
    val all = (if (def.variants != null) def.allFields else def.fields).filter { it.key !in c.hidden && !it.legacyOnly } + c.custom.map { it.toDef() }
    return ordered(all, c.order)
}

private fun ordered(all: List<FieldDef>, order: List<String>): List<FieldDef> {
    if (order.isEmpty()) return all
    fun pos(f: FieldDef): Int {
        val k = if (f.custom) f.key.removePrefix("s.") else f.key
        return order.indexOf(k).let { if (it < 0) Int.MAX_VALUE else it }
    }
    return all.withIndex().sortedWith(compareBy({ pos(it.value) }, { it.index })).map { it.value }
}

/** Свои поля конкретного документа (описания "~x.<id>" в полях карточки). */
fun docCustomFields(values: Map<String, String>): List<CustomField> =
    values.filterKeys { it.startsWith("~x.") }.mapNotNull { (k, v) -> CustomField.parse(k, v) }.sortedBy { it.name.lowercase() }

/**
 * Поля формы и экрана документа: поля категории (вариант карта/счёт, скрытые — только если есть значение) +
 * свои поля категории + свои поля документа. Значения без описания (поля старых версий) — в конце, как есть.
 */
fun documentFields(def: CategoryDef, cfg: CatConfig?, values: Map<String, String>, forForm: Boolean): List<FieldDef> {
    val c = cfg ?: CatConfig()
    fun has(k: String) = !values[k].isNullOrBlank()
    val base = def.fieldsFor(values).filter { f -> (f.key !in c.hidden && (!f.legacyOnly || has(f.key))) || has(f.key) }
    val list = ordered(base + c.custom.map { it.toDef() }, c.order) +
        docCustomFields(values).filter { d -> c.custom.none { it.id == d.id } }.map { it.toDef() }
    if (forForm) return list
    val known = list.map { it.key }.toSet() + def.allFields.map { it.key } + "type"
    val extra = values.keys.filter { k -> k !in known && !k.startsWith("~") && has(k) && !k.startsWith("x.") && !k.startsWith("s.x.") }
        .map { k -> def.allFields.firstOrNull { it.key == k } ?: FieldDef(k, k, if (k.startsWith("s.")) FieldKind.SECRET else FieldKind.TEXT) }
    // своё поле, описание которого удалили в категории, а значение осталось
    val orphans = values.keys.filter { k -> (k.startsWith("x.") || k.startsWith("s.x.")) && k !in known && has(k) }
        .map { k -> FieldDef(k, tr("Поле"), if (k.startsWith("s.")) FieldKind.SECRET else FieldKind.TEXT, custom = true) }
    return list + extra + orphans
}

// ------------------------------------------------------------------ прививки (список)

data class Vaccination(val name: String, val done: String, val next: String)

fun parseVaccinations(s: String?): List<Vaccination> = runCatching {
    val a = JSONArray(s ?: return emptyList())
    (0 until a.length()).map { a.getJSONObject(it) }.map { Vaccination(it.optString("n"), it.optString("d"), it.optString("x")) }
}.getOrDefault(emptyList())

fun vaccinationsJson(list: List<Vaccination>): String = JSONArray().apply {
    list.filter { it.name.isNotBlank() || it.done.isNotBlank() || it.next.isNotBlank() }
        .forEach { put(JSONObject().put("n", it.name.trim()).put("d", it.done.trim()).put("x", it.next.trim())) }
}.toString()

/** Ближайшая следующая прививка (от сегодня и позже, иначе самая поздняя) — она идёт в «expires» для напоминания. */
fun nearestNext(list: List<Vaccination>, today: java.time.LocalDate = java.time.LocalDate.now()): java.time.LocalDate? {
    val dates = list.mapNotNull { parseDate(it.next) }
    return dates.filter { !it.isBefore(today) }.minOrNull() ?: dates.maxOrNull()
}

// ------------------------------------------------------------------ срок карты мм/гг

/** «08/29» → последний день месяца (31.08.2029) в формате дд.мм.гггг. */
fun monthToDate(mmyy: String): String? {
    val d = mmyy.filter(Char::isDigit)
    if (d.length != 4) return null
    val m = d.take(2).toInt(); val y = 2000 + d.takeLast(2).toInt()
    if (m !in 1..12) return null
    return java.time.YearMonth.of(y, m).atEndOfMonth().let { "%02d.%02d.%04d".format(it.dayOfMonth, it.monthValue, it.year) }
}

/** Дата (последний день месяца) → «08/29». */
fun dateToMonth(s: String?): String = parseDate(s ?: "")?.let { "%02d/%02d".format(it.monthValue, it.year % 100) } ?: (s ?: "")

/** Ввод мм/гг: цифры, косая ставится сама. */
fun monthMask(old: String, new: String): String {
    if (new.length < old.length) return new
    val d = new.filter(Char::isDigit).take(4)
    return buildString { d.forEachIndexed { i, c -> if (i == 2) append('/'); append(c) } }
}

// ------------------------------------------------------------------ разное для экранов категорий

/** «A(II) Rh+» / «A+» / «0 −» → «A+». */
fun bloodShort(s: String?): String {
    val v = s?.trim().orEmpty()
    if (v.isEmpty()) return "?"
    val up = v.uppercase().replace("Ⅰ", "I")
    val group = when {
        up.startsWith("AB") || up.contains("IV") -> "AB"
        up.startsWith("A") || up.contains("(II)") -> "A"
        up.startsWith("B") || up.contains("III") -> "B"
        up.startsWith("0") || up.startsWith("O") || up.contains("(I)") -> "0"
        else -> null
    }
    val rh = when { up.contains("+") -> "+"; up.contains("−") || up.contains("-") -> "−"; else -> "" }
    return group?.let { it + rh } ?: v.take(3)
}

/** Возраст в годах по дате рождения. */
fun ageYears(birth: String?): Long? = parseDate(birth ?: "")?.let { java.time.temporal.ChronoUnit.YEARS.between(it, java.time.LocalDate.now()) }?.takeIf { it >= 0 }

/** Телефон из строки контакта («Марк, муж, +1 555 0101» → «+1 555 0101»). */
fun phoneIn(s: String?): String? = Regex("\\+?[0-9][0-9 ()\\-]{5,}[0-9]").findAll(s ?: "").lastOrNull()?.value?.trim()

/** Значок билета по виду (рейс, поезд, отель, событие). */
fun tripIcon(kind: String?): String {
    val k = kind.orEmpty().lowercase()
    return when {
        listOf("рейс", "самол", "flight", "flug", "avia", "авиа").any { it in k } -> "plane"
        listOf("поезд", "train", "zug", "bahn", "жд", "ж/д").any { it in k } -> "train"
        listOf("отел", "hotel", "гост", "брон", "unterkunft", "apart").any { it in k } -> "bed"
        else -> "music"
    }
}
