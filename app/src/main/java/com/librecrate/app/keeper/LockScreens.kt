package com.librecrate.app.keeper

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.fragment.app.FragmentActivity
import com.librecrate.app.LibreCrateApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
private fun Logo() = Box(
    Modifier.size(96.dp).shadow(18.dp, RoundedCornerShape(30.dp), spotColor = Blue).clip(RoundedCornerShape(30.dp)).background(BlueBrush),
    contentAlignment = Alignment.Center,
) { Icon(Ic.shield, null, tint = Color.White, modifier = Modifier.size(50.dp)) }

/** Поле ввода в стиле макета; для паролей — со «глазком» (показать/скрыть). */
@Composable
fun KField(
    label: String, value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier,
    password: Boolean = false, keyboard: KeyboardType = KeyboardType.Text, multiline: Boolean = false,
    placeholder: String = "", imeAction: ImeAction = ImeAction.Next, onDone: () -> Unit = {},
    /** Номера и коды: клавиатура в режиме без запоминания (как для пароля), текст виден. */
    secret: Boolean = false,
    /** Маска ввода (дата, мм/гг): (старое, новое) → отформатированное. Курсор после вставленных знаков — в конце. */
    mask: ((String, String) -> String)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    var show by remember { mutableStateOf(false) }
    // своё состояние с курсором: при быстром вводе курсор не остаётся перед вставленной маской точкой
    var tfv by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(value, androidx.compose.ui.text.TextRange(value.length))) }
    val shown = if (tfv.text == value) tfv else androidx.compose.ui.text.input.TextFieldValue(value, androidx.compose.ui.text.TextRange(value.length))
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (label.isNotEmpty()) Text(label, style = txt(12, 800, Ink2))
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Field).border(1.dp, Line, RoundedCornerShape(14.dp))
                .padding(start = 14.dp, end = if (password || trailing != null) 6.dp else 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f).padding(vertical = if (multiline) 12.dp else 0.dp).height(if (multiline) 110.dp else 48.dp), contentAlignment = if (multiline) Alignment.TopStart else Alignment.CenterStart) {
                if (value.isEmpty() && placeholder.isNotEmpty()) Text(placeholder, style = txt(15, 600, Ink2.copy(alpha = .55f)))
                val kbType = when {
                    password && (keyboard == KeyboardType.Number || keyboard == KeyboardType.NumberPassword) -> KeyboardType.NumberPassword
                    password || (secret && keyboard == KeyboardType.Text) -> KeyboardType.Password
                    else -> keyboard
                }
                BasicTextField(
                    shown, { n ->
                        val m = mask?.invoke(shown.text, n.text) ?: n.text
                        tfv = if (m == n.text) n else androidx.compose.ui.text.input.TextFieldValue(m, androidx.compose.ui.text.TextRange(m.length))
                        if (m != value) onChange(m)
                    }, singleLine = !multiline, textStyle = txt(15, 700),
                    visualTransformation = if (password && !show) PasswordVisualTransformation() else VisualTransformation.None,
                    // без автоисправления: клавиатура не должна учить ФИО и номера документов
                    keyboardOptions = KeyboardOptions(keyboardType = kbType, imeAction = if (multiline) ImeAction.Default else imeAction, autoCorrect = false),
                    keyboardActions = KeyboardActions(onDone = { onDone() }),
                    modifier = Modifier.fillMaxWidth().semantics { if (label.isNotEmpty()) contentDescription = label },
                )
            }
            if (password) Box(
                Modifier.size(48.dp).padding(4.dp).clip(RoundedCornerShape(12.dp)).background(Soft).clickable(onClickLabel = if (show) tr("Скрыть пароль") else tr("Показать пароль"), role = androidx.compose.ui.semantics.Role.Button) { show = !show },
                contentAlignment = Alignment.Center,
            ) { Icon(Ic.eye, if (show) tr("Скрыть пароль") else tr("Показать пароль"), tint = if (show) Blue else Blue2, modifier = Modifier.size(20.dp)) }
            trailing?.invoke()
        }
    }
}

@Composable
fun ErrorText(msg: String?) {
    if (msg != null) Text(msg, style = txt(13, 700, Red), modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color(0xFFFFECEC)).padding(10.dp))
}

