package com.librecrate.app.keeper

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.librecrate.app.LibreCrateApplication
import kotlinx.coroutines.launch
import org.json.JSONArray
import kotlin.math.roundToInt

/** Каталог категорий: группы, «Добавить» / галочка, «Скрытые» с «Показать», «Своя категория». */
@Composable
fun CatalogScreen(nav: Navigator) {
    val app = LocalContext.current.applicationContext as LibreCrateApplication
    val scope = rememberCoroutineScope()
    val snap by app.keeperStore.snapshot.collectAsState(initial = null)
    var q by remember { mutableStateOf("") }
    var custom by remember { mutableStateOf(false) }
    val s = snap ?: run { Screen {}; return }
    val visible = s.categories.map { it.second.id }.toSet()
    val live = s.all.map { it.second.id }.toSet()
    fun match(name: String) = q.isBlank() || name.lowercase().contains(q.trim().lowercase())
    val hidden = s.all.filter { (_, c) -> s.isHidden(c.id) }

    Screen {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TopBar(tr("Новая категория"), { nav.back() })
            Row(
                Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(16.dp)).background(Color.White).border(1.dp, Line, RoundedCornerShape(16.dp)).padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(Ic.search, null, tint = Ink2, modifier = Modifier.size(18.dp))
                Box(Modifier.weight(1f)) {
                    if (q.isEmpty()) Text(tr("Найти категорию"), style = txt(14, 600, Ink2.copy(alpha = .7f)))
                    BasicTextField(q, { q = it }, singleLine = true, textStyle = txt(14, 700), modifier = Modifier.fillMaxWidth().semantics { contentDescription = tr("Найти категорию") })
                }
            }
            CATALOG_GROUPS.forEach { (group, ids) ->
                // в группе — новые категории и прежние, убранные с главной (их можно вернуть отсюда же)
                val defs = ids.mapNotNull { id -> knownCategory(id)?.let { d -> s.def(id)?.let { d.copy(name = it.name) } ?: d } }
                    .filter { d -> (CATALOG_CATEGORIES.any { it.id == d.id } || d.id !in visible) && !s.isHidden(d.id) && match(d.name) }
                if (defs.isNotEmpty()) {
                    Text(group.uppercase(), style = txt(11, 800, Ink2), modifier = Modifier.padding(top = 4.dp))
                    Panel {
                        defs.forEachIndexed { i, d ->
                            if (i > 0) PanelDivider()
                            CatalogRow(d, catalogPreview(d)) {
                                if (d.id in visible && d.id in live) DoneMark()
                                else SmallButton(tr("Добавить"), Ic.plus, primary = true) { scope.safeLaunch { if (!app.keeperStore.showCategory(d.id)) saveFailed() } }
                            }
                        }
                    }
                }
            }
            val shownHidden = hidden.filter { match(it.first.name) }
            if (shownHidden.isNotEmpty()) {
                Text(tr("Скрытые").uppercase(), style = txt(11, 800, Ink2), modifier = Modifier.padding(top = 4.dp))
                Panel {
                    shownHidden.forEachIndexed { i, (d, c) ->
                        if (i > 0) PanelDivider()
                        CatalogRow(d, countText(s.cards.count { it.categoryId == c.id }, d)) {
                            SmallButton(tr("Показать"), Ic.eye, primary = false) { scope.safeLaunch { if (!app.keeperStore.showCategory(c.id)) saveFailed() } }
                        }
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp).height(56.dp).clip(RoundedCornerShape(18.dp)).background(Color.White.copy(alpha = .6f))
                    .border(2.dp, Line2, RoundedCornerShape(18.dp)).clickable { custom = true },
                horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Ic.plus, null, tint = Blue2, modifier = Modifier.size(18.dp))
                Text(" " + tr("Своя категория"), style = txt(14, 800, Blue2))
            }
        }
    }
    if (custom) NameDialog(tr("Своя категория"), "", tr("Создать"), { custom = false }) { name ->
        custom = false
        scope.safeLaunch { val id = app.keeperStore.addCategory(name); if (id != null) nav.replace(Route.Category(id)) else saveFailed() }
    }
}

@Composable
fun Panel(content: @Composable () -> Unit) =
    Column(Modifier.fillMaxWidth().shadow(8.dp, RoundedCornerShape(20.dp), spotColor = Blue2.copy(alpha = .3f)).clip(RoundedCornerShape(20.dp)).background(Color.White)) { content() }

