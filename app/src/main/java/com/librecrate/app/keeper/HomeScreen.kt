package com.librecrate.app.keeper

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(nav: Navigator) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext as LibreCrateApplication
    val scope = rememberCoroutineScope()
    var hasDraft by remember { mutableStateOf(Draft.exists(ctx)) }
    val snap by app.keeperStore.snapshot.collectAsState(initial = KeeperStore.Snapshot(emptyList(), emptyList()))
    val sync by app.keeperSync.state.collectAsState()
    var q by remember { mutableStateOf("") }
    var menuFor by remember { mutableStateOf<String?>(null) }
    var renameCat by remember { mutableStateOf<com.librecrate.app.data.model.Collection?>(null) }
    var confirmDelete by remember { mutableStateOf<com.librecrate.app.data.model.Collection?>(null) }
    LaunchedEffect(Unit) { app.keeperStore.seedCategories() }
    LaunchedEffect(Unit) { app.appUpdate.onAppOpen() }

    val catsById = snap.all.associate { it.second.id to it.first }
    val expiring = snap.cards.filter { it.isExpiringSoon }.sortedBy { it.daysLeft() }
    // поиск — по заголовку, обычным полям и подписям страниц; секреты (CVV, PIN, пароли, фразы) не ищутся
    val found = if (q.isBlank()) emptyList() else snap.cards.filter { c ->
        val n = q.trim().lowercase()
        c.title.lowercase().contains(n) || searchableValues(c.fields).any { it.lowercase().contains(n) } || c.pages.any { it.label.lowercase().contains(n) }
    }

    Screen {
        Column(Modifier.fillMaxSize()) {
            Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FitText(tr("Документы"), head(26), Modifier.weight(1f), maxLines = 1, minSize = 16)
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
                            // название документа целиком (раньше — первое слово категории: «Медицина», «Банк»)
                            Text(expiring.take(2).joinToString(" · ") { c -> "${c.title} — ${leftText(c.daysLeft()!!)}" },
                                style = txt(12, 700, Color(0xFF7A4100)), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                item(span = { GridItemSpan(2) }) {
                    Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                        Text(tr("КАТЕГОРИИ"), style = txt(12, 800, Ink2), modifier = Modifier.weight(1f))
                        Text(plural(snap.cards.count { c -> snap.categories.any { it.second.id == c.categoryId } }.toLong(), tr("документ"), tr("документа"), tr("документов")), style = txt(12, 700, Ink2))
                    }
                }
                items(snap.categories, key = { it.second.id }) { (def, col) ->
                    val n = snap.cards.count { it.categoryId == col.id }
                    Box {
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 66.dp).shadow(8.dp, RoundedCornerShape(18.dp), spotColor = Blue2.copy(alpha = .3f))
                                .clip(RoundedCornerShape(18.dp)).background(Color.White)
                                .then(if (menuFor == col.id) Modifier.border(2.dp, Blue, RoundedCornerShape(18.dp)) else Modifier)
                                .combinedClickable(onLongClickLabel = tr("Настроить категорию"), onLongClick = { menuFor = col.id }) { nav.go(Route.Category(col.id)) }
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.size(42.dp).clip(RoundedCornerShape(13.dp)).background(def.style.bg), contentAlignment = Alignment.Center) {
                                Icon(Icons.of(def.icon), null, tint = def.style.fg, modifier = Modifier.size(22.dp))
                            }
                            Column {
                                FitText(def.name, txt(13, 800), maxLines = 2, minSize = 10)
                                Text(countText(n, def), style = txt(12, 700, Ink2))
                            }
                        }
                        // долгое нажатие: пустую — переименовать / убрать с главной; с документами — переименовать / скрыть
                        androidx.compose.material3.DropdownMenu(menuFor == col.id, { menuFor = null }, Modifier.background(Color.White)) {
                            androidx.compose.material3.DropdownMenuItem({ Text(tr("Переименовать"), style = txt(15, 700)) }, { menuFor = null; renameCat = col },
                                leadingIcon = { Icon(Ic.edit, null, tint = Blue2, modifier = Modifier.size(18.dp)) })
                            // постоянная категория убирается с главной (вернуть — из каталога); своя пустая удаляется — с подтверждением
                            if (n == 0) androidx.compose.material3.DropdownMenuItem({ Text(if (isFixedCategory(col.id)) tr("Убрать с главной") else tr("Удалить категорию"), style = txt(15, 700)) }, {
                                menuFor = null
                                if (isFixedCategory(col.id)) scope.safeLaunch { if (!app.keeperStore.deleteCategory(col, snap.cards)) saveFailed() } else confirmDelete = col
                            }, leadingIcon = { Icon(Ic.minus, null, tint = Blue2, modifier = Modifier.size(18.dp)) })
                            else androidx.compose.material3.DropdownMenuItem({ Text(tr("Скрыть"), style = txt(15, 700)) }, {
                                menuFor = null; scope.safeLaunch { if (!app.keeperStore.hideCategory(col.id)) saveFailed() }
                                android.widget.Toast.makeText(ctx, tr("Документы остаются; вернуть категорию — в «+ Категория»"), android.widget.Toast.LENGTH_LONG).show()
                            }, leadingIcon = { Icon(Ic.eyeOff, null, tint = Blue2, modifier = Modifier.size(18.dp)) },
                                trailingIcon = { HintMark(tr("Документы останутся в хранилище и в поиске; вернуть категорию на главную — в каталоге «+ Категория», раздел «Скрытые».")) })
                        }
                    }
                }
                item {
                    Row(
                        Modifier.fillMaxWidth().height(66.dp).clip(RoundedCornerShape(18.dp)).background(Color.White.copy(alpha = .5f))
                            .border(2.dp, Line2, RoundedCornerShape(18.dp)).clickable { nav.go(Route.Catalog) },
                        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Ic.plus, null, tint = Blue2, modifier = Modifier.size(16.dp))
                        Text(" " + tr("Категория"), style = txt(13, 800, Blue2))
                    }
                }
            }
        }
        Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BigButton(tr("Добавить документ"), { nav.go(Route.Edit(null, null)) }, Modifier.weight(1f).height(60.dp), icon = Ic.camera, height = 60.dp)
            SquareButton(Ic.lock, tr("Заблокировать"), { app.requestLock() }, size = 60.dp)
        }
    }
    confirmDelete?.let { c ->
        ConfirmDialog(tr("Удалить категорию?"), trf("Категория «{0}» пустая.", catsById[c.id]?.name ?: c.name), tr("Удалить"), { confirmDelete = null }) {
            confirmDelete = null
            val cards = snap.cards
            scope.safeLaunch { if (!app.keeperStore.deleteCategory(c, cards)) saveFailed() }
        }
    }
    renameCat?.let { c ->
        NameDialog(tr("Переименовать"), catsById[c.id]?.name ?: c.name, tr("Сохранить"), { renameCat = null }) { n ->
            renameCat = null; scope.safeLaunch { if (!app.keeperStore.renameCategory(c, n)) saveFailed() }
        }
    }
}
