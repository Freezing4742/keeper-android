package com.librecrate.app.keeper

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.PersistableBundle
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.librecrate.app.LibreCrateApplication
import kotlinx.coroutines.launch

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun CategoryScreen(nav: Navigator, catId: String) {
    val app = LocalContext.current.applicationContext as LibreCrateApplication
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val snap by app.keeperStore.snapshot.collectAsState(initial = null)
    var filter by remember { mutableStateOf(0) }
    var menu by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    var delete by remember { mutableStateOf(false) }
    var q by remember { mutableStateOf("") }
    val s = snap ?: run { Screen {}; return } // снимок ещё грузится — ждём, не трогаем навигацию
    val pair = s.all.firstOrNull { it.second.id == catId }
    // категория есть только когда снимок загружен и её в нём нет — тогда её удалили на другом устройстве
    if (pair == null) { LaunchedEffect(Unit) { if (nav.top == Route.Category(catId)) nav.back() }; Screen {}; return }
    val (def, col) = pair
    val cfg = s.cfg(catId)
    val layout = def.layout
    val base = s.cards.filter { it.categoryId == catId }.let { l ->
        if (q.isBlank()) l else l.filter { c -> val n = q.trim().lowercase(); c.title.lowercase().contains(n) || searchableValues(c.fields).any { it.lowercase().contains(n) } }
    }
    val all = when (layout) {
        "trip" -> base.sortedWith(compareBy(nullsLast()) { it.expires })
        "pwd", "wifi", "tax", "seed", "sos" -> base.sortedBy { it.title.lowercase() }
        else -> base.sortedWith(compareBy({ it.isExpired }, { it.title.lowercase() }))
    }
    val expired = all.count { it.isExpired }
    // вкладки: банк — все/карты/счета; билеты — предстоящие/прошедшие; лицензии, страховки, гарантии — все/действуют/истёкшие
    val tabs: List<String>; val shown: List<Card>
    when (layout) {
        "bank" -> {
            val cards = all.filter { it.isCard }
            tabs = listOf(trf("Все · {0}", all.size), trf("Карты · {0}", cards.size), trf("Счета · {0}", all.size - cards.size))
            shown = when (filter) { 1 -> cards; 2 -> all.filter { !it.isCard }; else -> all }
        }
        "trip" -> {
            val past = all.filter { it.isExpired }.reversed()
            tabs = listOf(trf("Предстоящие · {0}", all.size - past.size), trf("Прошедшие · {0}", past.size))
            shown = if (filter == 1) past else all.filter { !it.isExpired }
        }
        else -> {
            tabs = if (!def.note && (expired > 0 || layout in setOf("lic", "ins", "warr")))
                listOf(trf("Все · {0}", all.size), trf("Действуют · {0}", all.size - expired), trf("Истёкшие · {0}", expired)) else emptyList()
            shown = when (filter) { 1 -> all.filter { !it.isExpired }; 2 -> all.filter { it.isExpired }; else -> all }
        }
    }
    fun open(c: Card) = nav.go(Route.CardView(c.id))

    Screen {
        Column(Modifier.fillMaxSize().padding(start = 20.dp, end = 20.dp, top = 18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            TopBar(def.name, { nav.back() }) {
                Box {
                    SquareButton(Ic.more, tr("Настроить категорию"), { menu = true })
                    DropdownMenu(menu, { menu = false }, Modifier.background(Color.White)) {
                        DropdownMenuItem({ Text(tr("Переименовать"), style = txt(15, 700)) }, { menu = false; rename = true })
                        if (!def.note) DropdownMenuItem({ Text(tr("Поля категории"), style = txt(15, 700)) }, { menu = false; nav.go(Route.Fields(catId)) })
                        if (all.isNotEmpty() && !s.isHidden(catId)) DropdownMenuItem({ Text(tr("Скрыть"), style = txt(15, 700)) }, {
                            menu = false; scope.safeLaunch { if (app.keeperStore.hideCategory(catId)) nav.back() else saveFailed() }
                        })
                        if (isFixedCategory(catId)) {
                            if (all.isEmpty()) DropdownMenuItem({ Text(tr("Убрать с главной"), style = txt(15, 700)) }, {
                                menu = false; scope.safeLaunch { if (app.keeperStore.deleteCategory(col, s.cards)) nav.back() else saveFailed() }
                            })
                        } else DropdownMenuItem({ Text(tr("Удалить категорию"), style = txt(15, 700, Red)) }, { menu = false; delete = true })
                    }
                }
            }
            if (layout == "pwd" && (s.cards.count { it.categoryId == catId } > 6 || q.isNotEmpty())) Row(
                Modifier.fillMaxWidth().height(44.dp).clip(RoundedCornerShape(16.dp)).background(Color.White).border(1.dp, Line, RoundedCornerShape(16.dp)).padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(Ic.search, null, tint = Ink2, modifier = Modifier.size(18.dp))
                Box(Modifier.weight(1f)) {
                    if (q.isEmpty()) Text(trf("Поиск среди {0}", plural(s.cards.count { it.categoryId == catId }.toLong(), tr("записи"), tr("записей"), tr("записей"))), style = txt(14, 600, Ink2.copy(alpha = .7f)))
                    androidx.compose.foundation.text.BasicTextField(q, { q = it }, singleLine = true, textStyle = txt(14, 700), modifier = Modifier.fillMaxWidth())
                }
            }
            if (tabs.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                tabs.forEachIndexed { i, t ->
                    val on = filter == i
                    Text(t, style = txt(13, if (on) 800 else 700, if (on) Color.White else Navy), maxLines = 1, modifier = Modifier.clip(RoundedCornerShape(14.dp))
                        .background(if (on) Navy else Color.White).then(if (on) Modifier else Modifier.border(1.dp, Line, RoundedCornerShape(14.dp)))
                        .clickable { filter = i }.padding(horizontal = 14.dp, vertical = 9.dp))
                }
            }
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 100.dp)) {
                if (shown.isEmpty()) item {
                    Text(if (def.note) tr("Заметок пока нет") else if (def.records) tr("Записей пока нет") else tr("Документов пока нет"), style = txt(14, 700, Ink2), modifier = Modifier.padding(vertical = 20.dp))
                }
                when (layout) {
                    // пароли — по буквам, белыми панелями
                    "pwd" -> shown.groupBy { it.title.firstOrNull()?.uppercaseChar()?.takeIf { ch -> ch.isLetter() } ?: '#' }.toSortedMap().forEach { (letter, list) ->
                        item(key = "L$letter") { Text("$letter", style = txt(12, 800, Ink2), modifier = Modifier.padding(start = 4.dp, top = 4.dp)) }
                        item(key = "P$letter") {
                            Panel {
                                list.forEachIndexed { i, c ->
                                    if (i > 0) PanelDivider()
                                    PanelRow({ LetterAvatar(c.title.take(1).uppercase(), def.style) }, c.title, c.fields["login"], { open(c) }) {
                                        c.fields["s.pass"]?.takeIf { it.isNotEmpty() }?.let { p -> MiniButton(Ic.copy, copyLabel(tr("Пароль"))) { copySecret(ctx, tr("Пароль"), p) } }
                                    }
                                }
                            }
                        }
                    }
                    "wifi", "seed", "tax" -> item(key = "panel") {
                        if (shown.isNotEmpty()) Panel {
                            shown.forEachIndexed { i, c ->
                                if (i > 0) PanelDivider()
                                val f = c.fields
                                when (layout) {
                                    "wifi" -> PanelRow({ IconAvatar("wifi", def.style) }, c.title, listOfNotNull(f["where"], f["sec"]).filter { it.isNotBlank() }.joinToString(" · "), { open(c) }) {
                                        MiniButton(Ic.qr, tr("Показать QR")) { open(c) }
                                        f["s.pass"]?.takeIf { it.isNotEmpty() }?.let { p -> MiniButton(Ic.copy, copyLabel(tr("Пароль"))) { copySecret(ctx, tr("Пароль"), p) } }
                                    }
                                    "seed" -> PanelRow({ IconAvatar("seed", def.style) }, c.title,
                                        listOfNotNull(f["net"], (f["words"]?.takeIf { it.isNotBlank() } ?: f["s.phrase"]?.trim()?.split(Regex("\\s+"))?.size?.takeIf { it > 1 }?.toString())
                                            ?.toLongOrNull()?.let { plural(it, tr("слово"), tr("слова"), tr("слов")) }).filter { it.isNotBlank() }.joinToString(" · "), { open(c) }) { LockBadge() }
                                    else -> PanelRow({ LetterAvatar(taxAbbr(f["kind"]), def.style, small = true) }, c.title,
                                        listOfNotNull(f["kind"], f["number"]?.let { mask(it) }).filter { it.isNotBlank() }.joinToString(" · "), { open(c) }) {
                                        f["number"]?.takeIf { it.isNotEmpty() }?.let { n -> MiniButton(Ic.copy, copyLabel(tr("Номер"))) { copySecret(ctx, tr("Номер"), n) } }
                                    }
                                }
                            }
                        }
                    }
                    else -> items(shown, key = { it.id }) { c -> CategoryRow(c, def) { open(c) } }
                }
                if (!def.note) item {
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Color.White.copy(alpha = .6f)).border(1.dp, Line, RoundedCornerShape(18.dp))
                        .clickable(onClickLabel = tr("Поля категории")) { nav.go(Route.Fields(catId)) }.padding(12.dp, 10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(tr("ПОЛЯ ЭТОЙ КАТЕГОРИИ"), style = txt(11, 800, Ink2), modifier = Modifier.weight(1f))
                            Icon(Ic.edit, null, tint = Blue2, modifier = Modifier.size(14.dp))
                        }
                        val r = catRemind(def, cfg)
                        Text(categoryFields(def, cfg).joinToString(" · ") { it.label } + if (r > 0) trf(" · напомнить за {0} дн.", r) else "", style = txt(13, 600))
                    }
                }
            }
        }
        val camera = def.addCamera && !def.note
        BigButton(def.addLabel ?: if (def.note) tr("Новая заметка") else tr("Добавить документ"),
            { nav.go(Route.Edit(null, catId, if (layout == "warr") "camera" else null)) },
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(20.dp).height(60.dp), icon = if (camera) Ic.camera else Ic.plus, height = 60.dp)
    }
    if (rename) NameDialog(tr("Переименовать"), def.name, tr("Сохранить"), { rename = false }) { n -> rename = false; scope.safeLaunch { if (!app.keeperStore.renameCategory(col, n)) saveFailed() } }
    if (delete) ConfirmDialog(tr("Удалить категорию?"), if (all.isEmpty()) trf("Категория «{0}» пустая.", def.name) else trf("Сначала перенесите или удалите документы — в категории их {0}.", all.size),
        if (all.isEmpty()) tr("Удалить") else tr("Понятно"), { delete = false }) {
        delete = false
        if (all.isEmpty()) scope.safeLaunch { if (app.keeperStore.deleteCategory(col, s.cards)) nav.back() else Toast.makeText(ctx, tr("Не удалось удалить"), Toast.LENGTH_SHORT).show() }
    }
}

