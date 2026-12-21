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
    val s = snap ?: run { Screen {}; return } // снимок ещё грузится — ждём, не трогаем навигацию
    val pair = s.categories.firstOrNull { it.second.id == catId }
    // категория есть только когда снимок загружен и её в нём нет — тогда её удалили на другом устройстве
    if (pair == null) { LaunchedEffect(Unit) { if (nav.top == Route.Category(catId)) nav.back() }; Screen {}; return }
    val (def, col) = pair
    val all = s.cards.filter { it.categoryId == catId }.sortedWith(compareBy({ it.isExpired }, { it.title.lowercase() }))
    val expired = all.count { it.isExpired }
    val shown = when (filter) { 1 -> all.filter { !it.isExpired }; 2 -> all.filter { it.isExpired }; else -> all }

    Screen {
        Column(Modifier.fillMaxSize().padding(start = 20.dp, end = 20.dp, top = 18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            TopBar(def.name, { nav.back() }) {
                Box {
                    SquareButton(Ic.more, tr("Настроить категорию"), { menu = true })
                    DropdownMenu(menu, { menu = false }, Modifier.background(Color.White)) {
                        DropdownMenuItem({ Text(tr("Переименовать"), style = txt(15, 700)) }, { menu = false; rename = true })
                        DropdownMenuItem({ Text(tr("Удалить категорию"), style = txt(15, 700, Red)) }, { menu = false; delete = true })
                    }
                }
            }
            if (!def.note && expired > 0) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(trf("Все · {0}", all.size), trf("Действуют · {0}", all.size - expired), trf("Истёкшие · {0}", expired)).forEachIndexed { i, t ->
                    val on = filter == i
                    Text(t, style = txt(13, if (on) 800 else 700, if (on) Color.White else Navy), modifier = Modifier.clip(RoundedCornerShape(14.dp))
                        .background(if (on) Navy else Color.White).then(if (on) Modifier else Modifier.border(1.dp, Line, RoundedCornerShape(14.dp)))
                        .clickable { filter = i }.padding(horizontal = 14.dp, vertical = 9.dp))
                }
            }
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 100.dp)) {
                if (shown.isEmpty()) item {
                    Text(if (def.note) tr("Заметок пока нет") else tr("Документов пока нет"), style = txt(14, 700, Ink2), modifier = Modifier.padding(vertical = 20.dp))
                }
                items(shown, key = { it.id }) { c -> CardRow(c, def) { nav.go(Route.CardView(c.id)) } }
                item {
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Color.White.copy(alpha = .6f)).border(1.dp, Line, RoundedCornerShape(18.dp)).padding(12.dp, 10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(tr("ПОЛЯ ЭТОЙ КАТЕГОРИИ"), style = txt(11, 800, Ink2))
                        Text(def.fields.joinToString(" · ") { it.label } + if (def.defaultRemindDays > 0) trf(" · напомнить за {0} дн.", def.defaultRemindDays) else "", style = txt(13, 600))
                    }
                }
            }
        }
        BigButton(if (def.note) tr("Новая заметка") else tr("Добавить документ"), { nav.go(Route.Edit(null, catId)) },
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(20.dp).height(60.dp), icon = if (def.note) Ic.plus else Ic.camera, height = 60.dp)
    }
    if (rename) NameDialog(tr("Переименовать"), def.name, tr("Сохранить"), { rename = false }) { n -> rename = false; scope.launch { app.keeperStore.renameCategory(col, n) } }
    if (delete) ConfirmDialog(tr("Удалить категорию?"), if (all.isEmpty()) trf("Категория «{0}» пустая.", def.name) else trf("Сначала перенесите или удалите документы — в категории их {0}.", all.size),
        if (all.isEmpty()) tr("Удалить") else tr("Понятно"), { delete = false }) {
        delete = false
        if (all.isEmpty()) scope.launch { if (app.keeperStore.deleteCategory(col, s.cards)) nav.back() else Toast.makeText(ctx, tr("Не удалось удалить"), Toast.LENGTH_SHORT).show() }
    }
}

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
    // через минуту убрать из буфера, если там всё ещё наш номер
    val stamp = SystemClock.elapsedRealtime()
    lastCopy = stamp
    Handler(Looper.getMainLooper()).postDelayed({
        if (lastCopy != stamp) return@postDelayed
        runCatching {
            val cur = cm.primaryClip
            val ours = cur != null && cur.itemCount > 0 && cur.getItemAt(0).text?.toString() == value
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
    val def = s.categories.firstOrNull { it.second.id == card.categoryId }?.first ?: BASE_CATEGORIES.last()

    Screen {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TopBar(card.title, { nav.back() }, sub = def.name) {
                SquareButton(Ic.edit, tr("Изменить"), { nav.go(Route.Edit(card.id, card.categoryId)) })
                SquareButton(Ic.trash, tr("Удалить"), { del = true }, tint = Red, border = Color(0xFFF2C9C9))
            }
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
            val shown = def.fields.filter { !card.fields[it.key].isNullOrBlank() } +
                card.fields.keys.filter { k -> def.fields.none { it.key == k } && !card.fields[k].isNullOrBlank() }.map { FieldDef(it, it) }
            if (shown.isNotEmpty()) WhiteCard {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                    shown.forEachIndexed { i, f ->
                        val v = card.fields[f.key]!!
                        val shownV = if (f.kind == FieldKind.DATE) showDate(v) else v
                        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (f.kind == FieldKind.MULTILINE) Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(f.label, style = txt(12, 800, Ink2)); Text(v, style = txt(15, 600))
                            } else {
                                Text(f.label, style = txt(12, 800, Ink2), modifier = Modifier.weight(1f))
                                Text(shownV, style = if (f.key == "number" || f.key == "expires") head(15) else txt(14, 800), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                if (f.key == "expires") card.daysLeft()?.let { d -> Pill(leftText(d), if (d < 0) Color(0xFFEEF1F6) else if (card.isExpiringSoon) Color(0xFFFFF1DC) else Color(0xFFD7F3EC),
                                    if (d < 0) Color(0xFF3E4C66) else if (card.isExpiringSoon) Color(0xFF8A4300) else Green) }
                            }
                            if (f.key in setOf("number", "vin", "plate", "owner_lat") || f.kind == FieldKind.MULTILINE) Box(
                                Modifier.size(48.dp).padding(5.dp).clip(RoundedCornerShape(10.dp)).background(Soft).clickable(onClickLabel = copyLabel(f.label), role = androidx.compose.ui.semantics.Role.Button) { copySecret(ctx, f.label, v) },
                                contentAlignment = Alignment.Center,
                            ) { Icon(Ic.copy, copyLabel(f.label), tint = Blue2, modifier = Modifier.size(16.dp)) }
                        }
                        if (i < shown.lastIndex) Box(Modifier.fillMaxWidth().height(1.dp).background(Line.copy(alpha = .6f)))
                    }
                }
            }
            if (card.expires != null) WhiteCard {
                Row(Modifier.padding(16.dp, 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (card.remindDays > 0) trf("Предупреждение в приложении за {0} дн. до конца", card.remindDays) else tr("Без предупреждения"), style = txt(14, 700), modifier = Modifier.weight(1f))
                    Check(card.remindDays > 0)
                }
            }
            if (card.pages.isNotEmpty()) BigButton(tr("Показать крупно"), { nav.go(Route.Viewer(card.id, 0)) }, Modifier.fillMaxWidth())
            else GhostButton(tr("Добавить фото или PDF"), { nav.go(Route.Edit(card.id, card.categoryId)) }, Modifier.fillMaxWidth())
        }
    }
    if (del) ConfirmDialog(tr("Удалить документ?"), trf("«{0}» и все его страницы будут удалены на всех устройствах.", card.title), tr("Удалить"), { del = false }) {
        del = false
        scope.launch { app.keeperStore.deleteCard(card); nav.back() }
    }
}
