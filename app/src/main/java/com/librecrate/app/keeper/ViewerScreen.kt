package com.librecrate.app.keeper

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.librecrate.app.LibreCrateApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** Один экранный лист: картинка или страница PDF. */
private data class Sheet(val page: Page, val pdfIndex: Int, val pdfCount: Int)

/** PDF открыт на время просмотра из памяти (Android 11+) или из временного файла, который затирается при выходе. */
private class PdfHolder(val file: File?, val renderer: PdfRenderer, val pfd: ParcelFileDescriptor) {
    val mutex = Mutex()
    fun close() { runCatching { renderer.close() }; runCatching { pfd.close() }; file?.let { Media.wipeFile(it) } }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun ViewerScreen(nav: Navigator, cardId: String, startPage: Int) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext as LibreCrateApplication
    val snap by app.keeperStore.snapshot.collectAsState(initial = null)
    val card = snap?.cards?.firstOrNull { it.id == cardId }
    val pdfs = remember { mutableMapOf<String, PdfHolder>() }
    var sheets by remember { mutableStateOf<List<Sheet>?>(null) }
    var start by remember { mutableStateOf(0) }

    val scope = rememberCoroutineScope()
    DisposableEffect(Unit) { onDispose { pdfs.values.forEach { it.close() }; pdfs.clear() } }

    LaunchedEffect(card?.pages?.map { it.doc.id }) {
        val c = card ?: return@LaunchedEffect
        val list = mutableListOf<Sheet>()
        c.pages.forEachIndexed { i, p ->
            if (i == startPage) start = list.size
            if (p.isPdf) {
                val h = pdfs[p.doc.id] ?: withContext(Dispatchers.IO) {
                    val bytes = app.keeperStore.pageBytes(p) ?: return@withContext null
                    var f: File? = null
                    runCatching {
                        val (pfd, file) = Media.pdfDescriptor(ctx, bytes); f = file
                        bytes.fill(0)
                        PdfHolder(file, PdfRenderer(pfd), pfd)
                    }.getOrElse { f?.let { Media.wipeFile(it) }; null }
                }?.also { pdfs[p.doc.id] = it }
                val n = h?.renderer?.pageCount ?: 0
                if (n == 0) list.add(Sheet(p, -1, 0)) else repeat(n) { list.add(Sheet(p, it, n)) }
            } else list.add(Sheet(p, 0, 1))
        }
        sheets = list
    }

    Screen(dark = true) {
        val s = sheets
        if (card == null || s == null) {
            CircularProgressIndicator(color = Color.White, modifier = Modifier.align(Alignment.Center))
        } else if (s.isEmpty()) {
            Text(tr("Нет страниц"), style = txt(15, 700, Color.White), modifier = Modifier.align(Alignment.Center))
        } else {
            val pager = rememberPagerState(initialPage = start.coerceIn(0, s.lastIndex)) { s.size }
            var zoomed by remember { mutableStateOf(false) }
            var zoomLabel by remember { mutableFloatStateOf(1f) }
            HorizontalPager(pager, Modifier.fillMaxSize(), userScrollEnabled = !zoomed, beyondBoundsPageCount = 1, key = { "${s[it].page.doc.id}:${s[it].pdfIndex}" }) { i ->
                val sh = s[i]
                var bmp by remember { mutableStateOf<Bitmap?>(null) }
                var failed by remember { mutableStateOf(false) }
                LaunchedEffect(sh) {
                    bmp = withContext(Dispatchers.IO) {
                        if (sh.page.isPdf) pdfs[sh.page.doc.id]?.let { h -> h.mutex.withLock { renderPdfPage(h.renderer, sh.pdfIndex, 2200) } }
                        else app.keeperStore.pageBytes(sh.page)?.let { Media.decode(it, 4096) }
                    }
                    failed = bmp == null
                }
                val b = bmp
                if (b != null) Zoomable(b, active = i == pager.currentPage) { sc -> if (i == pager.currentPage) { zoomed = sc > 1.01f; zoomLabel = sc } }
                else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    if (failed) Text(tr("Не удалось открыть страницу"), style = txt(14, 700, Color.White)) else CircularProgressIndicator(color = Color.White)
                }
            }
            val cur = s[pager.currentPage.coerceIn(0, s.lastIndex)] // страницу могли удалить на другом устройстве во время просмотра
            Column(Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Color(0x990A1330)).padding(14.dp, 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SquareButton(Ic.close, tr("Закрыть"), { nav.back() }, tint = Color.White, bg = Color(0x22FFFFFF), border = Color(0x33FFFFFF))
                    Column(Modifier.weight(1f)) {
                        Text(card.title, style = txt(15, 800, Color.White), maxLines = 1)
                        Text(cur.page.label + if (cur.pdfCount > 1) trf(" · стр. {0} из {1}", cur.pdfIndex + 1, cur.pdfCount) else "", style = txt(12, 700, Color(0xFFB9C8EA)), maxLines = 1)
                    }
                    Text("${pager.currentPage + 1} / ${s.size}", style = txt(13, 800, Color.White))
                    SquareButton(Ic.share, tr("Поделиться"), { scope.launch { sharePage(ctx, app, card.title, cur.page) } }, tint = Color.White, bg = Color(0x22FFFFFF), border = Color(0x33FFFFFF))
                }
            }
            Text(if (zoomed) "×" + "%.1f".format(zoomLabel).replace('.', ',') else tr("Двумя пальцами — увеличить · двойное касание — ×2,5"),
                style = txt(12, 700, Color.White), modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp)
                    .clip(RoundedCornerShape(999.dp)).background(Color(0x990A1330)).padding(horizontal = 14.dp, vertical = 7.dp))
        }
    }
}