/** Строка документа в списке категории — по виду категории (макет 1.3); прежние категории — как раньше. */
@Composable
fun CategoryRow(c: Card, def: CategoryDef, onClick: () -> Unit) {
    val f = c.fields
    val pages = c.pages.size
    @Composable fun pillAndClip() { ExpiryPill(c); if (pages > 0) ClipBadge(pages) }
    when (def.layout) {
        "bank" -> if (c.isCard) RichRow(c.isExpired, { CardThumb(c) }, c.title, maskCard(f["number"]), onClick) { CardExpiryPill(c) }
            else RichRow(false, { AccountThumb() }, c.title, maskCard(f["number"]) ?: f["owner"], onClick) { Pill(tr("счёт"), Color(0xFFEEF1F6), Color(0xFF3E4C66)) }
        "lic" -> RichRow(c.isExpired, { LetterAvatar(c.title.take(1).uppercase(), def.style, dim = c.isExpired) }, c.title, f["account"]?.takeIf { it.isNotBlank() } ?: f["plan"], onClick) {
            ExpiryPill(c); if (!f["s.key"].isNullOrEmpty()) LockBadge()
        }
        "cert" -> RichRow(false, { DocThumb(c, def) }, c.title, listOfNotNull(f["owner"], parseDate(f["issued"].orEmpty())?.year?.toString()).filter { it.isNotBlank() }.joinToString(" · "), onClick) {
            if (pages > 0) ClipBadge(pages)
        }
        "ins" -> RichRow(c.isExpired, { DocThumb(c, def) }, c.title, listOfNotNull(f["company"], f["number"]?.let { "№ " + mask(it) }).filter { it.isNotBlank() }.joinToString(" · "), onClick) { pillAndClip() }
        "warr" -> RichRow(c.isExpired, { DocThumb(c, def) }, c.title, listOfNotNull(f["shop"], f["price"]).filter { it.isNotBlank() }.joinToString(" · "), onClick) { pillAndClip() }
        "pet" -> RichRow(false, { DocThumb(c, def) }, c.title, listOfNotNull(f["breed"], ageYears(f["birth"])?.let { plural(it, tr("год"), tr("года"), tr("лет")) }).filter { it.isNotBlank() }.joinToString(" · "), onClick) { pillAndClip() }
        "sos" -> RichRow(false, { BloodBadge(f["blood"]) }, c.title,
            listOfNotNull(ageYears(f["birth"])?.let { plural(it, tr("год"), tr("года"), tr("лет")) }, f["blood"]).filter { it.isNotBlank() }.joinToString(" · "), onClick,
            sub2 = f["allergy"]?.takeIf { it.isNotBlank() }?.let { tr("Аллергия: ") + it.lineSequence().first() } ?: f["chronic"]?.lineSequence()?.firstOrNull())
        "trip" -> RichRow(false, { DateBlock(c.expires, c.isExpired) }, c.title,
            listOfNotNull(f["flight"], f["time"], f["seat"]?.takeIf { it.isNotBlank() }?.let { tr("место") + " " + it }).filter { it.isNotBlank() }.joinToString(" · "), onClick) {
            c.daysLeft()?.takeIf { it >= 0 }?.let { d -> Pill(leftText(d), if (c.isExpiringSoon) Color(0xFFFFF1DC) else Color(0xFFD7F3EC), if (c.isExpiringSoon) Color(0xFF8A4300) else Green) }
        }
        else -> CardRow(c, def, onClick)
    }
}

