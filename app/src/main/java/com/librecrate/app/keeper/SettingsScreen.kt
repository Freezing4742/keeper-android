package com.librecrate.app.keeper

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import com.librecrate.app.BuildConfig
import com.librecrate.app.LibreCrateApplication
import com.librecrate.app.data.AppPreferencesStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsScreen(nav: Navigator) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext as LibreCrateApplication
    val scope = rememberCoroutineScope()
    val prefs = remember { ctx.getSharedPreferences("keeper", android.content.Context.MODE_PRIVATE) }
    var bio by remember { mutableStateOf(Bio.enabled(ctx)) }
    var lockDelay by remember { mutableIntStateOf(app.lockDelaySec()) }
    var shots by remember { mutableStateOf(AppPreferencesStore.isScreenshotsEnabled(ctx)) }
    var changePw by remember { mutableStateOf(false) }
    var exportPw by remember { mutableStateOf<android.net.Uri?>(null) }

    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        app.externalActivityOpen = false
        if (uri != null) exportPw = uri
    }

    Screen {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            TopBar(tr("Настройки"), { nav.back() })
            Text(tr("ОФОРМЛЕНИЕ"), style = txt(11, 800, Ink2))
            WhiteCard {
                Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 14.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                    PALETTES.forEach { p ->
                        val on = Theme.current.value.id == p.id
                        Column(Modifier.clip(RoundedCornerShape(14.dp)).clickable(onClickLabel = trf("Оттенок {0}", p.name)) { Theme.set(ctx, p) }.padding(4.dp),
                            horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            androidx.compose.foundation.layout.Box(
                                Modifier.size(44.dp).then(if (on) Modifier.border(3.dp, Ink, androidx.compose.foundation.shape.CircleShape).padding(5.dp) else Modifier)
                                    .clip(androidx.compose.foundation.shape.CircleShape).background(paletteBrush(p)),
                                contentAlignment = androidx.compose.ui.Alignment.Center,
                            ) { if (on) androidx.compose.material3.Icon(Ic.check, null, tint = Color.White, modifier = Modifier.size(18.dp)) }
                            Text(p.name, style = txt(11, if (on) 800 else 700, if (on) Ink else Ink2), maxLines = 1)
                        }
                    }
                }
            }
            Text(tr("ВХОД"), style = txt(11, 800, Ink2))
            WhiteCard {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                    if (Bio.available(ctx)) {
                        ToggleRow(tr("Вход по отпечатку"), bio, tr("Ключ хранится в защищённом чипе телефона")) { on ->
                            if (!on) { Bio.disable(ctx); bio = false }
                            else {
                                val key = app.encryptionManager.getMasterKeyForSession()
                                val act = ctx as? FragmentActivity
                                if (key != null && act != null) Bio.enable(act, key) { e -> bio = e == null; if (e != null && e != tr("Отменено")) Toast.makeText(ctx, e, Toast.LENGTH_LONG).show() }
                            }
                        }
                        Divider()
                    }
                    Row(Modifier.fillMaxWidth().clickable { changePw = true }.padding(vertical = 14.dp)) {
                        Text(tr("Сменить пароль хранителя"), style = txt(14, 700, Blue2))
                    }
                }
            }
            Text(tr("ЗАЩИТА"), style = txt(11, 800, Ink2))
            WhiteCard {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                    Column(Modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(tr("Блокировать после выхода из приложения"), style = txt(14, 700))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(0 to tr("сразу"), 60 to tr("1 мин"), 300 to tr("5 мин")).forEach { (sec, t) ->
                                val on = lockDelay == sec
                                Text(t, style = txt(13, 800, if (on) Color.White else Navy), modifier = Modifier.clip(RoundedCornerShape(12.dp))
                                    .background(if (on) Blue else Soft).clickable { lockDelay = sec; prefs.edit().putInt("lockDelay", sec).apply() }
                                    .padding(horizontal = 12.dp, vertical = 8.dp))
                            }
                        }
                    }
                    Divider()
                    ToggleRow(tr("Разрешить снимки экрана"), shots, if (shots) tr("Включено — экран виден в скриншотах и списке приложений") else tr("Выключено — экран не попадёт в скриншоты и список приложений")) {
                        shots = it; AppPreferencesStore.setScreenshotsEnabled(ctx, it)
                        (ctx as? android.app.Activity)?.window?.let { w ->
                            if (it) w.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE) else w.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
                        }
                    }
                }
            }
            Text(tr("КОПИЯ"), style = txt(11, 800, Ink2))
            WhiteCard {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                    Row(Modifier.fillMaxWidth().clickable { nav.go(Route.Sync) }.padding(vertical = 14.dp)) {
                        Text(tr("Синхронизация MEGA"), style = txt(14, 700, Blue2))
                    }
                    Divider()
                    Row(Modifier.fillMaxWidth().clickable { app.externalActivityOpen = true; exporter.launch("hranitel-${java.time.LocalDate.now()}.lcv") }.padding(vertical = 14.dp)) {
                        Text(tr("Сохранить зашифрованную копию в файл"), style = txt(14, 700, Blue2))
                    }
                }
            }
            UpdateSettings()
            Text(trf("Хранитель {0} · на основе LibreCrate (AGPL-3.0) · шрифты Unbounded и Manrope (OFL)", BuildConfig.VERSION_NAME), style = txt(12, 600, Ink2))
        }
    }

    if (changePw) ChangePasswordDialog({ changePw = false }) { old, new ->
        scope.launch {
            // смена пароля и запись его для синхронизации — одним блоком: уход с экрана между ними не разорвёт;
            // идущая синхронизация со старым паролем не поставит отметку «выгружено» (номер пароля)
            val ok = withContext(Dispatchers.IO) {
                (app.encryptionManager.checkPassword(old) && app.encryptionManager.changePassword(old, new)).also { if (it) app.keeperSync.updateVaultPassword(new) }
            }
            if (ok) {
                if (app.keeperSync.state.value.connected) Toast.makeText(ctx, tr("Пароль изменён. На других устройствах введите новый пароль в разделе «Синхронизация»"), Toast.LENGTH_LONG).show()
                else Toast.makeText(ctx, tr("Пароль изменён"), Toast.LENGTH_SHORT).show()
                changePw = false
            } else Toast.makeText(ctx, tr("Текущий пароль неверный"), Toast.LENGTH_LONG).show()
        }
    }
    exportPw?.let { uri ->
        PasswordAskDialog(tr("Пароль для копии"), tr("Копия шифруется паролем хранителя"), { exportPw = null }) { pw ->
            exportPw = null
            scope.launch {
                val ok = withContext(Dispatchers.Default) { app.encryptionManager.checkPassword(pw) } && app.backupManager.exportBackupToUri(uri, pw)
                Toast.makeText(ctx, if (ok) tr("Копия сохранена") else tr("Не удалось сохранить копию"), Toast.LENGTH_LONG).show()
            }
        }
    }
}

