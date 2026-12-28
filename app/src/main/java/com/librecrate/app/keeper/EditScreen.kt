package com.librecrate.app.keeper

import android.graphics.Bitmap
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.librecrate.app.LibreCrateApplication
import kotlinx.coroutines.launch
import java.io.File

/** Поля с номерами и кодами: клавиатура без запоминания. */
private val SECRET_FIELDS = setOf("number", "vin", "plate", "owner_lat")

/** Страница, ещё не сохранённая в хранилище: зашифруется при «Сохранить». */
private class Pending(val file: File, val mime: String, var label: String, val preview: Bitmap?)


@Composable
fun EditScreen(nav: Navigator, cardId: String?, catIdArg: String?, startWith: String?) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext as LibreCrateApplication
    val scope = rememberCoroutineScope()
    val snap by app.keeperStore.snapshot.collectAsState(initial = null)
    val s = snap ?: run { Screen {}; return }
    val card = cardId?.let { id -> s.cards.firstOrNull { it.id == id } }
    // карточку удалили (например, на другом устройстве) — уходим, а не показываем пустой экран
    if (cardId != null && card == null) { LaunchedEffect(Unit) { if (nav.top is Route.Edit) { Toast.makeText(ctx, tr("Документ удалён"), Toast.LENGTH_SHORT).show(); nav.back() } }; Screen {}; return }

    // черновик, сохранённый при автоблокировке (поля и новые страницы были зашифрованы ключом хранилища)
    val draft = remember { if (startWith == "draft") Draft.take(app) else null }

    var catId by remember { mutableStateOf(draft?.catId ?: card?.categoryId ?: catIdArg ?: s.categories.firstOrNull()?.second?.id) }
    val def = s.def(catId) ?: BASE_CATEGORIES.last()
    val cfg = s.cfg(catId)
    // в форме: даты дд.мм.гггг, срок карты мм/гг (хранится последним днём месяца)
    // исходные поля: документ формы или документ черновика — в том виде, в каком он сейчас в хранилище
    // (с правками, пришедшими с другого телефона, пока висел черновик)
    val initialFields = remember {
        val base = card ?: draft?.cardId?.let { id -> s.cards.firstOrNull { it.id == id } }
        val f0 = base?.fields ?: emptyMap()
        val monthKeys = (base?.categoryId?.let { knownCategory(it) }?.fieldsFor(f0) ?: emptyList()).filter { it.kind == FieldKind.MONTH }.map { it.key }.toSet()
        f0.mapValues { (k, v) -> if (k in monthKeys) dateToMonth(v) else if (Regex("\\d{4}-\\d{2}-\\d{2}").matches(v.trim())) inputDate(v) else v }
    }
    // черновик хранит только изменённые человеком поля — накладываются на текущие (прежний формат — все поля формы)
    val fields = remember { mutableStateOf(draft?.let { d -> if (d.delta) initialFields + d.fields else d.fields } ?: initialFields) }
    var remind by remember { mutableStateOf(draft?.remind ?: card?.remindDays ?: -1) }
    // по умолчанию — напоминание категории (из «Полей категории» или её описания)
    val effRemind = if (remind < 0) catRemind(def, cfg) else remind
    var addField by remember { mutableStateOf(false) }
    // документ, уже созданный этой формой (повтор после сбоя) или черновиком — сохранение дописывает его
    var savedId by remember { mutableStateOf(draft?.cardId) }
    var showPages by remember { mutableStateOf(!def.records || card?.pages?.isNotEmpty() == true || startWith == "camera") }
    val vac = remember { mutableStateListOf<Vaccination>().apply {
        addAll(parseVaccinations(fields.value["vac"]))
        if (startWith == "vac") add(Vaccination("", "", ""))
    } }
    // «Банк и карты»: новый документ — карта; старые без вида — счёт
    val isBankCard = def.variants != null && (fields.value["type"] ?: if (card == null) "card" else "") == "card"
    val formValues = if (def.variants != null) fields.value + ("type" to if (isBankCard) "card" else "") else fields.value
    val formFields = documentFields(def, cfg, formValues, forForm = true)
    val pending = remember { mutableStateListOf<Pending>() }
    val removed = remember { mutableStateListOf<String>().apply { draft?.removed?.let { addAll(it) } } }
    val initialLabels = remember { card?.pages?.associate { it.doc.id to it.label } ?: emptyMap() }
    val labels = remember { mutableStateOf(draft?.labels ?: initialLabels) }
    var cropping by remember { mutableStateOf<Bitmap?>(null) }
    var camera by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var pageMenu by remember { mutableStateOf<Any?>(null) }
    var confirmLeave by remember { mutableStateOf(false) }

    LaunchedEffect(draft) {
        draft?.pages?.forEach { pd ->
            val f = File(Media.tmpDir(ctx), "draft-${java.util.UUID.randomUUID()}" + if (pd.mime == "application/pdf") ".pdf" else ".jpg")
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { f.writeBytes(pd.bytes) }
            val prev = if (pd.mime == "application/pdf") Media.renderPdf(ctx, pd.bytes, 400, 1).firstOrNull() else Media.decode(pd.bytes, 480)
            pd.bytes.fill(0)
            pending.add(Pending(f, pd.mime, pd.label, prev))
        }
    }

    val pageNo = { (card?.pages?.count { it.doc.id !in removed } ?: 0) + pending.size + 1 }
    fun defaultLabel() = if (def.id == "k-pass" || def.id == "k-id") (if (pageNo() == 1) tr("Разворот") else trf("Стр. {0}", pageNo())) else trf("Стр. {0}", pageNo())

    val dirty = pending.isNotEmpty() || removed.isNotEmpty() || fields.value != initialFields || vac.toList() != parseVaccinations(initialFields["vac"]) || labels.value != initialLabels ||
        catId != (card?.categoryId ?: catIdArg ?: catId) || remind >= 0 || draft != null

    // при блокировке с несохранёнными изменениями — зашифрованный черновик (пока ключ ещё в памяти)
    val saveDraft = remember { mutableStateOf<() -> Unit>({}) }
    saveDraft.value = {
        // прививки — в поля черновика (форма восстановит их из "vac")
        val vacChanged = def.layout == "pet" && vac.toList() != parseVaccinations(initialFields["vac"])
        val draftFields = if (vacChanged) fields.value + ("vac" to vaccinationsJson(vac)) else fields.value
        // только изменённые поля (удалённые — пустыми): при восстановлении не затрут правку с другого телефона
        val delta = draftFields.filter { (k, v) -> v != (initialFields[k] ?: "") } + (initialFields.keys - draftFields.keys).associateWith { "" }
        if (dirty && !busy) Draft.save(app, Draft.Data(card?.id ?: savedId, catId, delta, remind, labels.value, removed.toList(),
            pending.mapNotNull { p -> runCatching { Draft.PageData(p.mime, p.label, p.file.readBytes()) }.getOrNull() }))
    }
    DisposableEffect(Unit) {
        val hook: () -> Unit = { saveDraft.value() }
        app.beforeLock.add(hook)
        onDispose { app.beforeLock.remove(hook); pending.forEach { Media.wipeFile(it.file) }; app.externalActivityOpen = false }
    }

    var cameraAsk by remember { mutableStateOf(false) }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) camera = true else {
            // отказ запоминаем: камеру больше не запрашиваем сами, только по явному «Разрешить»
            ctx.getSharedPreferences("keeper", android.content.Context.MODE_PRIVATE).edit().putBoolean("cameraDenied", true).apply()
            Toast.makeText(ctx, tr("Без доступа к камере можно добавить фото или PDF из файлов"), Toast.LENGTH_LONG).show()
        }
    }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        app.externalActivityOpen = false
        if (uri != null) scope.safeLaunch { cropping = Media.loadOriented(ctx, uri) ?: run { Toast.makeText(ctx, tr("Не удалось открыть фото"), Toast.LENGTH_SHORT).show(); null } }
    }
    val pdf = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        app.externalActivityOpen = false
        if (uri != null) scope.safeLaunch {
            val f = Media.copyToTemp(ctx, uri, ".pdf")
            if (f == null) { Toast.makeText(ctx, tr("Не удалось прочитать PDF"), Toast.LENGTH_SHORT).show(); return@safeLaunch }
            // PDF с паролем или повреждённый: превью не будет, но файл можно сохранить
            val prev = runCatching { Media.renderPdf(ctx, kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { f.readBytes() }, 400, 1).firstOrNull() }.getOrNull()
            if (prev == null) Toast.makeText(ctx, tr("PDF без предпросмотра (защищён паролем или повреждён) — сохранится как есть"), Toast.LENGTH_LONG).show()
            pending.add(Pending(f, "application/pdf", "PDF", prev))
        }
    }
    fun openCamera() {
        if (androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED) camera = true
        else if (ctx.getSharedPreferences("keeper", android.content.Context.MODE_PRIVATE).getBoolean("cameraDenied", false)) cameraAsk = true
        else cameraPermission.launch(android.Manifest.permission.CAMERA)
    }
    LaunchedEffect(Unit) { if (startWith == "camera") openCamera() }

    fun leave() { if (dirty) confirmLeave = true else nav.back() }

    fun save() {
        val cid = catId ?: return
        if (fields.value.values.all { it.isBlank() } && pending.isEmpty() && (card?.pages?.isEmpty() != false)) {
            Toast.makeText(ctx, tr("Заполните хотя бы одно поле или добавьте страницу"), Toast.LENGTH_SHORT).show(); return
        }
        val bad = formFields.filter { it.kind == FieldKind.DATE }.firstOrNull { f -> fields.value[f.key]?.trim()?.let { it.isNotEmpty() && parseDate(it) == null } == true }
            ?: formFields.filter { it.kind == FieldKind.MONTH }.firstOrNull { f -> fields.value[f.key]?.trim()?.let { it.isNotEmpty() && monthToDate(it) == null } == true }
        if (bad != null) { Toast.makeText(ctx, trf("Проверьте дату: «{0}»", bad.label), Toast.LENGTH_LONG).show(); return }
        val badVac = vac.firstOrNull { v -> listOf(v.done, v.next).any { it.isNotBlank() && parseDate(it) == null } }
        if (badVac != null) { Toast.makeText(ctx, trf("Проверьте дату: «{0}»", badVac.name.ifBlank { tr("Прививки и обработки") }), Toast.LENGTH_LONG).show(); return }
        busy = true
        val pages = pending.toList()
        val monthKeys = formFields.filter { it.kind == FieldKind.MONTH }.map { it.key }.toSet()
        fun stored(m: Map<String, String>): Map<String, String> {
            var r = m.mapValues { (k, v) -> if (k in monthKeys) monthToDate(v) ?: v else v }
            if (def.variants != null) r = r + ("type" to if (isBankCard) "card" else "")
            if (def.layout == "pet") {
                // прививки — списком; ближайшая следующая — в срок документа (для напоминания)
                r = r + ("vac" to vaccinationsJson(vac).let { if (it == "[]") "" else it }) +
                    ("expires" to (nearestNext(vac)?.let { "%02d.%02d.%04d".format(it.dayOfMonth, it.monthValue, it.year) } ?: ""))
            }
            return r
        }
        val out = stored(fields.value)
        // исходные значения — без подстановок вида и прививок (иначе смена «счёт → карта» не считалась бы правкой)
        val base0 = initialFields.mapValues { (k, v) -> if (k in monthKeys) monthToDate(v) ?: v else v }
        val changed = out.filter { (k, v) -> v.trim() != (base0[k] ?: card?.fields?.get(k) ?: "").trim() } +
            initialFields.keys.filter { it !in out }.associateWith { "" }
        val newLabels = labels.value
        val removedNow = removed.toList()
        // сохранение — в задаче приложения: уход со экрана или в фон не обрывает его, блокировка ждёт окончания
        app.hold()
        app.appScope.launch {
            try {
                val st = app.keeperStore
                // повтор после сбоя: документ уже создан — дописываем его, а не создаём второй
                val retry = if (card == null) savedId?.let { sid -> st.current().cards.firstOrNull { it.id == sid } } else null
                var ok = true
                val id: String? = if (card == null && retry == null) st.createCard(cid, out.filterValues { it.isNotBlank() }, effRemind)?.also { savedId = it }
                else {
                    val target = retry ?: card!!
                    target.pages.filter { it.doc.id in removedNow }.forEach { pg -> if (st.deletePage(target, pg)) removed.remove(pg.doc.id) else ok = false }
                    val fresh = st.current().cards.firstOrNull { it.id == target.id }
                    if (fresh == null) null else {
                        val labs = fresh.pages.associate { it.doc.id to (newLabels[it.doc.id] ?: it.label) }
                        if (!st.updateCard(fresh, cid, changed, effRemind, labels = labs)) ok = false
                        target.id
                    }
                }
                // ошибка базы — форма остаётся открытой со всеми правками (не закрываем молча)
                if (id == null || !ok) { busy = false; Toast.makeText(ctx, tr("Не удалось сохранить — попробуйте ещё раз"), Toast.LENGTH_LONG).show(); return@launch }
                var dup = 0; var fail = 0
                for (p in pages) {
                    val c = st.current().cards.firstOrNull { it.id == id }
                    val r = if (c == null) KeeperStore.AddResult.Failed else st.addPage(c, Uri.fromFile(p.file), p.mime, p.label)
                    when (r) {
                        is KeeperStore.AddResult.Ok -> { Media.wipeFile(p.file); pending.remove(p) }
                        KeeperStore.AddResult.ElsewhereDuplicate -> { dup++; Media.wipeFile(p.file); pending.remove(p) }
                        // не сохранилась — страница (снимок с камеры) остаётся в форме, можно сохранить ещё раз
                        KeeperStore.AddResult.Failed -> fail++
                    }
                }
                Thumbs.clear()
                busy = false
                if (dup > 0) Toast.makeText(ctx, tr("Такой файл уже есть в другом документе — пропущен"), Toast.LENGTH_LONG).show()
                if (fail > 0) {
                    Toast.makeText(ctx, trf("Не удалось добавить страниц: {0} — они остались в форме, нажмите «Сохранить» ещё раз", fail), Toast.LENGTH_LONG).show()
                    return@launch
                }
                if (nav.top is Route.Edit) { if (card == null) nav.replace(Route.CardView(id)) else nav.back() }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                // сбой (в том числе нехватка памяти): форма и несохранённые страницы остаются — можно повторить
                com.librecrate.app.util.ErrorLogger.logException(ctx, "EditScreen", "save failed", e)
                busy = false
                Toast.makeText(ctx, tr("Не удалось сохранить — попробуйте ещё раз"), Toast.LENGTH_LONG).show()
            } finally { app.release() }
        }
    }

    androidx.activity.compose.BackHandler { leave() }

    Screen {
        Column(Modifier.fillMaxSize().imePadding()) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                TopBar(if (card == null) (if (def.note) tr("Новая заметка") else tr("Новый документ")) else tr("Изменить"), { leave() })
                // категории главной + текущая (если её скрыли)
                val chipCats = s.categories + s.all.filter { it.second.id == catId && s.categories.none { c -> c.second.id == catId } }
                if (card == null || chipCats.size > 1) Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(tr("КАТЕГОРИЯ"), style = txt(11, 800, Ink2))
                    val chipState = androidx.compose.foundation.lazy.rememberLazyListState()
                    val selIdx = chipCats.indexOfFirst { it.second.id == catId }
                    // выбранная категория видна сразу (своя категория бывает в конце списка)
                    LaunchedEffect(Unit) { if (selIdx > 0) chipState.scrollToItem(selIdx) }
                    androidx.compose.foundation.lazy.LazyRow(state = chipState, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(chipCats.size) { idx -> val (d, c) = chipCats[idx]
                            val on = c.id == catId
                            Row(
                                Modifier.clip(RoundedCornerShape(14.dp)).background(if (on) Navy else Color.White)
                                    .then(if (on) Modifier else Modifier.border(1.dp, Line, RoundedCornerShape(14.dp))).clickable { catId = c.id }
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(Icons.of(d.icon), null, tint = if (on) Color.White else d.style.fg, modifier = Modifier.size(16.dp))
                                Text(d.name, style = txt(13, 800, if (on) Color.White else Navy))
                            }
                        }
                    }
                }
                // «Банк и карты»: Карта | Счёт
                if (def.variants != null) Segmented(listOf(tr("Карта"), tr("Счёт")), if (isBankCard) 0 else 1, icons = listOf(Icons.of("card"), Icons.of("bankb")), height = 48.dp) { i ->
                    val toCard = i == 0
                    if (toCard != isBankCard) {
                        val e = fields.value["expires"].orEmpty()
                        val conv = if (e.isBlank()) e else if (toCard) dateToMonth(e) else (monthToDate(e) ?: e)
                        fields.value = fields.value + ("type" to if (toCard) "card" else "") + ("expires" to conv)
                    }
                }
                if (!showPages) Row(
                    Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(14.dp)).background(Color.White.copy(alpha = .6f)).border(1.dp, Line, RoundedCornerShape(14.dp))
                        .clickable { showPages = true },
                    horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
                ) { Icon(Ic.clip, null, tint = Blue2, modifier = Modifier.size(16.dp)); Text("  " + tr("Прикрепить фото или PDF"), style = txt(13, 800, Blue2)) }
                if (showPages) run {
                    Text(if (def.note) tr("ВЛОЖЕНИЯ") else tr("СТРАНИЦЫ"), style = txt(11, 800, Ink2))
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        card?.pages?.filter { it.doc.id !in removed }?.forEach { p ->
                            PageTile(p.label.let { labels.value[p.doc.id] ?: it }, null, p.doc.id, def, p.isPdf) { pageMenu = p }
                        }
                        pending.forEach { p -> PageTile(p.label, p.preview, null, def, p.mime == "application/pdf") { pageMenu = p } }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AddSource(Ic.camera, tr("Камера"), Modifier.weight(1f), primary = true) { openCamera() }
                        AddSource(Ic.gallery, tr("Фото"), Modifier.weight(1f)) {
                            app.externalActivityOpen = true; gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        }
                        AddSource(Ic.pdf, "PDF", Modifier.weight(1f)) { app.externalActivityOpen = true; pdf.launch(arrayOf("application/pdf")) }
                    }
                }
                WhiteCard {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        val rows = mutableListOf<List<FieldDef>>()
                        formFields.filter { it.kind != FieldKind.LIST }.forEach { f -> if (!f.wide && f.kind != FieldKind.MULTILINE && rows.lastOrNull()?.let { it.size == 1 && !it[0].wide && it[0].kind != FieldKind.MULTILINE } == true) rows[rows.lastIndex] = rows.last() + f else rows.add(listOf(f)) }
                        rows.forEach { row ->
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                row.forEach { f ->
                                    val v = fields.value[f.key] ?: ""
                                    KField(f.label, v,
                                        { nv -> fields.value = fields.value + (f.key to nv) },
                                        mask = when (f.kind) { FieldKind.DATE -> ::dateMask; FieldKind.MONTH -> ::monthMask; else -> null },
                                        modifier = Modifier.weight(1f),
                                        password = f.kind == FieldKind.SECRET && f.key != "s.phrase" && f.key != "s.codes",
                                        keyboard = when {
                                            f.kind == FieldKind.DATE || f.kind == FieldKind.MONTH || f.kind == FieldKind.NUMBER || f.digits -> KeyboardType.Number
                                            else -> KeyboardType.Text
                                        },
                                        multiline = f.kind == FieldKind.MULTILINE || f.key == "s.phrase" || f.key == "s.codes",
                                        placeholder = when (f.kind) { FieldKind.DATE -> tr("дд.мм.гггг"); FieldKind.MONTH -> tr("мм/гг"); else -> "" },
                                        secret = f.kind == FieldKind.NUMBER || f.kind == FieldKind.SECRET || f.private || f.key in SECRET_FIELDS,
                                        trailing = if (f.custom && !f.key.removePrefix("s.").let { k -> cfg?.custom?.any { it.descKey == k } == true }) { {
                                            // своё поле только этого документа — убрать
                                            Box(Modifier.size(40.dp).clickable(onClickLabel = tr("Удалить поле")) {
                                                val id = f.key.removePrefix("s.")
                                                fields.value = fields.value - f.key - "~$id"
                                            }, contentAlignment = Alignment.Center) { Icon(Ic.close, tr("Удалить поле"), tint = Ink2, modifier = Modifier.size(16.dp)) }
                                        } } else null)
                                }
                            }
                        }
                    }
                }
                if (def.layout == "pet") VaccinationEditor(vac)
                if (!def.note) Row(
                    Modifier.fillMaxWidth().height(50.dp).clip(RoundedCornerShape(16.dp)).background(Color.White.copy(alpha = .6f))
                        .border(2.dp, Line2, RoundedCornerShape(16.dp)).clickable { addField = true },
                    horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Ic.plus, null, tint = Blue2, modifier = Modifier.size(18.dp))
                    Text(" " + tr("Добавить поле"), style = txt(14, 800, Blue2))
                }
                if (formFields.any { it.key == "expires" } || def.layout == "pet") WhiteCard {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(if (def.layout == "trip") tr("Напомнить до поездки") else if (def.layout == "pet") tr("Напомнить до прививки") else tr("Предупреждать в приложении до окончания"), style = txt(14, 800))
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            (REMIND_OPTIONS + effRemind).distinct().sorted().forEach { d ->
                                val on = effRemind == d
                                Text(if (d == 0) tr("Нет") else trf("{0} дн.", d), style = txt(13, 800, if (on) Color.White else Navy), modifier = Modifier.clip(RoundedCornerShape(12.dp))
                                    .background(if (on) Blue else Soft).clickable { remind = d }.padding(horizontal = 12.dp, vertical = 8.dp))
                            }
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(20.dp, 8.dp, 20.dp, 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GhostButton(tr("Отмена"), { leave() }, Modifier.weight(1f))
                if (busy) Box(Modifier.weight(2f).height(56.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Blue) }
                else BigButton(tr("Сохранить"), { save() }, Modifier.weight(2f), icon = Ic.check)
            }
        }
        if (camera) CameraCapture(onCaptured = { b -> camera = false; cropping = b }, onCancel = { camera = false })
        cropping?.let { b ->
            CropEditor(b, onCancel = { cropping = null }) { result ->
                cropping = null
                scope.safeLaunch {
                    val f = Media.toTempJpeg(ctx, result)
                    pending.add(Pending(f, "image/jpeg", defaultLabel(), Bitmap.createScaledBitmap(result, 240, (240f * result.height / result.width).toInt().coerceAtLeast(1), true)))
                }
            }
        }
    }

    when (val m = pageMenu) {
        is Page -> PageDialog(labels.value[m.doc.id] ?: m.label, { pageMenu = null }, { n -> labels.value = labels.value + (m.doc.id to n); pageMenu = null }) { removed.add(m.doc.id); pageMenu = null }
        is Pending -> PageDialog(m.label, { pageMenu = null }, { n -> m.label = n; val i = pending.indexOf(m); if (i >= 0) { pending.removeAt(i); pending.add(i, m) }; pageMenu = null }) {
            pending.remove(m); Media.wipeFile(m.file); pageMenu = null
        }
    }
    if (cameraAsk) androidx.compose.material3.AlertDialog(
        onDismissRequest = { cameraAsk = false }, containerColor = Color.White,
        title = { Text(tr("Нет доступа к камере"), style = head(18)) },
        text = { Text(tr("Можно разрешить камеру или выбрать фото из галереи."), style = txt(14, 600, Ink2)) },
        confirmButton = { androidx.compose.material3.TextButton(onClick = {
            cameraAsk = false
            val act = ctx as? android.app.Activity
            if (act != null && !androidx.core.app.ActivityCompat.shouldShowRequestPermissionRationale(act, android.Manifest.permission.CAMERA)) {
                // система больше не показывает запрос — открыть настройки приложения
                runCatching { ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", ctx.packageName, null))) }
            } else cameraPermission.launch(android.Manifest.permission.CAMERA)
        }) { Text(tr("Разрешить"), style = txt(15, 800, Blue2)) } },
        dismissButton = { androidx.compose.material3.TextButton(onClick = {
            cameraAsk = false; app.externalActivityOpen = true; gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }) { Text(tr("Фото из галереи"), style = txt(15, 800, Blue2)) } },
    )
    if (addField) AddFieldSheet(allowDocOnly = true, onDismiss = { addField = false }) { name, kind, whole ->
        addField = false
        val cf = CustomField(CustomField.newId(), name, kind)
        val cid = catId
        if (whole && cid != null) scope.safeLaunch { if (!app.keeperStore.saveCatConfig(cid, mapOf(cf.descKey to cf.descriptor()))) saveFailed() }
        else fields.value = fields.value + ("~" + cf.descKey to cf.descriptor()) + (cf.valueKey to "")
    }
    if (confirmLeave) ConfirmDialog(tr("Выйти без сохранения?"), tr("Изменения и новые страницы не сохранятся."), tr("Выйти"), { confirmLeave = false }) { confirmLeave = false; Draft.discard(ctx); nav.back() }
}

