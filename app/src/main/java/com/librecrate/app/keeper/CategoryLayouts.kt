package com.librecrate.app.keeper

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import java.time.LocalDate
import java.time.format.TextStyle as JTextStyle

/*
 * Экраны категорий из каталога (1.3): строки списков и особые блоки экрана документа — по макету.
 */

// ------------------------------------------------------------------ мелкие детали

@Composable
fun MiniButton(icon: ImageVector, label: String, on: Boolean = false, onClick: () -> Unit) = Box(
    Modifier.size(44.dp).padding(3.dp).clip(RoundedCornerShape(11.dp)).background(if (on) Blue else Soft)
        .clickable(onClickLabel = label, role = androidx.compose.ui.semantics.Role.Button, onClick = onClick),
    contentAlignment = Alignment.Center,
) { Icon(icon, label, tint = if (on) Color.White else Blue2, modifier = Modifier.size(16.dp)) }

@Composable
fun LetterAvatar(text: String, style: CatStyle, dim: Boolean = false, small: Boolean = false) = Box(
    Modifier.size(42.dp).clip(RoundedCornerShape(13.dp)).background(if (dim) Color(0xFFEEF1F6) else style.bg),
    contentAlignment = Alignment.Center,
) { Text(text, style = txt(if (small) 10 else 16, 800, if (dim) Color(0xFF4A5A74) else style.fg), maxLines = 1) }

@Composable
fun IconAvatar(icon: String, style: CatStyle) = Box(Modifier.size(42.dp).clip(RoundedCornerShape(13.dp)).background(style.bg), contentAlignment = Alignment.Center) {
    Icon(Icons.of(icon), null, tint = style.fg, modifier = Modifier.size(20.dp))
}

@Composable
fun LockBadge() = Box(Modifier.size(26.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFFFFE8DC)), contentAlignment = Alignment.Center) {
    Icon(Ic.secret, tr("Есть секретные поля"), tint = Color(0xFFC2410C), modifier = Modifier.size(13.dp))
}