@Composable
private fun ChangePasswordDialog(onDismiss: () -> Unit, onOk: (String, String) -> Unit) {
    var old by remember { mutableStateOf("") }
    var n1 by remember { mutableStateOf("") }
    var n2 by remember { mutableStateOf("") }
    var err by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = Color.White,
        title = { Text(tr("Сменить пароль"), style = head(18)) },
        text = {
            Column(Modifier.imePadding(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                KField(tr("Текущий пароль"), old, { old = it }, Modifier.fillMaxWidth(), password = true)
                KField(tr("Новый пароль"), n1, { n1 = it }, Modifier.fillMaxWidth(), password = true)
                KField(tr("Повторите новый"), n2, { n2 = it }, Modifier.fillMaxWidth(), password = true)
                ErrorText(err)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                err = when { n1.length < 8 -> tr("Не короче 8 символов"); n1 != n2 -> tr("Пароли не совпадают"); else -> null }
                if (err == null) onOk(old, n1)
            }) { Text(tr("Сменить"), style = txt(15, 800, Blue2)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Отмена"), style = txt(15, 700, Ink2)) } },
    )
}

@Composable
fun PasswordAskDialog(title: String, text: String, onDismiss: () -> Unit, onOk: (String) -> Unit) {
    var pw by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = Color.White,
        title = { Text(title, style = head(18)) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { Text(text, style = txt(13, 600, Ink2)); KField("", pw, { pw = it }, Modifier.fillMaxWidth(), password = true) } },
        confirmButton = { TextButton(onClick = { if (pw.isNotEmpty()) onOk(pw) }) { Text(tr("Готово"), style = txt(15, 800, Blue2)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Отмена"), style = txt(15, 700, Ink2)) } },
    )
}
