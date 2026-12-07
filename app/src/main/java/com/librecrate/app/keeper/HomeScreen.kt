package com.librecrate.app.keeper

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import com.librecrate.app.LibreCrateApplication
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun HomeScreen(nav: Navigator) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext as LibreCrateApplication
    val scope = rememberCoroutineScope()
    var hasDraft by remember { mutableStateOf(Draft.exists(ctx)) }
    val snap by app.keeperStore.snapshot.collectAsState(initial = KeeperStore.Snapshot(emptyList(), emptyList()))
    val sync by app.keeperSync.state.collectAsState()
    var q by remember { mutableStateOf("") }
    var addCat by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { app.keeperStore.seedCategories() }
    LaunchedEffect(Unit) { app.appUpdate.onAppOpen() }

    val catsById = snap.categories.associate { it.second.id to it.first }
    val expiring = snap.cards.filter { it.isExpiringSoon }.sortedBy { it.daysLeft() }
    val found = if (q.isBlank()) emptyList() else snap.cards.filter { c ->
        val n = q.trim().lowercase()
        c.title.lowercase().contains(n) || c.fields.values.any { it.lowercase().contains(n) } || c.pages.any { it.label.lowercase().contains(n) }
    }

    Screen {
        Column(Modifier.fillMaxSize()) {
            Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(tr("Документы"), style = head(26), modifier = Modifier.weight(1f))
                    val chip = when {
                        !sync.connected -> tr("MEGA выкл.")
                        sync.busy -> "MEGA · …"
                        sync.needsCloudPassword -> tr("MEGA · пароль")
                        sync.lastError != null -> tr("MEGA · ошибка")
                        sync.lastAt > 0 -> "MEGA · " + SimpleDateFormat(
                            if (System.currentTimeMillis() - sync.lastAt < 20 * 3600_000L) "HH:mm" else "d MMM", Locale.getDefault()).format(Date(sync.lastAt))
                        else -> "MEGA"
                    }
                    Row(
                        Modifier.clip(RoundedCornerShape(20.dp)).background(Color.White).border(1.dp, Line2, RoundedCornerShape(20.dp))
                            .clickable(onClickLabel = tr("Синхронизация")) { nav.go(Route.Sync) }.padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(Ic.sync, null, tint = if (sync.lastError != null) Red else Blue, modifier = Modifier.size(14.dp))
                        Text(chip, style = txt(12, 800, if (sync.lastError != null) Red else Blue2))
                    }
                    SquareButton(Ic.settings, tr("Настройки"), { nav.go(Route.Settings) }, size = 48.dp)
                }
                Row(
                    Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(16.dp)).background(Color.White).border(1.dp, Line, RoundedCornerShape(16.dp)).padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(Ic.search, null, tint = Ink2, modifier = Modifier.size(18.dp))
                    Box(Modifier.weight(1f)) {
                        if (q.isEmpty()) Text(tr("Поиск: имя, номер, заметка"), style = txt(14, 600, Ink2.copy(alpha = .7f)))
                        BasicTextField(q, { q = it }, singleLine = true, textStyle = txt(14, 700),
                            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(autoCorrect = false),
                            modifier = Modifier.fillMaxWidth().semantics { contentDescription = tr("Поиск") })
                    }
                    if (q.isNotEmpty()) Box(Modifier.size(48.dp).clickable(onClickLabel = tr("Очистить поиск"), role = androidx.compose.ui.semantics.Role.Button) { q = "" }, contentAlignment = Alignment.Center) {
                        Icon(Ic.close, tr("Очистить поиск"), tint = Ink2, modifier = Modifier.size(18.dp))
                    }
                }
                UpdateBanner()
            }
            if (q.isNotBlank()) {
                LazyVerticalGrid(GridCells.Fixed(1), Modifier.weight(1f), contentPadding = PaddingValues(20.dp, 12.dp, 20.dp, 110.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    item { Text(if (found.isEmpty()) tr("Ничего не найдено") else trf("Найдено: {0}", found.size), style = txt(12, 800, Ink2)) }
                    items(found, key = { it.id }) { c ->
                        val cat = catsById[c.categoryId] ?: BASE_CATEGORIES.last()
                        CardRow(c, cat) { nav.go(Route.CardView(c.id)) }
                    }
                }
            } else LazyVerticalGrid(
                GridCells.Fixed(2), Modifier.weight(1f),
                contentPadding = PaddingValues(20.dp, 14.dp, 20.dp, 110.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (hasDraft) item(span = { GridItemSpan(2) }) {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Tint).border(1.dp, Line2, RoundedCornerShape(18.dp)).padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(tr("Есть несохранённый документ (форма была открыта при блокировке)"), style = txt(13, 800, Navy), modifier = Modifier.weight(1f))
                        GhostButton(tr("Удалить"), { Draft.discard(ctx); hasDraft = false }, height = 44.dp, color = Red)
                        GhostButton(tr("Открыть"), { hasDraft = false; nav.go(Route.Edit(null, null, "draft")) }, height = 44.dp)
                    }
                }
                if (expiring.isNotEmpty()) item(span = { GridItemSpan(2) }) {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Color(0xFFFFF4E8)).border(1.dp, Color(0xFFF2C38B), RoundedCornerShape(18.dp))
                            .clickable { nav.go(Route.CardView(expiring.first().id)) }.padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(OrangeBrush), contentAlignment = Alignment.Center) {
                            Icon(Ic.clock, null, tint = Color.White, modifier = Modifier.size(20.dp))
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(tr("Скоро истекают: ") + plural(expiring.size.toLong(), tr("документ"), tr("документа"), tr("документов")), style = txt(14, 800, Color(0xFF6E3A00)))
                            Text(expiring.take(2).joinToString(" · ") { c -> "${catsById[c.categoryId]?.name?.substringBefore(' ') ?: c.title} — ${leftText(c.daysLeft()!!)}" },
                                style = txt(12, 700, Color(0xFF7A4100)), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                item(span = { GridItemSpan(2) }) {
                    Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                        Text(tr("КАТЕГОРИИ"), style = txt(12, 800, Ink2), modifier = Modifier.weight(1f))
                        Text(plural(snap.cards.size.toLong(), tr("документ"), tr("документа"), tr("документов")), style = txt(12, 700, Ink2))
                    }
                }
                items(snap.categories, key = { it.second.id }) { (def, col) ->
                    val n = snap.cards.count { it.categoryId == col.id }
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 66.dp).shadow(8.dp, RoundedCornerShape(18.dp), spotColor = Blue2.copy(alpha = .3f))
                            .clip(RoundedCornerShape(18.dp)).background(Color.White).clickable { nav.go(Route.Category(col.id)) }.padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(42.dp).clip(RoundedCornerShape(13.dp)).background(def.style.bg), contentAlignment = Alignment.Center) {
                            Icon(Icons.of(def.icon), null, tint = def.style.fg, modifier = Modifier.size(22.dp))
                        }
                        Column {
                            Text(def.name, style = txt(13, 800), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(docsCount(n, def.note), style = txt(12, 700, Ink2))
                        }
                    }
                }
                item {
                    Box(
                        Modifier.fillMaxWidth().height(66.dp).clip(RoundedCornerShape(18.dp)).background(Color.White.copy(alpha = .5f))
                            .border(2.dp, Line2, RoundedCornerShape(18.dp)).clickable { addCat = true },
                        contentAlignment = Alignment.Center,
                    ) { Text(tr("+ Своя категория"), style = txt(13, 800, Blue2)) }
                }
            }
        }
        Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BigButton(tr("Добавить документ"), { nav.go(Route.Edit(null, null)) }, Modifier.weight(1f).height(60.dp), icon = Ic.camera, height = 60.dp)
            SquareButton(Ic.lock, tr("Заблокировать"), { app.lockSession() }, size = 60.dp)
        }
    }
    if (addCat) NameDialog(tr("Новая категория"), "", tr("Создать"), { addCat = false }) { name ->
        addCat = false
        scope.launch { val id = app.keeperStore.addCategory(name); nav.go(Route.Category(id)) }
    }
}