@Composable
fun ClipBadge(n: Int) = Row(Modifier.clip(RoundedCornerShape(8.dp)).background(Soft).padding(horizontal = 6.dp, vertical = 3.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
    Icon(Ic.clip, null, tint = Blue2, modifier = Modifier.size(12.dp))
    Text("$n", style = txt(11, 800, Blue2))
}

/** Строка в белой панели (пароли, Wi‑Fi, номера, фразы). */
@Composable
fun PanelRow(avatar: @Composable () -> Unit, title: String, sub: String?, onClick: () -> Unit, trailing: @Composable () -> Unit = {}) = Row(
    Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
) {
    avatar()
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = txt(15, 800), maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (!sub.isNullOrBlank()) Text(sub, style = txt(12, 700, Ink2), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    trailing()
}

/** Карточка-строка (полисы, чеки, дипломы, питомцы, билеты, карты). */
@Composable
fun RichRow(dim: Boolean, thumb: @Composable () -> Unit, title: String, sub: String?, onClick: () -> Unit, sub2: String? = null, sub2Color: Color = Color(0xFF8A4300),
            right: @Composable () -> Unit = {}) = Row(
    Modifier.fillMaxWidth().then(
        if (dim) Modifier.clip(RoundedCornerShape(20.dp)).background(Color.White.copy(alpha = .7f)).border(1.dp, Line, RoundedCornerShape(20.dp))
        else Modifier.shadow(8.dp, RoundedCornerShape(20.dp), spotColor = Blue2.copy(alpha = .35f)).clip(RoundedCornerShape(20.dp)).background(Color.White)
    ).clickable(onClick = onClick).padding(12.dp),
    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
) {
    thumb()
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(title, style = txt(15, 800, if (dim) Ink2 else Ink), maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (!sub.isNullOrBlank()) Text(sub, style = txt(12, 700, Ink2), maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (!sub2.isNullOrBlank()) Text(sub2, style = txt(12, 800, sub2Color), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) { right() }
}

/** Миниатюра документа: первая страница или значок категории. */
@Composable
fun DocThumb(card: Card, def: CategoryDef, w: Int = 56, h: Int = 72) {
    val dim = card.isExpired && card.categoryId != "k-trip"
    PageThumb(card.pages.firstOrNull { !it.isPdf }?.doc?.id ?: card.pages.firstOrNull()?.doc?.id,
        if (dim) CatStyle(Color(0xFFEEF1F6), Color(0xFF4A5A74)) else def.style, def.icon, Modifier.size(w.dp, h.dp))
}

// ------------------------------------------------------------------ банковская карта

private val CARD_GRADS = listOf(0xFF7EA3FF to 0xFF2F5FE0, 0xFFFFB07A to 0xFFD9622B, 0xFF6FD3B8 to 0xFF0E8A74, 0xFFB9A3FF to 0xFF6A3FD6, 0xFF8FA3BF to 0xFF3E4C66)
fun cardGrad(id: String) = CARD_GRADS[Math.floorMod(id.hashCode(), CARD_GRADS.size)].let { Brush.linearGradient(listOf(Color(it.first), Color(it.second))) }

/** Платёжная система по первым цифрам. */
fun cardBrand(number: String?): String {
    val d = number.orEmpty().filter(Char::isDigit)
    return when {
        d.startsWith("220") -> "МИР"
        d.startsWith("4") -> "VISA"
        d.startsWith("5") || d.startsWith("2") -> "MC"
        d.startsWith("34") || d.startsWith("37") -> "AMEX"
        d.startsWith("62") -> "UPI"
        else -> ""
    }
}

/** «4111 •••• •••• 1234» для карты, «LV•• •••• 4412» для счёта. */
fun maskCard(n: String?): String? {
    val c = n?.replace(" ", "")?.takeIf { it.length > 4 } ?: return n?.takeIf { it.isNotBlank() }
    return if (c.all(Char::isDigit) && c.length >= 12) c.take(4) + " •••• •••• " + c.takeLast(4)
    else c.take(2) + "•• •••• " + c.takeLast(4)
}

@Composable
fun CardThumb(card: Card) = Box(Modifier.size(64.dp, 42.dp).clip(RoundedCornerShape(8.dp)).background(cardGrad(card.id)).padding(6.dp)) {
    Box(Modifier.size(12.dp, 9.dp).clip(RoundedCornerShape(2.dp)).background(Color(0xFFF5D67B)))
    Text(cardBrand(card.fields["number"]), style = txt(9, 800, Color.White), modifier = Modifier.align(Alignment.BottomEnd))
}

@Composable
fun AccountThumb() = Box(Modifier.size(64.dp, 42.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFFE3F6E0)), contentAlignment = Alignment.Center) {
    Icon(Icons.of("bankb"), null, tint = Color(0xFF2E7D32), modifier = Modifier.size(22.dp))
}

/** Нарисованная карта на экране документа, если фото нет. */
@Composable
fun BankCardVisual(card: Card) = Column(
    Modifier.fillMaxWidth().aspectRatio(1.586f).shadow(14.dp, RoundedCornerShape(22.dp), spotColor = Blue).clip(RoundedCornerShape(22.dp))
        .background(cardGrad(card.id)).padding(20.dp),
    verticalArrangement = Arrangement.SpaceBetween,
) {
    Text(card.fields["bank"].orEmpty().uppercase(), style = txt(14, 800, Color.White), maxLines = 1)
    Box(Modifier.size(40.dp, 30.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xFFF5D67B)))
    Text(maskCard(card.fields["number"]).orEmpty(), style = txt(19, 800, Color.White, FontFamily.Monospace), maxLines = 1)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(listOfNotNull(card.fields["holder"]?.uppercase(), card.fields["expires"]?.let { dateToMonth(it) }).joinToString("   "),
            style = txt(12, 700, Color.White.copy(alpha = .9f)), modifier = Modifier.weight(1f), maxLines = 1)
        Text(cardBrand(card.fields["number"]), style = txt(16, 800, Color.White))
    }
}

// ------------------------------------------------------------------ билеты

@Composable
fun DateBlock(d: LocalDate?, dim: Boolean) = Column(
    Modifier.size(52.dp, 58.dp).clip(RoundedCornerShape(14.dp)).background(if (dim) Color(0xFFEEF1F6) else Color(0xFFFFE6F1)),
    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
) {
    val fg = if (dim) Color(0xFF4A5A74) else Color(0xFFBE185D)
    Text(d?.dayOfMonth?.toString() ?: "—", style = head(18, fg))
    Text(d?.month?.getDisplayName(JTextStyle.SHORT, java.util.Locale.getDefault())?.trimEnd('.')?.lowercase() ?: "", style = txt(11, 800, fg))
}

/** Блок «RIX ✈ BER» с датой на экране билета. */
@Composable
fun TripHero(card: Card) = WhiteCard {
    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val from = card.fields["from"].orEmpty(); val to = card.fields["to"].orEmpty()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(from.ifBlank { "—" }, style = head(20), modifier = Modifier.weight(1f), maxLines = 2)
            Icon(Icons.of(tripIcon(card.fields["kind"])), null, tint = Color(0xFFBE185D), modifier = Modifier.padding(horizontal = 8.dp).size(24.dp))
            Text(to, style = head(20), modifier = Modifier.weight(1f), maxLines = 2, textAlign = androidx.compose.ui.text.style.TextAlign.End)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val d = card.expires
            val when_ = listOfNotNull(d?.let { it.dayOfWeek.getDisplayName(JTextStyle.SHORT, java.util.Locale.getDefault()) + ", " + fmtDate(it) }, card.fields["time"]?.takeIf { it.isNotBlank() })
            Text(when_.joinToString(" · "), style = txt(14, 800), modifier = Modifier.weight(1f))
            card.daysLeft()?.let { if (it >= 0) Pill(leftText(it), if (card.isExpiringSoon) Color(0xFFFFF1DC) else Color(0xFFD7F3EC), if (card.isExpiringSoon) Color(0xFF8A4300) else Green) }
        }
    }
}

