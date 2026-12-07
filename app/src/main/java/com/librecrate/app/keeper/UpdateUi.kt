package com.librecrate.app.keeper

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.unit.dp
import com.librecrate.app.BuildConfig
import com.librecrate.app.LibreCrateApplication
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Запуск установки: сначала разрешение «из этого источника» (один раз), затем окно установки системы. */
private fun startInstall(app: LibreCrateApplication, u: AppUpdate, f: java.io.File) {
    app.externalActivityOpen = true
    app.startActivity(if (u.needsInstallPermission()) u.permissionIntent() else u.installIntent(f))
}

/** Полоска на главном экране: есть новая версия → скачать / установить. */
@Composable
fun UpdateBanner() {
    val app = LocalContext.current.applicationContext as LibreCrateApplication
    val u = app.appUpdate
    val st by u.state.collectAsState()
    val scope = rememberCoroutineScope()
    var hidden by remember { mutableStateOf(false) }
    val a = st.available ?: return
    if (hidden || (a.code == u.dismissedCode && st.downloaded == null)) return
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Soft).border(1.dp, Line, RoundedCornerShape(16.dp))
            .padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(trf("Доступна версия {0}", a.version), style = txt(14, 800, Navy))
            val sub = when {
                st.error != null -> st.error
                st.busy && st.progress >= 0 -> trf("Скачивание {0}%", st.progress)
                st.downloaded != null -> tr("Скачано — можно установить")
                else -> null
            }
            if (sub != null) Text(sub, style = txt(12, 700, if (st.error != null) Red else Ink2))
        }
        val (label, act) = when {
            st.downloaded != null -> tr("Установить") to { startInstall(app, u, st.downloaded!!) }
            st.busy -> null to null
            else -> tr("Скачать") to { scope.launch { u.download(a) }; Unit }
        }
        if (label != null && act != null) Text(label, style = txt(13, 800, Color.White), modifier = Modifier.clip(RoundedCornerShape(12.dp))
            .background(Blue).clickable { act() }.padding(horizontal = 14.dp, vertical = 9.dp))
        Box(Modifier.size(40.dp).clickable(onClickLabel = tr("Скрыть")) { u.dismissedCode = a.code; hidden = true }, contentAlignment = Alignment.Center) {
            Icon(Ic.close, tr("Скрыть"), tint = Ink2, modifier = Modifier.size(16.dp))
        }
    }
}

/** Раздел «ОБНОВЛЕНИЯ» в настройках. */
@Composable
fun UpdateSettings() {
    val app = LocalContext.current.applicationContext as LibreCrateApplication
    val u = app.appUpdate
    val st by u.state.collectAsState()
    val scope = rememberCoroutineScope()
    var check by remember { mutableStateOf(u.check) }
    var auto by remember { mutableStateOf(u.auto) }
    var wifi by remember { mutableStateOf(u.wifiOnly) }
    Text(tr("ОБНОВЛЕНИЯ"), style = txt(11, 800, Ink2))
    WhiteCard {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
            ToggleRow(tr("Проверять обновления"), check, tr("Раз в сутки при открытии, с GitHub")) { check = it; u.check = it }
            if (check) {
                Divider()
                ToggleRow(tr("Скачивать автоматически"), auto) { auto = it; u.auto = it }
                if (auto) {
                    Divider()
                    ToggleRow(tr("Только по Wi-Fi"), wifi) { wifi = it; u.wifiOnly = it }
                }
            }
            Divider()
            Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val checked = if (st.checkedAt > 0) SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()).format(Date(st.checkedAt)) else tr("ещё не было")
                    Text(trf("Версия {0} · проверено: {1}", BuildConfig.VERSION_NAME, checked), style = txt(12, 700, Ink2))
                    val line = when {
                        st.error != null -> st.error
                        st.available != null -> trf("Доступна версия {0}", st.available!!.version)
                        st.checkedAt > 0 && !st.busy -> tr("Установлена последняя версия")
                        else -> null
                    }
                    if (line != null) Text(line, style = txt(12, 800, if (st.error != null) Red else Navy))
                }
                val dl = st.downloaded
                val (label, act) = when {
                    st.busy -> (if (st.progress >= 0) "${st.progress}%" else "…") to null
                    dl != null -> tr("Установить") to { startInstall(app, u, dl) }
                    st.available != null -> tr("Скачать") to { scope.launch { u.download(st.available!!) }; Unit }
                    else -> tr("Проверить сейчас") to { scope.launch { u.checkNow() }; Unit }
                }
                Text(label, style = txt(13, 800, if (act != null) Color.White else Navy), modifier = Modifier.clip(RoundedCornerShape(12.dp))
                    .background(if (act != null) Blue else Soft).then(if (act != null) Modifier.clickable { act() } else Modifier)
                    .padding(horizontal = 14.dp, vertical = 9.dp))
            }
        }
    }
}