/** Поделиться страницей: фото — как есть, PDF — весь документ; системное окно выбора (мессенджеры, почта, соцсети). */
private suspend fun sharePage(ctx: android.content.Context, app: LibreCrateApplication, title: String, page: Page) {
    val f = withContext(Dispatchers.IO) {
        val bytes = app.keeperStore.pageBytes(page) ?: return@withContext null
        val mime = page.doc.mimeType.ifBlank { "image/jpeg" }
        val ext = when { page.isPdf -> "pdf"; mime.endsWith("png") -> "png"; mime.endsWith("webp") -> "webp"; else -> "jpg" }
        val name = "$title ${page.label}".replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_").trim('_').take(60).ifEmpty { "keeper" }
        Media.wipeShare(ctx)
        val out = File(Media.shareDir(ctx), "$name.$ext")
        runCatching { out.writeBytes(bytes); out }.getOrElse { Media.wipeFile(out); null }.also { bytes.fill(0) }?.let { it to mime }
    }
    if (f == null) { android.widget.Toast.makeText(ctx, tr("Не удалось поделиться"), android.widget.Toast.LENGTH_SHORT).show(); return }
    val uri = androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".update", f.first)
    val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType(f.second).putExtra(android.content.Intent.EXTRA_STREAM, uri)
        .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
    runCatching { ctx.startActivity(android.content.Intent.createChooser(send, tr("Поделиться")).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

private fun renderPdfPage(r: PdfRenderer, index: Int, targetW: Int): Bitmap? = runCatching {
    r.openPage(index).use { p ->
        val w = targetW; val h = (targetW.toFloat() * p.height / p.width).toInt().coerceAtMost(targetW * 3)
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
            it.eraseColor(android.graphics.Color.WHITE)
            p.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        }
    }
}.getOrNull()

/** Увеличение пальцами до ×8, перетаскивание при увеличении, двойное касание ×1 ↔ ×2,5. Пока не увеличено — листание страниц работает. */
@Composable
private fun Zoomable(b: Bitmap, active: Boolean, onScale: (Float) -> Unit) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var box by remember { mutableStateOf(IntSize.Zero) }
    LaunchedEffect(active) { if (!active) { scale = 1f; offset = Offset.Zero } }
    fun clamp(o: Offset, s: Float): Offset {
        val mx = box.width * (s - 1) / 2f; val my = box.height * (s - 1) / 2f
        return Offset(o.x.coerceIn(-mx, mx), o.y.coerceIn(-my, my))
    }
    fun set(s: Float, o: Offset) { scale = s; offset = clamp(o, s); onScale(s) }
    Box(
        Modifier.fillMaxSize().onSizeChanged { box = it }
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = { p ->
                    if (scale > 1.01f) set(1f, Offset.Zero)
                    else { val s = 2.5f; val c = Offset(box.width / 2f, box.height / 2f); set(s, (c - p) * (s - 1)) }
                })
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val e = awaitPointerEvent()
                        val fingers = e.changes.count { it.pressed }
                        if (fingers >= 2 || scale > 1.01f) {
                            val z = e.calculateZoom(); val pan = e.calculatePan(); val cen = e.calculateCentroid(useCurrent = true)
                            val ns = (scale * z).coerceIn(1f, 8f)
                            val c = Offset(box.width / 2f, box.height / 2f)
                            // точка под пальцами остаётся на месте
                            val no = if (cen == Offset.Unspecified) offset + pan else (offset + (cen - c - offset) * (1 - ns / scale)) + pan
                            set(ns, if (ns <= 1.001f) Offset.Zero else no)
                            e.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (e.changes.any { it.pressed })
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Image(b.asImageBitmap(), tr("Страница документа"), Modifier.fillMaxSize().graphicsLayer {
            scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y
        }, contentScale = ContentScale.Fit)
    }
}
