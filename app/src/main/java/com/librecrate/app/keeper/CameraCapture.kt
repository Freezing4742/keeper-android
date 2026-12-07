package com.librecrate.app.keeper

import android.graphics.Bitmap
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.launch

/**
 * Съёмка документа внутри приложения (CameraX): снимок приходит в память и сразу идёт в обрезку,
 * ни в галерею, ни в папки чужой камеры не попадает. Приложение не уходит в фон — блокировка не откладывается.
 */
@Composable
fun CameraCapture(onCaptured: (Bitmap) -> Unit, onCancel: () -> Unit) {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val capture = remember { ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).build() }
    var busy by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    val previewView = remember { PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FIT_CENTER } }

    DisposableEffect(Unit) {
        val future = ProcessCameraProvider.getInstance(ctx)
        var provider: ProcessCameraProvider? = null
        future.addListener({
            runCatching {
                val p = future.get(); provider = p
                val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
                p.unbindAll()
                p.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture)
            }.onFailure { err = tr("Камера недоступна") }
        }, ContextCompat.getMainExecutor(ctx))
        onDispose { runCatching { provider?.unbindAll() } }
    }
    androidx.activity.compose.BackHandler { onCancel() }

    fun shoot() {
        if (busy) return
        busy = true
        capture.takePicture(ContextCompat.getMainExecutor(ctx), object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                val deg = image.imageInfo.rotationDegrees
                val bytes = runCatching {
                    val buf = image.planes[0].buffer
                    ByteArray(buf.remaining()).also { buf.get(it) }
                }.getOrNull()
                image.close()
                scope.launch {
                    val b = bytes?.let { Media.decodeOriented(it, deg) }
                    bytes?.fill(0)
                    busy = false
                    if (b != null) onCaptured(b) else err = tr("Не удалось сделать снимок")
                }
            }
            override fun onError(e: ImageCaptureException) { busy = false; err = tr("Не удалось сделать снимок") }
        })
    }

    Box(Modifier.fillMaxSize().background(Color(0xFF0A1330))) {
        AndroidView({ previewView }, Modifier.fillMaxSize())
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SquareButton(Ic.close, tr("Закрыть камеру"), onCancel, tint = Color.White, bg = Color(0x55000000), border = Color(0x33FFFFFF))
            Text(tr("Документ целиком в кадре"), style = txt(14, 800, Color.White), modifier = Modifier.weight(1f))
        }
        Column(Modifier.align(Alignment.BottomCenter).padding(bottom = 36.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            err?.let { Text(it, style = txt(13, 800, Color.White), modifier = Modifier.clip(CircleShape).background(Color(0xCCB4234A)).padding(horizontal = 14.dp, vertical = 6.dp)) }
            Box(
                Modifier.size(78.dp).clip(CircleShape).background(Color.White).border(4.dp, Color(0xFF3D7BFF), CircleShape)
                    .clickable(enabled = !busy, role = Role.Button, onClickLabel = tr("Снять")) { shoot() },
                contentAlignment = Alignment.Center,
            ) { if (busy) CircularProgressIndicator(color = Color(0xFF3D7BFF)) }
        }
    }
}
