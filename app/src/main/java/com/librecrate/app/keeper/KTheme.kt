package com.librecrate.app.keeper

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.librecrate.app.R

// Цвета и шрифты — как в «Билетах» (макет https://claude.ai/artifact/GZj9AL6UgpVLQxEFHNu37y)
/** Оттенок оформления. Значки категорий и предупреждения (оранжевые/красные/зелёные) от оттенка не зависят. */
class Palette(
    val id: String, val name: String,
    val ink: Long, val ink2: Long, val line: Long, val navy: Long, val accent: Long, val deep: Long,
    val soft: Long, val field: Long, val bg: List<Long>, val grad: Long, val line2: Long, val banner: Long,
)

val PALETTES = listOf(
    Palette("blue", tr("Голубой"), 0xFF0F1F47, 0xFF43557E, 0xFFC3D5F5, 0xFF10214A, 0xFF2F6BFF, 0xFF1B3FBF, 0xFFEEF4FF, 0xFFF5F8FF,
        listOf(0xFFE6F1FF, 0xFFC9DEFF, 0xFFA6C7FF), 0xFF3D7BFF, 0xFFA9C3F2, 0xFFE3EEFF),
    Palette("pink", tr("Розовый"), 0xFF3A0E25, 0xFF7E4562, 0xFFF2C9DA, 0xFF4A1030, 0xFFD93C7E, 0xFFB3246A, 0xFFFFEFF5, 0xFFFFF6FA,
        listOf(0xFFFFF0F6, 0xFFFFD9E8, 0xFFFDBBD5), 0xFFE8508F, 0xFFF0A9C8, 0xFFFFE3EE),
    Palette("teal", tr("Бирюзовый"), 0xFF0B302F, 0xFF3F6E6B, 0xFFBFE6DF, 0xFF0B3B3A, 0xFF0E9A8D, 0xFF0B6F69, 0xFFE8F8F5, 0xFFF3FCFA,
        listOf(0xFFE8FBF8, 0xFFC7F1EA, 0xFF9FE3D8), 0xFF12A99B, 0xFF92D8CD, 0xFFDDF5F0),
    Palette("lavender", tr("Лавандовый"), 0xFF21124A, 0xFF5E4E86, 0xFFD8CCF7, 0xFF2A1656, 0xFF7C4DF0, 0xFF5B33C9, 0xFFF3EFFF, 0xFFF8F6FF,
        listOf(0xFFF3EFFF, 0xFFE0D6FF, 0xFFC8B6FF), 0xFF8B5CF6, 0xFFBFA9F5, 0xFFECE5FF),
    Palette("peach", tr("Персиковый"), 0xFF3D1A0B, 0xFF7E5443, 0xFFF5D2C2, 0xFF4A2210, 0xFFE0652F, 0xFFC4501F, 0xFFFFF3EC, 0xFFFFF8F4,
        listOf(0xFFFFF4EE, 0xFFFFDCCB, 0xFFFFC2A6), 0xFFF2784B, 0xFFF3B59A, 0xFFFFE8DC),
)

/** Выбранный оттенок: хранится на этом телефоне; смена сразу перерисовывает все экраны. */
object Theme {
    val current = androidx.compose.runtime.mutableStateOf(PALETTES[0])
    private fun prefs(ctx: android.content.Context) = ctx.getSharedPreferences("keeper", android.content.Context.MODE_PRIVATE)
    fun load(ctx: android.content.Context) { current.value = PALETTES.firstOrNull { it.id == prefs(ctx).getString("theme", null) } ?: PALETTES[0] }
    fun set(ctx: android.content.Context, p: Palette) { prefs(ctx).edit().putString("theme", p.id).apply(); current.value = p }
}
private val P get() = Theme.current.value

val Ink get() = Color(P.ink)
val Ink2 get() = Color(P.ink2)
val Line get() = Color(P.line)
val Navy get() = Color(P.navy)
val Blue get() = Color(P.accent)
val Blue2 get() = Color(P.deep)
val Soft get() = Color(P.soft)
val Field get() = Color(P.field)
/** Пунктир «добавить», рамка значка MEGA. */
val Line2 get() = Color(P.line2)
/** Фон подсказок-баннеров. */
val Tint get() = Color(P.banner)
val Red = Color(0xFFA01818)
val Green = Color(0xFF0B6B58)
val BgBrush get() = Brush.linearGradient(P.bg.map { Color(it) }, start = Offset(0f, 0f), end = Offset(400f, 2400f))
val BlueBrush get() = Brush.linearGradient(listOf(Color(P.grad), Color(P.deep)))
fun paletteBrush(p: Palette) = Brush.linearGradient(listOf(Color(p.grad), Color(p.deep)))
val OrangeBrush = Brush.linearGradient(listOf(Color(0xFFF08A2C), Color(0xFFC45A00)))