@Composable
private fun PageTile(label: String, preview: Bitmap?, docId: String?, def: CategoryDef, isPdf: Boolean, onClick: () -> Unit) =
    Column(Modifier.width(86.dp).clickable(onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (preview != null) Image(preview.asImageBitmap(), null, Modifier.size(86.dp, 110.dp).clip(RoundedCornerShape(12.dp)), contentScale = ContentScale.Crop)
        else PageThumb(docId, def.style, if (isPdf) "note" else def.icon, Modifier.size(86.dp, 110.dp), 12.dp)
        Text(label, style = txt(12, 800, Blue2), maxLines = 1)
    }

@Composable
private fun AddSource(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, modifier: Modifier, primary: Boolean = false, onClick: () -> Unit) =
    Column(
        modifier.height(76.dp).clip(RoundedCornerShape(16.dp)).then(if (primary) Modifier.background(BlueBrush) else Modifier.background(Color.White).border(1.dp, Line, RoundedCornerShape(16.dp)))
            .clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, null, tint = if (primary) Color.White else Blue2, modifier = Modifier.size(24.dp))
        Text(text, style = txt(13, 800, if (primary) Color.White else Navy))
    }

@Composable
private fun PageDialog(label: String, onDismiss: () -> Unit, onRename: (String) -> Unit, onDelete: () -> Unit) {
    var v by remember { mutableStateOf(label) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss, containerColor = Color.White,
        title = { Text(tr("Страница"), style = head(18)) },
        text = { KField(tr("Подпись"), v, { v = it.take(30) }, Modifier.fillMaxWidth()) },
        confirmButton = { androidx.compose.material3.TextButton(onClick = { if (v.isNotBlank()) onRename(v.trim()) }) { Text(tr("Готово"), style = txt(15, 800, Blue2)) } },
        dismissButton = { androidx.compose.material3.TextButton(onClick = onDelete) { Text(tr("Удалить страницу"), style = txt(15, 800, Red)) } },
    )
}