// ------------------------------------------------------------------ экстренная медкарта

@Composable
fun BloodBadge(v: String?) = Box(Modifier.size(48.dp).clip(RoundedCornerShape(14.dp)).background(Color(0xFFFFE2E2)), contentAlignment = Alignment.Center) {
    Text(bloodShort(v), style = head(15, Color(0xFFC21F1F)))
}

@Composable
fun SosHero(card: Card) {
    val f = card.fields
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(Color(0xFFFFE2E2)).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Column(Modifier.size(84.dp).clip(RoundedCornerShape(18.dp)).background(Color(0xFFC21F1F)), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center) {
            Text(bloodShort(f["blood"]), style = head(26, Color.White))
            f["blood"]?.takeIf { it.isNotBlank() && bloodShort(it) != it.trim() }?.let { Text(it, style = txt(10, 800, Color.White), maxLines = 1) }
        }
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(f["owner"].orEmpty(), style = head(18))
            val age = ageYears(f["birth"])
            listOfNotNull(age?.let { plural(it, tr("год"), tr("года"), tr("лет")) }, f["birth"]?.takeIf { it.isNotBlank() }?.let { showDate(it) })
                .joinToString(" · ").takeIf { it.isNotEmpty() }?.let { Text(it, style = txt(13, 700, Ink2)) }
            f["hw"]?.takeIf { it.isNotBlank() }?.let { Text(it, style = txt(13, 700, Ink2)) }
        }
    }
    f["allergy"]?.takeIf { it.isNotBlank() }?.let { a ->
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Color(0xFFFFF4E8)).border(1.dp, Color(0xFFF2C38B), RoundedCornerShape(20.dp)).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(tr("Аллергии").uppercase(), style = txt(11, 800, Color(0xFF8A4300)))
            FlowChips(a.split(',', ';', '\n').map { it.trim() }.filter { it.isNotEmpty() })
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun FlowChips(items: List<String>) = androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    items.forEach { Text(it, style = txt(13, 800, Color(0xFF6E3A00)), modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(Color.White).padding(horizontal = 10.dp, vertical = 5.dp)) }
}

/** Контакты близким — звонок одной кнопкой. */
@Composable
fun ContactRow(text: String) {
    val ctx = LocalContext.current
    val phone = phoneIn(text)
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(text, style = txt(14, 700), modifier = Modifier.weight(1f))
        if (phone != null) Box(Modifier.size(48.dp).clip(RoundedCornerShape(14.dp)).background(Green).clickable(onClickLabel = trf("Позвонить: {0}", phone)) { dial(ctx, phone) },
            contentAlignment = Alignment.Center) { Icon(Ic.phone, trf("Позвонить: {0}", phone), tint = Color.White, modifier = Modifier.size(20.dp)) }
    }
}

fun dial(ctx: android.content.Context, phone: String) {
    runCatching { ctx.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + phone.filter { it.isDigit() || it == '+' })).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