// Статические начертания (по файлу на толщину), а не один вариативный файл с осью wght: у вариативного шрифта
// Android кэширует Typeface по id ресурса, и толщина между запусками «плавала» (то тонкий, то жирный).
val Unbounded = FontFamily(Font(R.font.unbounded_800, FontWeight(800)))
val Manrope = FontFamily(Font(R.font.manrope_500, FontWeight(500)), Font(R.font.manrope_600, FontWeight(600)),
    Font(R.font.manrope_700, FontWeight(700)), Font(R.font.manrope_800, FontWeight(800)))

@Composable
fun KeeperTheme(content: @Composable () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    androidx.compose.runtime.remember { Theme.load(ctx) }
    MaterialTheme(
        colorScheme = lightColorScheme(primary = Blue, onPrimary = Color.White, background = Color(P.bg[0]), surface = Color.White, onSurface = Ink),
        typography = MaterialTheme.typography.let { t ->
            t.copy(bodyLarge = t.bodyLarge.copy(fontFamily = Manrope), bodyMedium = t.bodyMedium.copy(fontFamily = Manrope),
                labelLarge = t.labelLarge.copy(fontFamily = Manrope), titleMedium = t.titleMedium.copy(fontFamily = Manrope))
        },
        content = content,
    )
}

fun txt(size: Int, weight: Int = 600, color: Color = Ink, family: FontFamily = Manrope) =
    TextStyle(fontFamily = family, fontWeight = FontWeight(weight), fontSize = size.sp, color = color)

fun head(size: Int, color: Color = Ink) = txt(size, 800, color, Unbounded)