/** Срок карты: «до 2029» / «через 24 дня» / «истёк». */
@Composable
fun CardExpiryPill(c: Card) = ExpiryPill(c)

/** «Скопировать: заметка» — подпись кнопки копирования (не «Скопировать Заметка»). */
fun copyLabel(label: String) = trf("Скопировать: {0}", if (I18n.lang == 2) label else label.lowercase())

/** Копирование номера: помечаем как секретное, чтобы Android не показывал содержимое во всплывашке (13+). */
fun copySecret(ctx: Context, label: String, value: String) {
    val cm = ctx.getSystemService(ClipboardManager::class.java) ?: return
    val clip = ClipData.newPlainText(label, value)
    clip.description.extras = PersistableBundle().apply {
        putBoolean(if (Build.VERSION.SDK_INT >= 33) android.content.ClipDescription.EXTRA_IS_SENSITIVE else "android.content.extra.IS_SENSITIVE", true)
    }
    cm.setPrimaryClip(clip)
    if (Build.VERSION.SDK_INT < 33) Toast.makeText(ctx, tr("Скопировано · очистится через минуту"), Toast.LENGTH_SHORT).show()
    // через минуту очистить буфер. На переднем плане — только если там всё ещё наше (скопированное человеком в
    // другом приложении не трогаем); в фоне Android 10+ прочитать буфер не даёт — тогда очищаем не читая
    // (иначе пароль/CVV/PIN оставались бы в буфере).
    val stamp = SystemClock.elapsedRealtime()
    lastCopy = stamp
    Handler(Looper.getMainLooper()).postDelayed({
        if (lastCopy != stamp) return@postDelayed
        runCatching {
            val foreground = androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
            // на переднем плане без фокуса ввода (разделённый экран, окно поверх) Android отдаёт null — значит, прочитать
            // нельзя: очищаем, как в фоне; не трогаем, только если прочитали и там чужое
            val ours = !foreground || cm.primaryClip.let { c -> c == null || (c.itemCount > 0 && c.getItemAt(0).text?.toString() == value) }
            if (ours) { if (Build.VERSION.SDK_INT >= 28) cm.clearPrimaryClip() else cm.setPrimaryClip(ClipData.newPlainText("", "")) }
        }
    }, 60_000)
}