fun openLink(ctx: android.content.Context, url: String) {
    val u = url.trim().let { if (it.startsWith("http://") || it.startsWith("https://")) it else "https://$it" }
    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

// ------------------------------------------------------------------ прививки

@Composable
fun VaccinationBlock(card: Card, onAdd: () -> Unit) = WhiteCard {
    Column(Modifier.padding(14.dp, 12.dp, 14.dp, 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(tr("Прививки и обработки").uppercase(), style = txt(11, 800, Ink2), modifier = Modifier.weight(1f))
            MiniButton(Ic.plus, tr("Добавить прививку"), onClick = onAdd)
        }
        val list = parseVaccinations(card.fields["vac"])
        if (list.isEmpty()) Text(tr("Пока нет записей"), style = txt(13, 600, Ink2), modifier = Modifier.padding(vertical = 8.dp))
        list.forEach { v ->
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFFFCEBDD)), contentAlignment = Alignment.Center) {
                    Icon(Icons.of("syringe"), null, tint = Color(0xFFA2541A), modifier = Modifier.size(16.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(v.name.ifBlank { "—" }, style = txt(14, 800))
                    Text(listOfNotNull(v.done.takeIf { it.isNotBlank() }?.let { tr("сделана") + " " + showDate(it) },
                        v.next.takeIf { it.isNotBlank() }?.let { tr("след.") + " " + showDate(it) }).joinToString(" · "), style = txt(12, 700, Ink2))
                }
                parseDate(v.next)?.let { d ->
                    val left = java.time.temporal.ChronoUnit.DAYS.between(LocalDate.now(), d)
                    val soon = card.remindDays > 0 && left in 0..card.remindDays.toLong()
                    Pill(if (left < 0) tr("просрочена") else if (soon) leftText(left) else fmtMonth(d),
                        if (left < 0) Color(0xFFFFE2E2) else if (soon) Color(0xFFFFF1DC) else Color(0xFFD7F3EC),
                        if (left < 0) Red else if (soon) Color(0xFF8A4300) else Green)
                }
            }
        }
    }
}

fun fmtMonth(d: LocalDate): String = d.month.getDisplayName(JTextStyle.FULL_STANDALONE, java.util.Locale.getDefault()).replaceFirstChar { it.uppercase() } +
    (if (d.year != LocalDate.now().year) " ${d.year}" else "")

// ------------------------------------------------------------------ секретные поля

/** Сколько секунд секрет остаётся открытым. */
const val SECRET_SHOW_SEC = 30

/**
 * Секретное поле: точки; «глаз» — показать на 30 с (отсчёт рядом), «копировать» (если можно) — в буфер с пометкой
 * «секретно» и очисткой через минуту.
 */
@Composable
fun SecretRow(label: String, value: String, copy: Boolean, mono: Boolean = false) {
    val ctx = LocalContext.current
    var left by remember { mutableStateOf(0) }
    LaunchedEffect(left > 0) { while (left > 0) { delay(1000); left-- } }
    val shown = left > 0
    val multi = value.contains('\n') || value.length > 28
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(label, style = txt(12, 800, Ink2), modifier = Modifier.weight(1f))
            if (!multi) Text(if (shown) value else "•".repeat(minOf(value.length, 10).coerceAtLeast(3)),
                style = if (shown && mono) txt(15, 800, Ink, FontFamily.Monospace) else txt(15, 800), maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1.4f, fill = false))
            if (shown) Countdown(left)
            MiniButton(if (shown) Ic.eyeOff else Ic.eye, if (shown) tr("Скрыть") else tr("Показать"), on = shown) { left = if (shown) 0 else SECRET_SHOW_SEC }
            if (copy) MiniButton(Ic.copy, copyLabel(label)) { copySecret(ctx, label, value) }
        }
        if (multi) Text(if (shown) value else value.lines().joinToString("\n") { "•".repeat(minOf(it.length, 16).coerceAtLeast(4)) },
            style = if (shown) txt(15, 700, Ink, FontFamily.Monospace) else txt(15, 800, Ink2))
    }
}

@Composable
fun Countdown(sec: Int) = Row(Modifier.clip(RoundedCornerShape(8.dp)).background(Color(0xFFFFF1DC)).padding(horizontal = 6.dp, vertical = 3.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
    Icon(Ic.clock, null, tint = Color(0xFF8A4300), modifier = Modifier.size(11.dp))
    Text("0:%02d".format(sec.coerceIn(0, 59)), style = txt(11, 800, Color(0xFF8A4300)))
}

/** Фраза восстановления: сетка слов, показ только по отпечатку, без копирования, сама скрывается через 30 с. */
@Composable
fun SeedPhrase(label: String, value: String) {
    val ctx = LocalContext.current
    var left by remember { mutableStateOf(0) }
    LaunchedEffect(left > 0) { while (left > 0) { delay(1000); left-- } }
    val shown = left > 0
    val words = value.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, style = txt(12, 800, Ink2))
            HintMark(tr("Фраза не копируется: буфер обмена могут читать другие приложения. Скрывается сама через 30 с."))
            Box(Modifier.weight(1f))
            if (shown) { Countdown(left); MiniButton(Ic.eyeOff, tr("Скрыть"), on = true) { left = 0 } }
        }
        val cols = 3
        words.chunked(cols).forEachIndexed { r, row ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEachIndexed { c, w ->
                    Row(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(Soft).padding(horizontal = 8.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text("${r * cols + c + 1}", style = txt(10, 800, Ink2))
                        Text(if (shown) w else "••••", style = txt(13, 800, if (shown) Ink else Ink2), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                repeat(cols - row.size) { Box(Modifier.weight(1f)) }
            }
        }
        if (!shown) Row(
            Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(14.dp)).background(BlueBrush).clickable {
                val act = ctx as? androidx.fragment.app.FragmentActivity
                if (act == null) left = SECRET_SHOW_SEC
                else Bio.confirm(act, tr("Показать фразу восстановления"), { left = SECRET_SHOW_SEC }) { err ->
                    if (err != null) android.widget.Toast.makeText(ctx, err, android.widget.Toast.LENGTH_SHORT).show()
                }
            },
            horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Ic.finger, null, tint = Color.White, modifier = Modifier.size(20.dp))
            Text("  " + tr("Показать по отпечатку"), style = txt(14, 800, Color.White))
        }
    }
}