/** Поворот и обрезка рамкой с четырьмя углами. */
@Composable
private fun CropEditor(src: Bitmap, onCancel: () -> Unit, onDone: (Bitmap) -> Unit) {
    var bmp by remember { mutableStateOf(src) }
    var l by remember { mutableStateOf(0.03f) }; var t by remember { mutableStateOf(0.03f) }
    var r by remember { mutableStateOf(0.97f) }; var b by remember { mutableStateOf(0.97f) }
    androidx.activity.compose.BackHandler { onCancel() }
    Column(Modifier.fillMaxSize().background(Color(0xFF0A1330)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SquareButton(Ic.close, tr("Отмена"), onCancel, tint = Color.White, bg = Color(0x22FFFFFF), border = Color(0x33FFFFFF))
            Text(tr("Обрезать края"), style = head(18, Color.White), modifier = Modifier.weight(1f))
            SquareButton(Ic.rotate, tr("Повернуть"), { bmp = Media.rotate(bmp, 90); l = 0.03f; t = 0.03f; r = 0.97f; b = 0.97f }, tint = Color.White, bg = Color(0x22FFFFFF), border = Color(0x33FFFFFF))
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val ratio = bmp.width.toFloat() / bmp.height
            val boxRatio = constraints.maxWidth.toFloat() / constraints.maxHeight
            Box(if (ratio > boxRatio) Modifier.fillMaxWidth().aspectRatio(ratio) else Modifier.fillMaxSize().aspectRatio(ratio, matchHeightConstraintsFirst = true)) {
                Image(bmp.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
                val handle = with(LocalDensity.current) { 28.dp.toPx() }
                Canvas(Modifier.fillMaxSize().pointerInput(bmp) {
                    var corner = -1
                    detectDragGestures(
                        onDragStart = { p ->
                            val pts = listOf(Offset(l, t), Offset(r, t), Offset(l, b), Offset(r, b)).map { Offset(it.x * size.width, it.y * size.height) }
                            corner = pts.indexOfFirst { (it - p).getDistance() < handle * 1.6f }
                        },
                        onDrag = { ch, d ->
                            ch.consume()
                            val dx = d.x / size.width; val dy = d.y / size.height; val min = 0.12f
                            when (corner) {
                                0 -> { l = (l + dx).coerceIn(0f, r - min); t = (t + dy).coerceIn(0f, b - min) }
                                1 -> { r = (r + dx).coerceIn(l + min, 1f); t = (t + dy).coerceIn(0f, b - min) }
                                2 -> { l = (l + dx).coerceIn(0f, r - min); b = (b + dy).coerceIn(t + min, 1f) }
                                3 -> { r = (r + dx).coerceIn(l + min, 1f); b = (b + dy).coerceIn(t + min, 1f) }
                                else -> {
                                    val w = r - l; val h = b - t
                                    l = (l + dx).coerceIn(0f, 1f - w); t = (t + dy).coerceIn(0f, 1f - h); r = l + w; b = t + h
                                }
                            }
                        },
                    )
                }) {
                    val x0 = l * size.width; val y0 = t * size.height; val x1 = r * size.width; val y1 = b * size.height
                    val shade = Color(0x99000000)
                    drawRect(shade, Offset.Zero, Size(size.width, y0))
                    drawRect(shade, Offset(0f, y1), Size(size.width, size.height - y1))
                    drawRect(shade, Offset(0f, y0), Size(x0, y1 - y0))
                    drawRect(shade, Offset(x1, y0), Size(size.width - x1, y1 - y0))
                    drawRect(Color.White, Offset(x0, y0), Size(x1 - x0, y1 - y0), style = Stroke(2.dp.toPx()))
                    listOf(Offset(x0, y0), Offset(x1, y0), Offset(x0, y1), Offset(x1, y1)).forEach {
                        drawCircle(Color(0xFF3D7BFF), 11.dp.toPx(), it); drawCircle(Color.White, 11.dp.toPx(), it, style = Stroke(3.dp.toPx()))
                    }
                }
            }
        }
        Text(tr("Перетащите углы к краям документа"), style = txt(13, 700, Color(0xFFB9C8EA)), modifier = Modifier.align(Alignment.CenterHorizontally))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            GhostButton(tr("Без обрезки"), { onDone(bmp) }, Modifier.weight(1f), color = Color.White, borderColor = Color(0x55FFFFFF), bg = Color(0x22FFFFFF))
            BigButton(tr("Готово"), { onDone(Media.crop(bmp, l, t, r, b)) }, Modifier.weight(1f), icon = Ic.crop)
        }
    }
}