@Volatile private var lastCopy = 0L

@Composable
fun CardScreen(nav: Navigator, cardId: String) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext as LibreCrateApplication
    val scope = rememberCoroutineScope()
    val snap by app.keeperStore.snapshot.collectAsState(initial = null)
    var del by remember { mutableStateOf(false) }
    val s = snap ?: run { Screen {}; return }
    val card = s.cards.firstOrNull { it.id == cardId } ?: run { LaunchedEffect(Unit) { if (nav.top == Route.CardView(cardId)) nav.back() }; Screen {}; return }
    val def = s.def(card.categoryId) ?: BASE_CATEGORIES.last()
    val cfg = s.cfg(card.categoryId)
    val layout = def.layout
    val noPhotoCard = layout == "bank" && card.isCard && card.pages.isEmpty()

    Screen {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TopBar(card.title, { nav.back() }, sub = def.name) {
                SquareButton(Ic.edit, tr("Изменить"), { nav.go(Route.Edit(card.id, card.categoryId)) })
                SquareButton(Ic.trash, tr("Удалить"), { del = true }, tint = Red, border = Color(0xFFF2C9C9))
            }
            // особые блоки по виду категории (макет 1.3)
            when (layout) {
                "bank" -> if (noPhotoCard) BankCardVisual(card)
                "trip" -> TripHero(card)
                "sos" -> SosHero(card)
                "tax" -> card.fields["number"]?.takeIf { it.isNotBlank() }?.let { NumberHero(card.fields["kind"]?.takeIf { k -> k.isNotBlank() } ?: tr("Номер"), it) }
            }
            if (layout == "ins") phoneIn(card.fields["phone"])?.let { ph ->
                Row(Modifier.fillMaxWidth().height(58.dp).shadow(10.dp, RoundedCornerShape(18.dp), spotColor = Green).clip(RoundedCornerShape(18.dp)).background(Green)
                    .clickable { dial(ctx, ph) }, horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    Icon(Ic.phone, null, tint = Color.White, modifier = Modifier.size(20.dp))
                    Text("  " + tr("Страховой случай") + " · " + ph, style = txt(15, 800, Color.White), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (layout == "wifi" && !card.fields["ssid"].isNullOrBlank()) WifiQrCard(card)
            if (card.pages.isNotEmpty()) {
                val first = card.pages.first()
                Box(Modifier.fillMaxWidth().height(220.dp).shadow(14.dp, RoundedCornerShape(22.dp), spotColor = Blue).clip(RoundedCornerShape(22.dp))
                    .clickable(onClickLabel = tr("Открыть на весь экран")) { nav.go(Route.Viewer(card.id, 0)) }) {
                    PagePreview(first, def.style, if (first.isPdf) "note" else def.icon, Modifier.fillMaxSize(), 22.dp)
                    Text(trf("1 / {0} · увеличить ⤢", card.pages.size), style = txt(12, 800, Color.White), modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp)
                        .clip(RoundedCornerShape(999.dp)).background(Color(0x990F1F47)).padding(horizontal = 10.dp, vertical = 5.dp))
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    card.pages.forEachIndexed { i, p ->
                        Text(p.label, style = txt(12, 800, Blue2), maxLines = 1, modifier = Modifier.height(46.dp).clip(RoundedCornerShape(14.dp)).background(Color.White)
                            .border(if (i == 0) 2.dp else 1.dp, if (i == 0) Blue else Line, RoundedCornerShape(14.dp)).clickable { nav.go(Route.Viewer(card.id, i)) }
                            .padding(horizontal = 14.dp, vertical = 14.dp))
                    }
                    Box(Modifier.size(46.dp).clip(RoundedCornerShape(14.dp)).background(Color.White.copy(alpha = .5f)).border(2.dp, Line2, RoundedCornerShape(14.dp))
                        .clickable(onClickLabel = tr("Добавить страницу")) { nav.go(Route.Edit(card.id, card.categoryId)) }, contentAlignment = Alignment.Center) {
                        Icon(Ic.plus, tr("Добавить страницу"), tint = Blue2, modifier = Modifier.size(20.dp))
                    }
                }
            }
            // в шапке уже показаны: экстренная — ФИО, кровь, аллергии; номер — номер; билет — маршрут и дата
            val inHero = when (layout) {
                "sos" -> setOf("owner", "birth", "blood", "hw", "allergy")
                "tax" -> setOf("number")
                "trip" -> setOf("from", "to", "expires", "time")
                "bank" -> if (noPhotoCard) setOf("bank") else emptySet()
                else -> emptySet()
            }
            val shown = documentFields(def, cfg, card.fields, forForm = false)
                .filter { !card.fields[it.key].isNullOrBlank() && it.key !in inHero && it.kind != FieldKind.LIST }
            if (shown.isNotEmpty()) WhiteCard {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                    shown.forEachIndexed { i, f ->
                        val v = card.fields[f.key]!!
                        when {
                            f.kind == FieldKind.SECRET && f.noCopy -> SeedPhrase(f.label, v)
                            f.kind == FieldKind.SECRET -> SecretRow(f.label, v, copy = true, mono = f.key != "s.word")
                            layout == "sos" && (f.key == "c1" || f.key == "c2") -> Column { Text(f.label.substringBefore(':'), style = txt(12, 800, Ink2), modifier = Modifier.padding(top = 8.dp)); ContactRow(v) }
                            else -> FieldRow(f, v, card, ctx)
                        }
                        if (i < shown.lastIndex) Box(Modifier.fillMaxWidth().height(1.dp).background(Line.copy(alpha = .6f)))
                    }
                }
            }
            if (layout == "pet") VaccinationBlock(card) { nav.go(Route.Edit(card.id, card.categoryId, "vac")) }
            if (card.expires != null && layout != "trip") WhiteCard {
                Row(Modifier.padding(16.dp, 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (card.remindDays > 0) trf("Предупреждение в приложении за {0} дн. до конца", card.remindDays) else tr("Без предупреждения"), style = txt(14, 700), modifier = Modifier.weight(1f))
                    Check(card.remindDays > 0)
                }
            }
            if (card.pages.isNotEmpty()) BigButton(tr("Показать крупно"), { nav.go(Route.Viewer(card.id, 0)) }, Modifier.fillMaxWidth())
            else if (!def.records) GhostButton(tr("Добавить фото или PDF"), { nav.go(Route.Edit(card.id, card.categoryId)) }, Modifier.fillMaxWidth())
        }
    }
    if (del) ConfirmDialog(tr("Удалить документ?"), trf("«{0}» и все его страницы будут удалены на всех устройствах.", card.title), tr("Удалить"), { del = false }) {
        del = false
        scope.safeLaunch { if (app.keeperStore.deleteCard(card)) nav.back() else saveFailed() }
    }
}