// ------------------------------------------------------------------ Wi‑Fi: QR

/** Строка подключения Wi‑Fi для камеры другого телефона (формат WIFI:…;;). */
fun wifiQrText(f: Map<String, String>): String {
    fun esc(s: String) = s.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,").replace(":", "\\:").replace("\"", "\\\"")
    val pass = f["s.pass"].orEmpty()
    val sec = f["sec"].orEmpty().uppercase().let { if (pass.isEmpty()) "nopass" else if ("WEP" in it) "WEP" else "WPA" }
    val hidden = f["hidden"].orEmpty().trim().lowercase().let { it.isNotEmpty() && it !in listOf("нет", "no", "nein", "0", "-", "false") }
    return "WIFI:T:$sec;S:${esc(f["ssid"].orEmpty())};" + (if (pass.isNotEmpty()) "P:${esc(pass)};" else "") + (if (hidden) "H:true;" else "") + ";"
}

/** QR-код (zxing) — квадратами на холсте. */
@Composable
fun QrCode(text: String, modifier: Modifier) {
    val m = remember(text) {
        runCatching {
            com.google.zxing.qrcode.QRCodeWriter().encode(text, com.google.zxing.BarcodeFormat.QR_CODE, 0, 0,
                mapOf(com.google.zxing.EncodeHintType.MARGIN to 1, com.google.zxing.EncodeHintType.CHARACTER_SET to "UTF-8"))
        }.getOrNull()
    }
    Canvas(modifier.background(Color.White)) {
        val bm = m ?: return@Canvas
        val n = bm.width
        val cell = size.minDimension / n
        for (y in 0 until n) for (x in 0 until n) if (bm.get(x, y)) drawRect(Color(0xFF0F1F47), Offset(x * cell, y * cell), Size(cell + .5f, cell + .5f))
    }
}

/** QR сети на экране Wi‑Fi (в нём пароль): показывается по нажатию на 45 с и скрывается сам — как секретные поля. */
@Composable
fun WifiQrCard(card: Card) {
    var left by remember { mutableStateOf(0) }
    LaunchedEffect(left > 0) { while (left > 0) { delay(1000); left-- } }
    WhiteCard {
        if (left > 0) Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            QrCode(wifiQrText(card.fields), Modifier.size(150.dp).clip(RoundedCornerShape(12.dp)))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(card.fields["ssid"].orEmpty(), style = head(16))
                Countdown(left)
                MiniButton(Ic.eyeOff, tr("Скрыть")) { left = 0 }
            }
        } else Row(Modifier.fillMaxWidth().clickable { left = 45 }.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Ic.qr, null, tint = Blue2, modifier = Modifier.size(22.dp))
            Text(tr("Показать QR для подключения"), style = txt(14, 800, Blue2))
        }
    }
}

// ------------------------------------------------------------------ налоговые номера

@Composable
fun NumberHero(label: String, number: String) {
    val ctx = LocalContext.current
    WhiteCard {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(label.uppercase(), style = txt(11, 800, Ink2))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(number, style = head(22), modifier = Modifier.weight(1f))
                MiniButton(Ic.copy, copyLabel(tr("Номер"))) { copySecret(ctx, tr("Номер"), number) }
            }
        }
    }
}

/** Короткая метка вида номера для значка в списке («ИНН», «Steue»). */
fun taxAbbr(kind: String?): String = kind.orEmpty().trim().split(' ', '-', '(').firstOrNull().orEmpty().take(5).ifEmpty { "№" }