/** Значки: пути SVG 24×24 с обводкой, как в макете. */
object Ic {
    private val cache = HashMap<String, ImageVector>()
    fun path(name: String, d: String, w: Float = 2f): ImageVector = cache.getOrPut(name) {
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).addPath(
            PathParser().parsePathString(d).toNodes(), stroke = SolidColor(Color.Black), strokeLineWidth = w,
            strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
        ).build()
    }
    val back get() = path("back", "M15 5l-7 7 7 7", 2.4f)
    val close get() = path("close", "M6 6l12 12M18 6L6 18", 2.6f)
    val search get() = path("search", "M4 11a7 7 0 1 0 14 0a7 7 0 1 0-14 0M20 20l-3.5-3.5", 2.2f)
    val sync get() = path("sync", "M20 7h-9a5 5 0 0 0 0 10h1M4 17h9a5 5 0 0 0 0-10h-1", 2.4f)
    val lock get() = path("lock", "M5 11h14v10H5zM8 11V8a4 4 0 0 1 8 0v3", 2.2f)
    val shield get() = path("shield", "M12 3l7 3v5c0 4.5-3 8.2-7 10-4-1.8-7-5.5-7-10V6zM9 10.5h6v5H9zM10.2 10.5V9a1.8 1.8 0 0 1 3.6 0v1.5", 1.8f)
    val finger get() = path("finger", "M12 11v3.5c0 2-.6 3.8-1.6 5.3M8.6 9.4A3.5 3.5 0 0 1 15.5 11v3c0 2.6-.8 5-2.2 7M5.6 7.5A7 7 0 0 1 19 11v2.5c0 2-.4 4-1.1 5.7M5 11v2.5c0 1.5-.3 2.9-.9 4.2M8.5 13.5c0 2.3-.6 4.4-1.7 6.2M7.7 4.2a9.5 9.5 0 0 1 11.7 2.6", 1.6f)
    val eye get() = path("eye", "M2 12s3.6-7 10-7 10 7 10 7-3.6 7-10 7S2 12 2 12zM9 12a3 3 0 1 0 6 0a3 3 0 1 0-6 0")
    val camera get() = path("camera", "M3 8a2 2 0 0 1 2-2h2l2-2h6l2 2h2a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2zM8.5 13a3.5 3.5 0 1 0 7 0a3.5 3.5 0 1 0-7 0", 2.2f)
    val gallery get() = path("gallery", "M3 4h18v16H3zM7 10a2 2 0 1 0 4 0a2 2 0 1 0-4 0M21 16l-5-5-9 9")
    val pdf get() = path("pdf", "M6 3h9l4 4v14H6zM14 3v5h5M9 16v-4h1.5a1.5 1.5 0 0 1 0 3H9")
    val edit get() = path("edit", "M4 20h4L19 9l-4-4L4 16z", 2.2f)
    val trash get() = path("trash", "M4 7h16M10 11v6M14 11v6M6 7l1 13h10l1-13M9 7V4h6v3", 2.2f)
    val copy get() = path("copy", "M8 8h12v12H8zM16 8V5a1 1 0 0 0-1-1H5a1 1 0 0 0-1 1v10a1 1 0 0 0 1 1h3", 2.2f)
    val clock get() = path("clock", "M4 13a8 8 0 1 0 16 0a8 8 0 1 0-16 0M12 9v4l2.5 2M9 2h6", 2.2f)
    val more get() = path("more", "M5 12h.01M12 12h.01M19 12h.01", 3f)
    val settings get() = path("settings", "M12 15a3 3 0 1 0 0-6 3 3 0 0 0 0 6zM19.4 15a1.7 1.7 0 0 0 .3 1.8l.1.1a2 2 0 1 1-2.8 2.8l-.1-.1a1.7 1.7 0 0 0-1.8-.3 1.7 1.7 0 0 0-1 1.5V21a2 2 0 1 1-4 0v-.1a1.7 1.7 0 0 0-1.1-1.5 1.7 1.7 0 0 0-1.8.3l-.1.1a2 2 0 1 1-2.8-2.8l.1-.1a1.7 1.7 0 0 0 .3-1.8 1.7 1.7 0 0 0-1.5-1H3a2 2 0 1 1 0-4h.1a1.7 1.7 0 0 0 1.5-1.1 1.7 1.7 0 0 0-.3-1.8l-.1-.1a2 2 0 1 1 2.8-2.8l.1.1a1.7 1.7 0 0 0 1.8.3H9a1.7 1.7 0 0 0 1-1.5V3a2 2 0 1 1 4 0v.1a1.7 1.7 0 0 0 1 1.5 1.7 1.7 0 0 0 1.8-.3l.1-.1a2 2 0 1 1 2.8 2.8l-.1.1a1.7 1.7 0 0 0-.3 1.8V9a1.7 1.7 0 0 0 1.5 1H21a2 2 0 1 1 0 4h-.1a1.7 1.7 0 0 0-1.5 1z", 1.8f)
    val rotate get() = path("rotate", "M20 11a8 8 0 1 0-2.3 5.7M20 4v7h-7", 2.2f)
    val crop get() = path("crop", "M6 2v14a2 2 0 0 0 2 2h14M2 6h14a2 2 0 0 1 2 2v14", 2.2f)
    val cloud get() = path("cloud", "M7 18a5 5 0 0 1-.6-10A6 6 0 0 1 18 9a4.5 4.5 0 0 1-.5 9z", 2.2f)
    val plus get() = path("plus", "M12 5v14M5 12h14", 2.4f)
    val check get() = path("check", "M5 12l5 5 9-10", 2.6f)
    val share get() = path("share", "M12 3v12M7 8l5-5 5 5M5 14v6h14v-6", 2.2f)
    // 1.3
    val minus get() = path("minus", "M4 12a8 8 0 1 0 16 0a8 8 0 1 0-16 0M8.5 12h7", 2.4f)
    val eyeOff get() = path("eyeoff", "M3 3l18 18M10.6 5.1A10.8 10.8 0 0 1 12 5c6.4 0 10 7 10 7a17.6 17.6 0 0 1-3.2 4.1M6.6 6.6C3.9 8.4 2 12 2 12s3.6 7 10 7a9.7 9.7 0 0 0 5.4-1.6M9.9 9.9a3 3 0 0 0 4.2 4.2", 2.2f)
    val qr get() = path("qr", "M4 4h6v6H4zM14 4h6v6h-6zM4 14h6v6H4zM14 14h2v2h-2zM18 14h2M14 18h2v2M18 18h2v2h-2z", 2.2f)
    val phone get() = path("phone", "M5 4h4l2 5-2.5 1.5a11 11 0 0 0 5 5L15 13l5 2v4a2 2 0 0 1-2 2A16 16 0 0 1 3 6a2 2 0 0 1 2-2", 2.2f)
    val ext get() = path("ext", "M14 4h6v6M20 4l-9 9M18 14v5a1 1 0 0 1-1 1H5a1 1 0 0 1-1-1V7a1 1 0 0 1 1-1h5", 2.2f)
    val clip get() = path("clip", "M20 11.5l-8 8a5 5 0 0 1-7-7l8.5-8.5a3.3 3.3 0 0 1 4.7 4.7L9.7 17.2a1.7 1.7 0 0 1-2.4-2.4L15 7", 2.4f)
    val secret get() = path("tsecret", "M6 11h12v9H6zM9 11V8a3 3 0 0 1 6 0v3M12 14.5v2.5", 2.4f)
    val tText get() = path("ttext", "M5 6h14M12 6v13M9 19h6", 2.4f)
    val tDate get() = path("tdate", "M4 6h16v14H4zM4 10h16M8 3v4M16 3v4M8 14h3", 2.2f)
    val tMulti get() = path("tmulti", "M4 6h16M4 10h16M4 14h16M4 18h10", 2.2f)
    val drag get() = path("drag", "M9 6h.01M15 6h.01M9 12h.01M15 12h.01M9 18h.01M15 18h.01", 3f)
}

