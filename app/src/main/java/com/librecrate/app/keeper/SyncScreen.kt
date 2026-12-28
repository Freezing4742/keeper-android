package com.librecrate.app.keeper

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.librecrate.app.LibreCrateApplication
import com.librecrate.app.sync.mega.MegaException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun bytesText(b: Long): String = when {
    b >= 1L shl 30 -> tr("%.1f ГБ").format(b / (1024.0 * 1024 * 1024)).replace('.', ',')
    b >= 1L shl 20 -> trf("{0} МБ", b / (1024 * 1024))
    b >= 1024 -> trf("{0} КБ", b / 1024)
    else -> trf("{0} Б", b)
}

private fun agoText(at: Long): String {
    if (at <= 0) return tr("ещё не было")
    val min = (System.currentTimeMillis() - at) / 60_000
    return when {
        min < 1 -> tr("только что")
        min < 60 -> trf("{0} мин назад", min)
        min < 24 * 60 -> tr("сегодня в ") + SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(at))
        else -> SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()).format(Date(at))
    }
}

@Composable
fun SyncScreen(nav: Navigator) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext as LibreCrateApplication
    val scope = rememberCoroutineScope()
    val st by app.keeperSync.state.collectAsState()
    var err by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var logout by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }

    Screen {
        Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            TopBar(tr("Синхронизация"), { nav.back() })
            if (!st.connected) {
                var email by remember { mutableStateOf("") }
                var pw by remember { mutableStateOf("") }
                var code by remember { mutableStateOf("") }
                var vpw by remember { mutableStateOf("") }
                fun connect() {
                    if (email.isBlank() || pw.isEmpty() || vpw.isEmpty()) { err = tr("Заполните почту, пароль MEGA и пароль хранителя"); return }
                    busy = true; err = null
                    scope.launch {
                        val ok = withContext(Dispatchers.Default) { app.encryptionManager.checkPassword(vpw) }
                        if (!ok) { err = tr("Неверный пароль хранителя"); busy = false; return@launch }
                        err = try { app.keeperSync.connect(email, pw, code, vpw); app.keeperSync.syncNow(manual = true) }
                        catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (e: MegaException) { e.message ?: tr("Ошибка MEGA") } catch (e: Exception) { trf("Ошибка: {0}", e.javaClass.simpleName) }
                        pw = ""; vpw = ""; busy = false
                    }
                }
                Banner(tr("Документы уходят в MEGA зашифрованным файлом (у каждого устройства свой). Без пароля хранителя его не открыть — ни MEGA, ни кому-либо ещё."))
                WhiteCard {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(tr("Аккаунт MEGA"), style = head(16))
                        KField(tr("Почта"), email, { email = it }, Modifier.fillMaxWidth(), keyboard = KeyboardType.Email)
                        KField(tr("Пароль MEGA"), pw, { pw = it }, Modifier.fillMaxWidth(), password = true)
                        KField(tr("Код 2FA (если включён)"), code, { code = it.filter(Char::isDigit).take(6) }, Modifier.fillMaxWidth(), keyboard = KeyboardType.Number)
                        KField(tr("Пароль хранителя"), vpw, { vpw = it }, Modifier.fillMaxWidth(), password = true, imeAction = ImeAction.Done, onDone = { connect() })
                        Text(tr("На всех устройствах вводите один и тот же аккаунт MEGA и пароль хранителя — тогда они синхронизируются между собой."), style = txt(12, 600, Ink2))
                    }
                }
                ErrorText(err)
                if (busy) CircularProgressIndicator(color = Blue, modifier = Modifier.align(Alignment.CenterHorizontally))
                else BigButton(tr("Подключить MEGA"), { connect() }, Modifier.fillMaxWidth(), icon = Ic.cloud)
            } else {
                WhiteCard {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Box(Modifier.size(46.dp).clip(RoundedCornerShape(14.dp)).background(Color(0xFFD9272E)), contentAlignment = Alignment.Center) {
                                Text("M", style = head(20, Color.White))
                            }
                            Column(Modifier.weight(1f)) {
                                Text("MEGA", style = head(16))
                                Text(st.email, style = txt(13, 700, Ink2), maxLines = 1)
                            }
                            if (st.lastError == null) Pill(tr("подключено"), Color(0xFFD7F3EC), Green) else Pill(tr("ошибка"), Color(0xFFFFECEC), Red)
                        }
                        if (st.total > 0) {
                            Box(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(99.dp)).background(Soft)) {
                                Box(Modifier.fillMaxHeight().fillMaxWidth((st.used.toFloat() / st.total).coerceIn(0.01f, 1f)).clip(RoundedCornerShape(99.dp)).background(BlueBrush))
                            }
                            Text(trf("Занято {0} из {1} · хранитель {2}", bytesText(st.used), bytesText(st.total), bytesText(st.vaultBytes)), style = txt(12, 700, Ink2))
                        }
                        Text(trf("Папка /{0} · последняя синхронизация: {1}", KeeperSync.FOLDER, agoText(st.lastAt)), style = txt(12, 700, Ink2))
                    }
                }
                ErrorText(st.lastError ?: err)
                if (st.removedByOthers > 0) Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color(0xFFFFF3D6)).padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(trf("На другом устройстве удалено документов: {0}. Здесь они тоже удалены.", st.removedByOthers), style = txt(13, 700, Navy), modifier = Modifier.weight(1f))
                    GhostButton(tr("Понятно"), { app.keeperSync.clearRemovedNotice() })
                }
                if (st.needsCloudPassword) {
                    var oldPw by remember { mutableStateOf("") }
                    var newPw by remember { mutableStateOf("") }
                    fun adopt() {
                        if (oldPw.isEmpty() || newPw.length < 8) { err = tr("Введите текущий пароль этого телефона и новый пароль (не короче 8 символов)"); return }
                        busy = true; err = null
                        scope.launch {
                            err = app.keeperSync.adoptCloudPassword(oldPw, newPw) ?: app.keeperSync.syncNow(manual = true)
                            if (err == null) { oldPw = ""; newPw = "" }
                            busy = false
                        }
                    }
                    WhiteCard {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            val names = st.passwordDevices.joinToString(", ") { trf("«{0}»", it) }
                            Text(if (st.passwordDevices.size > 1) trf("На телефонах {0} другой пароль", names) else trf("На телефоне {0} другой пароль", names), style = head(16))
                            Text(if (st.passwordDevices.size > 1) tr("Введите его здесь или смените пароль на тех телефонах.") else tr("Введите его здесь или смените пароль на том телефоне."), style = txt(13, 700, Ink2))
                            KField(tr("Текущий пароль этого телефона"), oldPw, { oldPw = it }, Modifier.fillMaxWidth(), password = true)
                            KField(tr("Пароль того телефона"), newPw, { newPw = it }, Modifier.fillMaxWidth(), password = true, imeAction = ImeAction.Done, onDone = { adopt() })
                            BigButton(tr("Применить"), { adopt() }, Modifier.fillMaxWidth(), enabled = !busy)
                        }
                    }
                }
                Banner(tr("В облаке лежит только зашифрованная копия. Ключ — ваш пароль хранителя, он не покидает телефон."))

                WhiteCard {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                        ToggleRow(tr("Сразу после изменений"), st.autoOnChange) { app.keeperSync.setOptions(autoOnChange = it) }
                        Divider()
                        Column(Modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(tr("Проверять обновления"), style = txt(14, 700))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(15 to tr("15 мин"), 60 to tr("1 час"), 0 to tr("вручную")).forEach { (m, t) ->
                                    val on = st.intervalMin == m
                                    Text(t, style = txt(13, 800, if (on) Color.White else Navy), modifier = Modifier.clip(RoundedCornerShape(12.dp))
                                        .background(if (on) Blue else Soft).clickable { app.keeperSync.setOptions(intervalMin = m) }.padding(horizontal = 12.dp, vertical = 8.dp))
                                }
                            }
                        }
                        Divider()
                        ToggleRow(tr("Только по Wi-Fi"), st.wifiOnly) { app.keeperSync.setOptions(wifiOnly = it) }
                    }
                }
                Text(tr("Синхронизация идёт, пока приложение открыто."), style = txt(12, 600, Ink2))

                // копии под прежним паролем (например, старая копия до смены пароля) пропускаются, синхронизация идёт дальше
                app.keeperSync.skippedDevices().takeIf { it.isNotEmpty() }?.let { names ->
                    Text(trf("Копия не открывается текущим паролем и пропущена: {0}", names.joinToString(", ")), style = txt(12, 700, Color(0xFF8A4300)))
                }
                if (st.devices.isNotEmpty()) {
                    Text(tr("УСТРОЙСТВА"), style = txt(11, 800, Ink2))
                    WhiteCard {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                            st.devices.forEachIndexed { i, d ->
                                Row(Modifier.fillMaxWidth().then(if (d.self) Modifier.clickable { rename = true } else Modifier).padding(vertical = 11.dp),
                                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Box(Modifier.size(10.dp).clip(RoundedCornerShape(99.dp)).background(if (System.currentTimeMillis() - d.at < 24 * 3600_000L) Green else Line2))
                                    Column(Modifier.weight(1f)) {
                                        Text(d.name + if (d.self) tr(" · это устройство") else "", style = txt(14, 800), maxLines = 1)
                                        Text("${agoText(d.at)} · ${plural(d.docs.toLong(), tr("документ"), tr("документа"), tr("документов"))}", style = txt(12, 700, Ink2))
                                        // телефон на версии до 1.3 не видит копий 1.3+: его правки приходят сюда, а наши — к нему после обновления
                                        if (!d.self && d.fmt < KeeperSync.FORMAT) Text(trf("Телефон {0} на старой версии — изменения дойдут после обновления", d.name),
                                            style = txt(12, 700, Color(0xFF8A4300)))
                                    }
                                    if (d.self) Icon(Ic.edit, tr("Переименовать"), tint = Blue2, modifier = Modifier.size(16.dp))
                                }
                                if (i < st.devices.lastIndex) Divider()
                            }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    GhostButton(tr("Выйти"), { logout = true }, Modifier.weight(1f), color = Red, borderColor = Color(0xFFF2C9C9))
                    if (st.busy || busy) Box(Modifier.weight(2f).height(56.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Blue) }
                    else BigButton(tr("Синхронизировать"), { scope.launch { err = app.keeperSync.syncNow(manual = true) } }, Modifier.weight(2f), icon = Ic.sync)
                }
            }
        }
    }
    if (logout) ConfirmDialog(tr("Отключить MEGA?"), tr("Документы на телефоне останутся. Копия в MEGA тоже останется — удалить её можно в самой MEGA."), tr("Отключить"), { logout = false }) {
        logout = false; scope.launch { runCatching { app.keeperSync.disconnect() }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; err = trf("Ошибка: {0}", it.javaClass.simpleName) } }
    }
    if (rename) NameDialog(tr("Имя устройства"), app.keeperSync.deviceName, tr("Сохранить"), { rename = false }) { n ->
        rename = false; app.keeperSync.deviceName = n; scope.launch { app.keeperSync.syncNow(manual = true) }
    }
}

@Composable
fun Banner(text: String) = Row(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Tint).padding(12.dp),
    horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Icon(Ic.shield, null, tint = Blue, modifier = Modifier.size(22.dp))
    Text(text, style = txt(13, 700, Navy))
}

@Composable
fun Divider() = Box(Modifier.fillMaxWidth().height(1.dp).background(Line.copy(alpha = .6f)))

@Composable
fun ToggleRow(text: String, on: Boolean, sub: String? = null, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .toggleable(value = on, role = androidx.compose.ui.semantics.Role.Switch, onValueChange = onChange).padding(vertical = 12.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
) {
    Column(Modifier.weight(1f)) {
        Text(text, style = txt(14, 700))
        if (sub != null) Text(sub, style = txt(12, 600, Ink2))
    }
    Box(Modifier.size(46.dp, 28.dp).clip(RoundedCornerShape(99.dp)).background(if (on) Blue else Line2).padding(3.dp),
        contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart) {
        Box(Modifier.size(22.dp).clip(RoundedCornerShape(99.dp)).background(Color.White))
    }
}
