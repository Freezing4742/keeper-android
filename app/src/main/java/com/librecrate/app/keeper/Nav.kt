package com.librecrate.app.keeper

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.librecrate.app.LibreCrateApplication
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first

sealed interface Route {
    object Lock : Route
    object Setup : Route
    object Home : Route
    data class Category(val id: String) : Route
    data class CardView(val id: String) : Route
    /** cardId == null — новый документ в категории catId. */
    data class Edit(val cardId: String?, val catId: String?, val startWith: String? = null) : Route
    data class Viewer(val cardId: String, val page: Int) : Route
    /** Каталог категорий («+ Категория»). */
    object Catalog : Route
    /** Поля категории (свои поля, порядок, напоминание). */
    data class Fields(val catId: String) : Route
    object Sync : Route
    object Settings : Route
}

class Navigator(start: Route) {
    val stack = mutableStateListOf(start)
    val top get() = stack.last()
    fun go(r: Route) { stack.add(r) }
    fun back(): Boolean = if (stack.size > 1) { stack.removeAt(stack.lastIndex); true } else false
    fun reset(r: Route) { stack.clear(); stack.add(r) }
    fun replace(r: Route) { stack.removeAt(stack.lastIndex); stack.add(r) }
}

@Composable
fun KeeperRoot() {
    val app = LocalContext.current.applicationContext as LibreCrateApplication
    val nav = remember {
        Navigator(
            when {
                !app.encryptionManager.isPasswordSet() -> Route.Setup
                app.encryptionManager.getMasterKeyForSession() != null && app.vaultRepository.isOpen() -> Route.Home
                else -> Route.Lock
            }
        )
    }
    val locked by app.sessionLocked.collectAsState()
    LaunchedEffect(locked) { if (locked && nav.top != Route.Lock && nav.top != Route.Setup) nav.reset(Route.Lock) }

    // Синхронизация: после изменений (через 30 с тишины — копия выгружается целиком, не дёргаем на каждую букву),
    // сразу после разблокировки и по расписанию, пока хранилище открыто. Отметку «есть изменения» ставит само хранилище.
    LaunchedEffect(Unit) {
        app.keeperStore.changed.debounce(30_000).collect {
            if (app.keeperSync.state.value.autoOnChange && app.vaultRepository.isOpen()) app.keeperSync.syncNow()
        }
    }
    LaunchedEffect(locked, nav.top == Route.Lock || nav.top == Route.Setup) {
        if (locked || nav.top == Route.Lock || nav.top == Route.Setup) return@LaunchedEffect
        app.keeperStore.tidy()
        while (true) {
            if (app.vaultRepository.isOpen() && app.keeperSync.state.value.connected) app.keeperSync.syncNow()
            val m = app.keeperSync.state.value.intervalMin
            if (m <= 0) { app.keeperSync.state.first { it.intervalMin > 0 } } else delay(m * 60_000L)
        }
    }

    BackHandler(enabled = nav.stack.size > 1) { nav.back() }

    when (val r = nav.top) {
        Route.Lock -> LockScreen(onOpen = { nav.reset(Route.Home) })
        Route.Setup -> SetupScreen(onDone = { nav.reset(Route.Home) })
        Route.Home -> HomeScreen(nav)
        is Route.Category -> CategoryScreen(nav, r.id)
        is Route.CardView -> CardScreen(nav, r.id)
        is Route.Edit -> EditScreen(nav, r.cardId, r.catId, r.startWith)
        is Route.Viewer -> ViewerScreen(nav, r.cardId, r.page)
        Route.Catalog -> CatalogScreen(nav)
        is Route.Fields -> FieldsScreen(nav, r.catId)
        Route.Sync -> SyncScreen(nav)
        Route.Settings -> SettingsScreen(nav)
    }
}
