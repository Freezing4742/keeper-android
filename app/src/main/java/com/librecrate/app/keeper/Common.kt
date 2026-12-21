package com.librecrate.app.keeper

import android.graphics.Bitmap
import kotlinx.coroutines.launch
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.draw.drawWithContent
import com.librecrate.app.LibreCrateApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Миниатюры страниц — только в памяти (на диск расшифрованное не пишем). */
object Thumbs {
    val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) { override fun sizeOf(k: String, v: Bitmap) = v.byteCount }
    /** Крупные превью страниц для экрана документа (из самой страницы, не из миниатюры — чётко). */
    val big = object : LruCache<String, Bitmap>(40 * 1024 * 1024) { override fun sizeOf(k: String, v: Bitmap) = v.byteCount }
    fun clear() { cache.evictAll(); big.evictAll() }
}

/** Превью страницы на экране документа: из самой страницы (чётко), целиком, без обрезки сверху. */
@Composable
fun PagePreview(page: Page, catStyle: CatStyle, iconKey: String, modifier: Modifier, radius: Dp = 22.dp) {
    val ctx = LocalContext.current
    val app = ctx.applicationContext as LibreCrateApplication
    val key = page.doc.id
    var bmp by remember(key) { mutableStateOf(Thumbs.big.get(key)) }
    LaunchedEffect(key) {
        if (bmp == null) {
            val bytes = app.keeperStore.pageBytes(page)
            bmp = withContext(Dispatchers.IO) {
                bytes?.let { b ->
                    try {
                        if (page.isPdf) Media.renderPdf(ctx, b, 1400, 1).firstOrNull() else Media.decode(b, 1800)
                    } finally { b.fill(0) }
                }?.also { Thumbs.big.put(key, it) }
            }
        }
    }
    Box(modifier.clip(RoundedCornerShape(radius)).background(catStyle.bg), contentAlignment = Alignment.Center) {
        val b = bmp
        if (b != null) Image(b.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        else PageThumb(key, catStyle, iconKey, Modifier.fillMaxSize(), radius)
    }
}

@Composable
fun PageThumb(docId: String?, catStyle: CatStyle, iconKey: String, modifier: Modifier, radius: Dp = 10.dp) {
    val app = LocalContext.current.applicationContext as LibreCrateApplication
    var bmp by remember(docId) { mutableStateOf(docId?.let { Thumbs.cache.get(it) }) }
    LaunchedEffect(docId) {
        if (docId != null && bmp == null) {
            bmp = withContext(Dispatchers.IO) {
                app.keeperStore.thumbnail(docId)?.let { Media.decode(it, 400) }?.also { Thumbs.cache.put(docId, it) }
            }
        }
    }
    Box(modifier.clip(RoundedCornerShape(radius)).background(catStyle.bg), contentAlignment = Alignment.Center) {
        val b = bmp
        if (b != null) Image(b.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(Icons.of(iconKey), null, tint = catStyle.fg, modifier = Modifier.size(26.dp))
    }
}

@Composable
fun ExpiryPill(card: Card) {
    val d = card.daysLeft() ?: return
    when {
        d < 0 -> Pill(tr("истёк"), Color(0xFFEEF1F6), Color(0xFF3E4C66))
        card.isExpiringSoon -> Pill(leftText(d), Color(0xFFFFF1DC), Color(0xFF8A4300))
        else -> Pill(trf("до {0}", card.expires!!.year), Color(0xFFD7F3EC), Green)
    }
}

@Composable
fun CardRow(card: Card, cat: CategoryDef, onClick: () -> Unit) {
    val dim = card.isExpired
    Row(
        Modifier.fillMaxWidth().then(
            if (dim) Modifier.clip(RoundedCornerShape(20.dp)).background(Color.White.copy(alpha = .7f)).border(1.dp, Line, RoundedCornerShape(20.dp))
            else Modifier.shadow(8.dp, RoundedCornerShape(20.dp), spotColor = Blue2.copy(alpha = .35f)).clip(RoundedCornerShape(20.dp)).background(Color.White)
        ).clickable(onClick = onClick).padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        PageThumb(card.pages.firstOrNull { !it.isPdf }?.doc?.id ?: card.pages.firstOrNull()?.doc?.id,
            if (dim) CatStyle(Color(0xFFEEF1F6), Color(0xFF4A5A74)) else cat.style, cat.icon, Modifier.size(56.dp, 72.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(card.title, style = txt(15, 800, if (dim) Ink2 else Ink), maxLines = 2, overflow = TextOverflow.Ellipsis)
            val sub = listOfNotNull(
                card.maskedNumber?.let { "№ $it" },
                if (cat.note) card.fields["text"]?.lineSequence()?.firstOrNull()?.take(60) else null,
                card.pages.size.takeIf { it > 0 }?.let { plural(it.toLong(), tr("страница"), tr("страницы"), tr("страниц")) },
            ).joinToString(" · ")
            if (sub.isNotEmpty()) Text(sub, style = txt(12, 700, Ink2), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        ExpiryPill(card)
    }
}

@Composable
fun NameDialog(title: String, initial: String, confirm: String, onDismiss: () -> Unit, onOk: (String) -> Unit) {
    var v by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = Color.White,
        title = { Text(title, style = head(18)) },
        text = { KField("", v, { v = it.take(40) }, Modifier.fillMaxWidth(), placeholder = tr("Название")) },
        confirmButton = { TextButton(onClick = { if (v.isNotBlank()) onOk(v.trim()) }) { Text(confirm, style = txt(15, 800, Blue2)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Отмена"), style = txt(15, 700, Ink2)) } },
    )
}

@Composable
fun ConfirmDialog(title: String, text: String, confirm: String, onDismiss: () -> Unit, onOk: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss, containerColor = Color.White,
    title = { Text(title, style = head(18)) }, text = { Text(text, style = txt(14, 600, Ink2)) },
    confirmButton = { TextButton(onClick = onOk) { Text(confirm, style = txt(15, 800, Red)) } },
    dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Отмена"), style = txt(15, 700, Ink2)) } },
)

@Composable
fun TopBar(title: String, onBack: () -> Unit, sub: String? = null, actions: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SquareButton(Ic.back, tr("Назад"), onBack)
        Column(Modifier.weight(1f)) {
            if (sub != null) Text(sub.uppercase(), style = txt(11, 800, Blue2))
            FitText(title, head(if (title.length > 16) 18 else 21), maxLines = 1, minSize = 15)
        }
        actions()
    }
}

/**
 * Текст, который не рвёт слова посередине («Документ/ы», «Загранпаспорт/а») и не обрезается: если слово не
 * влезает в строку или текст не помещается в maxLines — шрифт уменьшается по 1 sp до minSize.
 */
@Composable
fun FitText(text: String, style: androidx.compose.ui.text.TextStyle, modifier: Modifier = Modifier, maxLines: Int = 2, minSize: Int = 10) {
    var size by remember(text, style) { mutableStateOf(style.fontSize) }
    var ready by remember(text, style) { mutableStateOf(false) }
    Text(
        text, style = style.copy(fontSize = size), maxLines = maxLines, overflow = TextOverflow.Ellipsis,
        modifier = modifier.drawWithContent { if (ready) drawContent() },
        onTextLayout = { r ->
            val midWord = (0 until r.lineCount - 1).any { i ->
                val e = r.getLineEnd(i)
                e in 1 until text.length && !text[e - 1].isWhitespace() && text[e - 1] != '-' && text[e - 1] != '/' && !text[e].isWhitespace()
            }
            if ((midWord || r.hasVisualOverflow) && size.value > minSize) size = (size.value - 1).sp else ready = true
        },
    )
}


/**
 * Действие экрана с записью в хранилище: ошибка (в том числе нехватка памяти) не роняет приложение —
 * в журнал и короткое сообщение «Не удалось сохранить».
 */
/** Сообщение «Не удалось сохранить» (запись в хранилище вернула ошибку). */
fun saveFailed() = android.widget.Toast.makeText(com.librecrate.app.LibreCrateApplication.instance, tr("Не удалось сохранить"), android.widget.Toast.LENGTH_LONG).show()

fun kotlinx.coroutines.CoroutineScope.safeLaunch(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) = launch {
    try { block() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) {
        val app = com.librecrate.app.LibreCrateApplication.instance
        com.librecrate.app.util.ErrorLogger.logException(app, "keeper", "action failed", e)
        android.widget.Toast.makeText(app, tr("Не удалось сохранить"), android.widget.Toast.LENGTH_LONG).show()
    }
}