/** Вход: отпечаток (если включён) или пароль хранилища. */
@Composable
fun LockScreen(onOpen: () -> Unit) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext as LibreCrateApplication
    val scope = rememberCoroutineScope()
    var pw by remember { mutableStateOf("") }
    var err by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val bio = remember { Bio.enabled(ctx) && Bio.available(ctx) }

    fun openWithKey(key: ByteArray) {
        busy = true
        scope.launch {
            app.encryptionManager.setSessionKey(key); key.fill(0)
            if (app.openVault()) onOpen() else { app.lockSession(); err = tr("Ключ не подошёл — войдите паролем") }
            busy = false
        }
    }
    fun bioPrompt() {
        val act = ctx as? FragmentActivity ?: return
        Bio.unlock(act, ::openWithKey) { e -> if (e != null) err = e }
    }
    fun byPassword() {
        if (pw.isEmpty() || busy) return
        busy = true; err = null
        scope.launch {
            val ok = withContext(Dispatchers.Default) { runCatching { app.encryptionManager.verifyPassword(pw) }.getOrDefault(false) }
            if (ok && app.openVault()) { pw = ""; onOpen() } else err = if (ok) tr("Не удалось открыть базу") else tr("Неверный пароль")
            busy = false
        }
    }
    LaunchedEffect(Unit) { if (bio) bioPrompt() }

    Screen {
        Column(
            Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 28.dp, vertical = 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(22.dp),
        ) {
            Spacer(Modifier.height(20.dp))
            Logo()
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(tr("Хранитель"), style = head(26))
                Text(tr("Документы зашифрованы на этом телефоне"), style = txt(14, 600, Ink2), textAlign = TextAlign.Center)
            }
            if (bio) Column(
                Modifier.padding(top = 18.dp).size(150.dp).shadow(16.dp, CircleShape, spotColor = Blue2).clip(CircleShape).background(Color.White)
                    .border(1.dp, Line, CircleShape).clickable(onClickLabel = tr("Войти по отпечатку пальца")) { bioPrompt() },
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
            ) {
                Icon(Ic.finger, null, tint = Blue, modifier = Modifier.size(64.dp))
                Text(tr("Отпечаток"), style = txt(12, 800, Blue2))
            }
            Spacer(Modifier.height(24.dp))
            KField(if (bio) tr("Или пароль хранилища") else tr("Пароль хранилища"), pw, { pw = it; err = null }, Modifier.fillMaxWidth(), password = true, imeAction = ImeAction.Done, onDone = { byPassword() })
            ErrorText(err)
            if (busy) CircularProgressIndicator(color = Blue)
            else BigButton(tr("Открыть"), { byPassword() }, Modifier.fillMaxWidth(), enabled = pw.isNotEmpty())
            Text(tr("AES-256 · ключ из пароля (Argon2id) · без пароля или отпечатка не прочитать даже с разблокированного телефона"),
                style = txt(12, 600, Ink2), textAlign = TextAlign.Center)
        }
    }
}