@Composable
fun PanelDivider() = Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp).height(1.dp).background(Line.copy(alpha = .6f)))

@Composable
private fun CatalogRow(d: CategoryDef, sub: String, action: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 68.dp).padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(42.dp).clip(RoundedCornerShape(13.dp)).background(d.style.bg), contentAlignment = Alignment.Center) {
            Icon(Icons.of(d.icon), null, tint = d.style.fg, modifier = Modifier.size(22.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            FitText(d.name, txt(14, 800), maxLines = 2, minSize = 11)
            Text(sub, style = txt(12, 600, Ink2), maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        action()
    }
}

@Composable
private fun DoneMark() = Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xFFD7F3EC)), contentAlignment = Alignment.Center) {
    Icon(Ic.check, tr("Добавлена"), tint = Green, modifier = Modifier.size(18.dp))
}

@Composable
fun SmallButton(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector?, primary: Boolean, onClick: () -> Unit) = Row(
    Modifier.height(40.dp).clip(RoundedCornerShape(12.dp)).then(if (primary) Modifier.background(BlueBrush) else Modifier.background(Color.White).border(1.dp, Line, RoundedCornerShape(12.dp)))
        .clickable(onClick = onClick).padding(horizontal = 12.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
) {
    if (icon != null) Icon(icon, null, tint = if (primary) Color.White else Blue2, modifier = Modifier.size(15.dp))
    Text(text, style = txt(13, 800, if (primary) Color.White else Blue2))
}

// ------------------------------------------------------------------ поля

/** Значок вида поля (текст, дата, секретное, многострочное, список). */
@Composable
fun KindPill(kind: FieldKind) {
    val (t, ic, bg, fg) = when (kind) {
        FieldKind.DATE, FieldKind.MONTH -> Quad(tr("Дата"), Ic.tDate, Color(0xFFE3F6E0), Color(0xFF2E7D32))
        FieldKind.SECRET -> Quad(tr("Секретное"), Ic.secret, Color(0xFFFFE8DC), Color(0xFFC2410C))
        FieldKind.MULTILINE -> Quad(tr("Многострочное"), Ic.tMulti, Color(0xFFECE4FF), Color(0xFF6A3FD6))
        FieldKind.LIST -> Quad(tr("Список"), Ic.tMulti, Color(0xFFFFF1CC), Color(0xFF8A6100))
        else -> Quad(tr("Текст"), Ic.tText, Color(0xFFE2F0FF), Color(0xFF1F6FB8))
    }
    Row(Modifier.clip(RoundedCornerShape(8.dp)).background(bg).padding(horizontal = 7.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Icon(ic, null, tint = fg, modifier = Modifier.size(11.dp))
        Text(t, style = txt(11, 800, fg))
    }
}

private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

/** Лист «Новое поле»: название, вид, где (вся категория / только этот документ). */
@Composable
fun AddFieldSheet(allowDocOnly: Boolean, onDismiss: () -> Unit, onAdd: (name: String, kind: FieldKind, wholeCategory: Boolean) -> Unit) {
    var name by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf(FieldKind.TEXT) }
    var whole by remember { mutableStateOf(true) }
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().clickable(indication = null, interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }) { onDismiss() },
            contentAlignment = Alignment.BottomCenter) {
            Column(
                Modifier.fillMaxWidth().imePadding().clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)).background(Color.White)
                    .clickable(indication = null, interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }) {}
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Box(Modifier.align(Alignment.CenterHorizontally).size(44.dp, 5.dp).clip(RoundedCornerShape(99.dp)).background(Line))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("Новое поле"), style = head(18), modifier = Modifier.weight(1f))
                    HintMark(tr("Своё поле появится в форме и на экране документа. Секретное — скрыто точками, показывается на 30 секунд и не участвует в поиске."))
                }
                KField(tr("Название"), name, { name = it.take(40) }, Modifier.fillMaxWidth())
                Text(tr("Тип"), style = txt(12, 800, Ink2))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(FieldKind.TEXT to (tr("Текст") to Ic.tText), FieldKind.DATE to (tr("Дата") to Ic.tDate),
                        FieldKind.SECRET to (tr("Секретное") to Ic.secret), FieldKind.MULTILINE to (tr("Многострочное") to Ic.tMulti)).forEach { (k, p) ->
                        val on = kind == k
                        Column(
                            Modifier.weight(1f).height(72.dp).clip(RoundedCornerShape(14.dp)).background(if (on) Soft else Color.White)
                                .border(if (on) 2.dp else 1.dp, if (on) Blue else Line, RoundedCornerShape(14.dp)).clickable { kind = k }.padding(4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
                        ) {
                            Icon(p.second, null, tint = if (on) Blue2 else Ink2, modifier = Modifier.size(18.dp))
                            FitText(p.first, txt(11, 800, if (on) Blue2 else Ink), maxLines = 1, minSize = 8)
                        }
                    }
                }
                if (allowDocOnly) {
                    Text(tr("Где"), style = txt(12, 800, Ink2))
                    Segmented(listOf(tr("Вся категория"), tr("Только этот документ")), if (whole) 0 else 1) { whole = it == 0 }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    GhostButton(tr("Отмена"), onDismiss, Modifier.weight(1f))
                    BigButton(tr("Добавить"), { if (name.isNotBlank()) onAdd(name.trim(), kind, whole || !allowDocOnly) }, Modifier.weight(2f), icon = Ic.check, enabled = name.isNotBlank())
                }
            }
        }
    }
}