/** Маленький «?»: пояснение по нажатию (в интерфейсе — минимум текста). */
@Composable
fun HintMark(text: String) {
    var open by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    Box(Modifier.size(32.dp).clickable(onClickLabel = tr("Подсказка")) { open = true }, contentAlignment = Alignment.Center) {
        Box(Modifier.size(20.dp).clip(RoundedCornerShape(99.dp)).background(Soft).border(1.dp, Line, RoundedCornerShape(99.dp)), contentAlignment = Alignment.Center) {
            Text("?", style = txt(12, 800, Blue2))
        }
    }
    if (open) androidx.compose.material3.AlertDialog(
        onDismissRequest = { open = false }, containerColor = Color.White,
        text = { Text(text, style = txt(14, 600, Ink)) },
        confirmButton = { androidx.compose.material3.TextButton(onClick = { open = false }) { Text(tr("Понятно"), style = txt(15, 800, Blue2)) } },
    )
}

@Composable
fun Screen(modifier: Modifier = Modifier, dark: Boolean = false, content: @Composable BoxScope.() -> Unit) =
    Box(
        modifier.fillMaxSize().then(if (dark) Modifier.background(Navy) else Modifier.background(BgBrush))
            .statusBarsPadding().navigationBarsPadding(),
        content = content,
    )

@Composable
fun SquareButton(icon: ImageVector, label: String, onClick: () -> Unit, tint: Color = Blue2, bg: Color = Color.White, border: Color = Line, size: Dp = 48.dp) {
    Box(
        Modifier.size(size).clip(RoundedCornerShape(14.dp)).background(bg).border(1.dp, border, RoundedCornerShape(14.dp))
            .clickable(onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, label, tint = tint, modifier = Modifier.size(20.dp)) }
}

@Composable
fun BigButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, enabled: Boolean = true, height: Dp = 56.dp) {
    Row(
        modifier.height(height).shadow(if (enabled) 10.dp else 0.dp, RoundedCornerShape(18.dp), spotColor = Blue)
            .clip(RoundedCornerShape(18.dp)).background(if (enabled) BlueBrush else SolidColor(Color(0xFFB9C6E0)))
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) { Icon(icon, null, tint = Color.White, modifier = Modifier.size(22.dp)); Box(Modifier.width(10.dp)) }
        Text(text, style = txt(16, 800, Color.White), textAlign = TextAlign.Center)
    }
}

@Composable
fun GhostButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, color: Color = Blue2, borderColor: Color = Line, height: Dp = 56.dp, bg: Color = Color.White) {
    Box(
        modifier.height(height).clip(RoundedCornerShape(18.dp)).background(bg).border(1.dp, borderColor, RoundedCornerShape(18.dp))
            .clickable(onClick = onClick).padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = txt(14, 800, color)) }
}

@Composable
fun WhiteCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) =
    Box(modifier.fillMaxWidth().shadow(8.dp, RoundedCornerShape(20.dp), spotColor = Blue2.copy(alpha = .35f))
        .clip(RoundedCornerShape(20.dp)).background(Color.White)) { content() }

@Composable
fun Pill(text: String, bg: Color, fg: Color) =
    Text(text, style = txt(12, 800, fg), modifier = Modifier.clip(RoundedCornerShape(999.dp)).background(bg).padding(horizontal = 10.dp, vertical = 4.dp))