/** Прививки и обработки: название, когда сделана, следующая. */
@Composable
private fun VaccinationEditor(list: androidx.compose.runtime.snapshots.SnapshotStateList<Vaccination>) = WhiteCard {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(tr("ПРИВИВКИ И ОБРАБОТКИ"), style = txt(11, 800, Ink2))
        list.forEachIndexed { i, v -> androidx.compose.runtime.key(i, list.size) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    KField(tr("Название"), v.name, { if (i < list.size) list[i] = list[i].copy(name = it) }, Modifier.weight(1f))
                    Box(Modifier.size(44.dp).clickable(onClickLabel = tr("Удалить")) { if (i < list.size) list.removeAt(i) }, contentAlignment = Alignment.Center) {
                        Icon(Ic.trash, tr("Удалить"), tint = Red, modifier = Modifier.size(18.dp))
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    KField(tr("Сделана"), v.done, { if (i < list.size) list[i] = list[i].copy(done = it) }, Modifier.weight(1f), keyboard = KeyboardType.Number, mask = ::dateMask, placeholder = tr("дд.мм.гггг"))
                    KField(tr("Следующая"), v.next, { if (i < list.size) list[i] = list[i].copy(next = it) }, Modifier.weight(1f), keyboard = KeyboardType.Number, mask = ::dateMask, placeholder = tr("дд.мм.гггг"))
                }
            }
            if (i < list.lastIndex) Box(Modifier.fillMaxWidth().height(1.dp).background(Line.copy(alpha = .6f)))
        } }
        Row(Modifier.clip(RoundedCornerShape(12.dp)).clickable { list.add(Vaccination("", "", "")) }.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Ic.plus, null, tint = Blue2, modifier = Modifier.size(16.dp))
            Text(" " + tr("Добавить прививку"), style = txt(14, 800, Blue2))
        }
    }
}