/** Переключатель из нескольких вариантов (Карта | Счёт, Вся категория | Только этот документ). */
@Composable
fun Segmented(items: List<String>, selected: Int, icons: List<androidx.compose.ui.graphics.vector.ImageVector?>? = null, height: androidx.compose.ui.unit.Dp = 44.dp, onSelect: (Int) -> Unit) =
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Soft).border(1.dp, Line, RoundedCornerShape(14.dp)).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        items.forEachIndexed { i, t ->
            val on = i == selected
            Row(
                Modifier.weight(1f).height(height).clip(RoundedCornerShape(11.dp)).then(if (on) Modifier.background(Color.White).border(1.dp, Line, RoundedCornerShape(11.dp)) else Modifier)
                    .clickable { onSelect(i) },
                horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
            ) {
                icons?.getOrNull(i)?.let { Icon(it, null, tint = if (on) Blue2 else Ink2, modifier = Modifier.size(18.dp)); Box(Modifier.size(6.dp)) }
                FitText(t, txt(13, 800, if (on) Navy else Ink2), maxLines = 1, minSize = 9)
            }
        }
    }

/**
 * Поля категории: порядок — перетаскиванием за ручку, удаление — корзиной, «Добавить поле», напоминание.
 * Встроенные поля категории не удаляются, а скрываются (значения у документов остаются и показываются).
 */