/** Обычная строка поля на экране документа: дата/месяц, срок, ссылка, копирование. */
@Composable
private fun FieldRow(f: FieldDef, v: String, card: Card, ctx: Context) {
    val shownV = when (f.kind) { FieldKind.DATE -> showDate(v); FieldKind.MONTH -> dateToMonth(v); else -> v }
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (f.kind == FieldKind.MULTILINE) Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(f.label, style = txt(12, 800, Ink2)); Text(v, style = txt(15, 600))
        } else {
            Text(f.label, style = txt(12, 800, Ink2), modifier = Modifier.weight(1f))
            Text(shownV, style = if (f.copy || f.key == "number" || f.key == "expires") head(15) else txt(14, 800), maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1.4f, fill = false))
            if (f.key == "expires") card.daysLeft()?.let { d -> Pill(leftText(d), if (d < 0) Color(0xFFEEF1F6) else if (card.isExpiringSoon) Color(0xFFFFF1DC) else Color(0xFFD7F3EC),
                if (d < 0) Color(0xFF3E4C66) else if (card.isExpiringSoon) Color(0xFF8A4300) else Green) }
        }
        if (f.link) MiniButton(Ic.ext, tr("Открыть сайт")) { openLink(ctx, v) }
        if (f.copy || f.link || f.key in setOf("number", "vin", "plate", "owner_lat") || f.kind == FieldKind.MULTILINE) MiniButton(Ic.copy, copyLabel(f.label)) { copySecret(ctx, f.label, v) }
    }
}