/** Первый запуск: новое хранилище или восстановление из MEGA. */
@Composable
fun SetupScreen(onDone: () -> Unit) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext as LibreCrateApplication
    val scope = rememberCoroutineScope()
    var restore by remember { mutableStateOf(false) }
    var pw by remember { mutableStateOf("") }
    var pw2 by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var megaPw by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var useBio by remember { mutableStateOf(Bio.available(ctx)) }
    var err by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun finish() {
        val act = ctx as? FragmentActivity
        val key = app.encryptionManager.getMasterKeyForSession()
        if (useBio && act != null && key != null) Bio.enable(act, key) { onDone() } else onDone()
    }
    fun create() {
        err = when {
            pw.length < 8 -> tr("Пароль — не короче 8 символов")
            !restore && pw != pw2 -> tr("Пароли не совпадают")
            restore && (email.isBlank() || megaPw.isEmpty()) -> tr("Введите почту и пароль MEGA")
            else -> null
        }
        if (err != null) return
        busy = true
        scope.launch {
            if (restore) {
                val e = app.keeperSync.restoreFromCloud(email, megaPw, code, pw) {
                    withContext(Dispatchers.Default) { app.encryptionManager.verifyPassword(pw) } && app.openVault()
                }
                if (e != null) { err = e; busy = false; return@launch }
            } else {
                val ok = withContext(Dispatchers.Default) { app.encryptionManager.initializeWithPassword(pw) }
                if (!ok || !app.openVault()) { err = tr("Не удалось создать хранилище"); busy = false; return@launch }
            }
            pw = ""; pw2 = ""; megaPw = ""
            busy = false
            finish()
        }
    }

    Screen {
        Column(
            Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Logo()
            Text(tr("Хранитель"), style = head(26))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(false to tr("Новое хранилище"), true to tr("Из MEGA")).forEach { (v, t) ->
                    val on = restore == v
                    Box(
                        Modifier.weight(1f).height(48.dp).clip(RoundedCornerShape(14.dp))
                            .then(if (on) Modifier.background(BlueBrush) else Modifier.background(Color.White).border(1.dp, Line, RoundedCornerShape(14.dp)))
                            .clickable { restore = v; err = null },
                        contentAlignment = Alignment.Center,
                    ) { Text(t, style = txt(14, 800, if (on) Color.White else Navy)) }
                }
            }
            WhiteCard {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (restore) {
                        Text(trf("Копия хранителя из папки /{0} в MEGA", KeeperSync.FOLDER), style = txt(13, 700, Ink2))
                        KField(tr("Почта MEGA"), email, { email = it }, Modifier.fillMaxWidth(), keyboard = KeyboardType.Email)
                        KField(tr("Пароль MEGA"), megaPw, { megaPw = it }, Modifier.fillMaxWidth(), password = true)
                        KField(tr("Код 2FA (если включён)"), code, { code = it.filter(Char::isDigit).take(6) }, Modifier.fillMaxWidth(), keyboard = KeyboardType.Number)
                        KField(tr("Пароль хранителя"), pw, { pw = it }, Modifier.fillMaxWidth(), password = true, imeAction = ImeAction.Done, onDone = { create() })
                    } else {
                        Text(tr("Пароль шифрует все документы. Восстановить его нельзя — запишите в надёжном месте."), style = txt(13, 700, Ink2))
                        KField(tr("Пароль хранителя"), pw, { pw = it }, Modifier.fillMaxWidth(), password = true)
                        PasswordStrength(pw)
                        KField(tr("Повторите пароль"), pw2, { pw2 = it }, Modifier.fillMaxWidth(), password = true, imeAction = ImeAction.Done, onDone = { create() })
                    }
                    if (Bio.available(ctx)) Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(value = useBio, role = androidx.compose.ui.semantics.Role.Checkbox) { useBio = it }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(tr("Входить по отпечатку"), style = txt(14, 700))
                        Check(useBio)
                    }
                }
            }
            ErrorText(err)
            if (busy) CircularProgressIndicator(color = Blue)
            else BigButton(if (restore) tr("Восстановить") else tr("Создать хранилище"), { create() }, Modifier.fillMaxWidth())
        }
    }
}

@Composable
fun Check(on: Boolean) = Box(
    Modifier.size(24.dp).clip(RoundedCornerShape(7.dp)).then(if (on) Modifier.background(Blue) else Modifier.border(2.dp, Line2, RoundedCornerShape(7.dp))),
    contentAlignment = Alignment.Center,
) { if (on) Icon(Ic.check, null, tint = Color.White, modifier = Modifier.size(16.dp)) }

/** Надёжность пароля: копия хранилища лежит в облаке, её можно перебирать офлайн — пароль должен быть длинным. */
fun passwordScore(p: String): Int {
    if (p.isEmpty()) return 0
    val kinds = listOf(p.any { it.isLowerCase() }, p.any { it.isUpperCase() }, p.any { it.isDigit() }, p.any { !it.isLetterOrDigit() }).count { it }
    val lenScore = when { p.length >= 16 -> 3; p.length >= 12 -> 2; p.length >= 8 -> 1; else -> 0 }
    val repeats = p.toSet().size <= p.length / 3
    return (lenScore + (if (kinds >= 3) 1 else 0) - (if (repeats) 1 else 0)).coerceIn(0, 4)
}

@Composable
fun PasswordStrength(p: String) {
    if (p.isEmpty()) return
    val sc = passwordScore(p)
    val (text, color) = when (sc) {
        0, 1 -> tr("слабый — лучше от 12 символов") to Red
        2 -> tr("средний") to Color(0xFFC45A00)
        3 -> tr("хороший") to Green
        else -> tr("надёжный") to Green
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            repeat(4) { i -> Box(Modifier.weight(1f).height(5.dp).clip(RoundedCornerShape(99.dp)).background(if (i < sc.coerceAtLeast(1)) color else Line)) }
        }
        Text(trf("Пароль: {0}", text), style = txt(12, 700, color))
    }
}