@Composable
fun FieldsScreen(nav: Navigator, catId: String) {
    val app = LocalContext.current.applicationContext as LibreCrateApplication
    val scope = rememberCoroutineScope()
    val snap by app.keeperStore.snapshot.collectAsState(initial = null)
    val s = snap ?: run { Screen {}; return }
    val def = s.def(catId) ?: run { Screen {}; return }
    val cfg0 = s.cfg(catId) ?: CatConfig()
    val rows = remember { mutableStateListOf<FieldDef>().apply { addAll(categoryFields(def, cfg0)) } }
    val removedCustom = remember { mutableStateListOf<String>() }
    val hidden = remember { mutableStateListOf<String>().apply { addAll(cfg0.hidden) } }
    var remind by remember { mutableStateOf(catRemind(def, cfg0)) }
    var add by remember { mutableStateOf(false) }
    var dragIdx by remember { mutableStateOf(-1) }
    var dragDy by remember { mutableStateOf(0f) }
    val rowPx = with(LocalDensity.current) { 58.dp.toPx() }

    fun save() {
        val m = linkedMapOf<String, String>()
        // своё поле: описание "x.<id>"; удалённое — отсутствует (пустое значение со свежей отметкой времени)
        rows.filter { it.custom }.forEach { f ->
            val id = f.key.removePrefix("s.").removePrefix("x.")
            m["x.$id"] = CustomField(id, f.label, f.kind).descriptor()
        }
        removedCustom.forEach { m[it] = "" }
        cfg0.hidden.forEach { if (it !in hidden) m["b.$it"] = "" }
        hidden.forEach { m["b.$it"] = "hide" }
        m["order"] = JSONArray(rows.map { if (it.custom) it.key.removePrefix("s.") else it.key }).toString()
        m["remind"] = remind.toString()
        scope.safeLaunch { if (app.keeperStore.saveCatConfig(catId, m)) nav.back() else saveFailed() }
    }

    Screen {
        Column(Modifier.fillMaxSize()) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState(), enabled = dragIdx < 0).padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                TopBar(tr("Поля категории"), { nav.back() }, sub = def.name)
                Panel {
                    rows.forEachIndexed { i, f -> androidx.compose.runtime.key(f.key) {
                        val lifted = i == dragIdx
                        Row(
                            Modifier.fillMaxWidth().height(58.dp).zIndex(if (lifted) 1f else 0f)
                                .offset { IntOffset(0, if (lifted) dragDy.roundToInt() else 0) }
                                .then(if (lifted) Modifier.shadow(12.dp, RoundedCornerShape(14.dp)).background(Color.White, RoundedCornerShape(14.dp)) else Modifier)
                                .padding(start = 4.dp, end = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier.size(44.dp).pointerInput(Unit) {
                                    detectDragGestures(
                                        onDragStart = { dragIdx = rows.indexOf(f); dragDy = 0f },
                                        onDragEnd = { dragIdx = -1; dragDy = 0f }, onDragCancel = { dragIdx = -1; dragDy = 0f },
                                        onDrag = { ch, d ->
                                            ch.consume()
                                            dragDy += d.y
                                            val from = dragIdx
                                            if (from < 0) return@detectDragGestures
                                            val to = (from + (dragDy / rowPx).roundToInt()).coerceIn(0, rows.lastIndex)
                                            if (to != from) { val item = rows.removeAt(from); rows.add(to, item); dragDy -= (to - from) * rowPx; dragIdx = to }
                                        },
                                    )
                                }.semantics { contentDescription = tr("Перетащить") },
                                contentAlignment = Alignment.Center,
                            ) { Icon(Ic.drag, null, tint = Ink2, modifier = Modifier.size(20.dp)) }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(f.label, style = txt(14, 800), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                KindPill(f.kind)
                            }
                            Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).clickable(onClickLabel = tr("Удалить поле")) {
                                rows.remove(f)
                                if (f.custom) removedCustom.add(f.key.removePrefix("s.")) else hidden.add(f.key)
                            }, contentAlignment = Alignment.Center) { Icon(Ic.trash, tr("Удалить поле"), tint = Red, modifier = Modifier.size(18.dp)) }
                        }
                        if (i < rows.lastIndex && !lifted) PanelDivider()
                    } }
                }
                Row(
                    Modifier.fillMaxWidth().height(52.dp).clip(RoundedCornerShape(16.dp)).background(Color.White.copy(alpha = .6f))
                        .border(2.dp, Line2, RoundedCornerShape(16.dp)).clickable { add = true },
                    horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Ic.plus, null, tint = Blue2, modifier = Modifier.size(18.dp))
                    Text(" " + tr("Добавить поле"), style = txt(14, 800, Blue2))
                }
                // скрытые встроенные поля можно вернуть
                if (hidden.isNotEmpty()) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("Скрытые поля:"), style = txt(12, 800, Ink2))
                    Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        hidden.toList().forEach { k ->
                            val f = def.allFields.firstOrNull { it.key == k } ?: return@forEach
                            SmallButton(f.label, Ic.plus, primary = false) { hidden.remove(k); rows.add(f) }
                        }
                    }
                }
                WhiteCard {
                    Row(Modifier.padding(16.dp, 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(tr("Напоминать до окончания"), style = txt(14, 700), modifier = Modifier.weight(1f))
                        REMIND_OPTIONS.filter { it in listOf(0, 7, 30, 90) || it == remind }.forEach { d ->
                            val on = remind == d
                            Text(if (d == 0) tr("Нет") else d.toString(), style = txt(13, 800, if (on) Color.White else Navy),
                                modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(if (on) Blue else Soft).clickable { remind = d }.padding(horizontal = 10.dp, vertical = 8.dp))
                        }
                    }
                }
            }
            BigButton(tr("Сохранить"), { save() }, Modifier.fillMaxWidth().padding(20.dp, 8.dp, 20.dp, 16.dp), icon = Ic.check)
        }
    }
    if (add) AddFieldSheet(allowDocOnly = false, onDismiss = { add = false }) { name, kind, _ ->
        add = false
        rows.add(CustomField(CustomField.newId(), name, kind).toDef())
    }
}

/** Варианты напоминания (дн.). */
val REMIND_OPTIONS = listOf(0, 7, 30, 90, 180)

