package si.skladisce.app.scanner

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.view.MotionEvent
import android.view.ViewGroup
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.hypot
import kotlin.math.max

internal data class ViewBox(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val width: Float get() = (right - left).coerceAtLeast(36f)
    val height: Float get() = (bottom - top).coerceAtLeast(28f)
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f
}

internal fun projectTargetBox(
    rect: NormRect,
    viewW: Float,
    viewH: Float,
    imgW: Float,
    imgH: Float
): ViewBox {
    val scale = max(viewW / imgW.coerceAtLeast(1f), viewH / imgH.coerceAtLeast(1f))
    val renderW = imgW.coerceAtLeast(1f) * scale
    val renderH = imgH.coerceAtLeast(1f) * scale
    val offX = (viewW - renderW) / 2f
    val offY = (viewH - renderH) / 2f

    val padX = rect.width * 0.08f
    val padY = rect.height * 0.14f
    val nl = (rect.left - padX).coerceIn(0f, 0.95f)
    val nt = (rect.top - padY).coerceIn(0f, 0.96f)
    val maxNw = (1f - nl).coerceAtLeast(0.05f)
    val maxNh = (1f - nt).coerceAtLeast(0.04f)
    val nw = (rect.width + padX * 2f).coerceIn(0.05f, maxNw)
    val nh = (rect.height + padY * 2f).coerceIn(0.04f, maxNh)

    val left = (offX + nl * renderW).coerceIn(6f, (viewW - 42f).coerceAtLeast(6f))
    val top = (offY + nt * renderH).coerceIn(6f, (viewH - 36f).coerceAtLeast(6f))
    val boxW = (nw * renderW).coerceIn(40f, (viewW - left - 6f).coerceAtLeast(40f))
    val boxH = (nh * renderH).coerceIn(32f, (viewH - top - 6f).coerceAtLeast(32f))
    return ViewBox(left, top, left + boxW, top + boxH)
}

class NativeCameraController {
    internal var camera: Camera? = null
    internal var imageCapture: ImageCapture? = null
    internal val captureExecutor = Executors.newSingleThreadExecutor()

    var isTorchOn by mutableStateOf(false)
        private set
    var zoomFactor by mutableFloatStateOf(1f)
        private set

    fun toggleTorch() {
        val cam = camera ?: return
        isTorchOn = !isTorchOn
        cam.cameraControl.enableTorch(isTorchOn)
    }

    fun cycleZoom() {
        val levels = listOf(1f, 1.5f, 2f, 3f)
        val idx = levels.indexOfFirst { kotlin.math.abs(it - zoomFactor) < 0.05f }
        val next = levels[(idx + 1) % levels.size]
        zoomFactor = next
        camera?.cameraControl?.setZoomRatio(next)
    }

    fun captureHighResBitmap(
        onCaptured: (Bitmap) -> Unit,
        onError: (Throwable) -> Unit
    ) {
        val ic = imageCapture ?: run {
            onError(IllegalStateException("Kamera še ni pripravljena."))
            return
        }
        ic.takePicture(
            captureExecutor,
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    try {
                        val bmp = imageProxyToBitmap(image)
                        onCaptured(bmp)
                    } catch (t: Throwable) {
                        onError(t)
                    } finally {
                        image.close()
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    onError(exception)
                }
            }
        )
    }

    private fun imageProxyToBitmap(image: ImageProxy): Bitmap {
        val buffer: ByteBuffer = image.planes[0].buffer
        val bytes = ByteArray(buffer.remaining())
        buffer.get(bytes)
        val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            ?: throw IllegalStateException("Napaka pri dekodiranju slike.")
        val rot = image.imageInfo.rotationDegrees
        if (rot == 0) return raw
        val matrix = Matrix().apply { postRotate(rot.toFloat()) }
        val rotated = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
        if (rotated != raw) raw.recycle()
        return rotated
    }
}

@Composable
fun NativeCameraPreview(
    modifier: Modifier = Modifier,
    controller: NativeCameraController,
    isAutoScanEnabled: Boolean,
    isAnalysisActive: Boolean = true,
    showIdleReticle: Boolean = true,
    pendingPairBarcode: String? = null,
    onScanEvent: (ScanEvent) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var hudState by remember { mutableStateOf(HudOverlayState()) }
    var focusTapOffset by remember { mutableStateOf<Offset?>(null) }
    var focusTapTimestamp by remember { mutableLongStateOf(0L) }
    var tapWasTarget by remember { mutableStateOf(false) }

    val analysisActiveRef = remember { mutableStateOf(isAnalysisActive) }
    analysisActiveRef.value = isAnalysisActive
    val autoTriggerRef = remember { mutableStateOf(isAutoScanEnabled) }
    autoTriggerRef.value = isAutoScanEnabled
    val pendingPairRef = remember { mutableStateOf(pendingPairBarcode) }
    pendingPairRef.value = pendingPairBarcode
    val currentHudRef = remember { mutableStateOf(HudOverlayState()) }
    currentHudRef.value = hudState

    val cameraExecutor = remember { Executors.newSingleThreadExecutor() }
    val previewView = remember {
        PreviewView(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.PERFORMANCE
        }
    }

    val analyzer = remember {
        CameraOcrAnalyzer(
            isAnalysisActive = { analysisActiveRef.value },
            isAutoTriggerEnabled = { autoTriggerRef.value },
            getPendingPairBarcode = { pendingPairRef.value },
            onHudUpdated = { newState ->
                currentHudRef.value = newState
                hudState = newState
            },
            onScanEvent = onScanEvent
        )
    }

    DisposableEffect(lifecycleOwner) {
        val providerFuture = ProcessCameraProvider.getInstance(context)
        val mainExecutor = ContextCompat.getMainExecutor(context)

        providerFuture.addListener({
            try {
                val cameraProvider = providerFuture.get()
                val preview = Preview.Builder().build().also {
                    it.surfaceProvider = previewView.surfaceProvider
                }
                val imageAnalysis = ImageAnalysis.Builder()
                    .setTargetResolution(android.util.Size(1280, 720))
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build().also {
                        it.setAnalyzer(cameraExecutor, analyzer)
                    }
                val imageCapture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .build()

                cameraProvider.unbindAll()
                val cam = cameraProvider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    imageAnalysis,
                    imageCapture
                )
                controller.camera = cam
                controller.imageCapture = imageCapture

                previewView.setOnTouchListener { view, event ->
                    if (event.action == MotionEvent.ACTION_DOWN) {
                        val hud = currentHudRef.value
                        val viewW = view.width.toFloat()
                        val viewH = view.height.toFloat()
                        if (hud.targets.isNotEmpty() && viewW > 0f && viewH > 0f) {
                            val pad = 28f
                            val hits = hud.targets.mapNotNull { target ->
                                val vb = projectTargetBox(
                                    target.rect,
                                    viewW,
                                    viewH,
                                    hud.frameWidth.toFloat(),
                                    hud.frameHeight.toFloat()
                                )
                                val inBox = event.x in (vb.left - pad)..(vb.right + pad) &&
                                    event.y in (vb.top - pad)..(vb.bottom + pad)
                                if (inBox) {
                                    val d = hypot((event.x - vb.centerX).toDouble(), (event.y - vb.centerY).toDouble())
                                    target to d
                                } else null
                            }
                            val best = hits.minByOrNull { it.second }?.first
                            if (best != null) {
                                tapWasTarget = true
                                focusTapOffset = Offset(event.x, event.y)
                                focusTapTimestamp = System.currentTimeMillis()
                                onScanEvent(best.event)
                                return@setOnTouchListener true
                            }
                        }

                        tapWasTarget = false
                        focusTapOffset = Offset(event.x, event.y)
                        focusTapTimestamp = System.currentTimeMillis()
                        val point = previewView.meteringPointFactory.createPoint(event.x, event.y)
                        val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF)
                            .setAutoCancelDuration(3, TimeUnit.SECONDS)
                            .build()
                        cam.cameraControl.startFocusAndMetering(action)
                        true
                    } else false
                }
            } catch (_: Throwable) {
                // Kamera ni na voljo
            }
        }, mainExecutor)

        onDispose {
            runCatching { ProcessCameraProvider.getInstance(context).get().unbindAll() }
            controller.camera = null
            controller.imageCapture = null
            analyzer.close()
            cameraExecutor.shutdownNow()
        }
    }

    val infiniteTransition = rememberInfiniteTransition(label = "laser")
    val laserProgress by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1600, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "laserY"
    )
    val textMeasurer = rememberTextMeasurer()

    Box(modifier = modifier) {
        AndroidView(
            factory = { previewView },
            modifier = Modifier.fillMaxSize()
        )

        // 60fps nativni HUD overlay nad PreviewView z natančno FILL_CENTER projekcijo
        Canvas(modifier = Modifier.fillMaxSize()) {
            val viewW = size.width
            val viewH = size.height
            if (viewW <= 0f || viewH <= 0f) return@Canvas

            val imgW = hudState.frameWidth.coerceAtLeast(1).toFloat()
            val imgH = hudState.frameHeight.coerceAtLeast(1).toFloat()

            val orderedTargets = hudState.targets.sortedBy { if (it.isPrimary) 1 else 0 }
            if (orderedTargets.isNotEmpty()) {
                val activePairCode = pendingPairRef.value
                for (target in orderedTargets) {
                    val vb = projectTargetBox(target.rect, viewW, viewH, imgW, imgH)
                    val isPairOcrTarget = activePairCode != null && target.event is ScanEvent.BoxOcr
                    val borderColor = when {
                        isPairOcrTarget -> Color(0xFF38BDF8)
                        target.isPrimary -> Color(0xFF10B981)
                        else -> Color(0xFFF59E0B)
                    }
                    val fillColor = when {
                        isPairOcrTarget -> Color(0x3038BDF8)
                        target.isPrimary -> Color(0x2810B981)
                        else -> Color(0x22F59E0B)
                    }
                    val pillBg = when {
                        isPairOcrTarget -> Color(0xFF38BDF8)
                        target.isPrimary -> Color(0xFF34D399)
                        else -> Color(0xFFFBBF24)
                    }

                    drawRoundRect(
                        color = fillColor,
                        topLeft = Offset(vb.left, vb.top),
                        size = Size(vb.width, vb.height),
                        cornerRadius = CornerRadius(14f, 14f)
                    )
                    drawRoundRect(
                        color = borderColor,
                        topLeft = Offset(vb.left, vb.top),
                        size = Size(vb.width, vb.height),
                        cornerRadius = CornerRadius(14f, 14f),
                        style = Stroke(
                            width = if (target.isPrimary) 4.5f else 3.5f,
                            pathEffect = if (target.isPrimary) null else PathEffect.dashPathEffect(floatArrayOf(14f, 8f), 0f)
                        )
                    )

                    if (target.isPrimary) {
                        val cLen = minOf(22f, vb.width / 2f, vb.height / 2f)
                        val cc = Color(0xFF34D399)
                        drawLine(cc, Offset(vb.left, vb.top + cLen), Offset(vb.left, vb.top), 7f, StrokeCap.Round)
                        drawLine(cc, Offset(vb.left, vb.top), Offset(vb.left + cLen, vb.top), 7f, StrokeCap.Round)
                        drawLine(cc, Offset(vb.right - cLen, vb.top), Offset(vb.right, vb.top), 7f, StrokeCap.Round)
                        drawLine(cc, Offset(vb.right, vb.top), Offset(vb.right, vb.top + cLen), 7f, StrokeCap.Round)
                        drawLine(cc, Offset(vb.left, vb.bottom - cLen), Offset(vb.left, vb.bottom), 7f, StrokeCap.Round)
                        drawLine(cc, Offset(vb.left, vb.bottom), Offset(vb.left + cLen, vb.bottom), 7f, StrokeCap.Round)
                        drawLine(cc, Offset(vb.right - cLen, vb.bottom), Offset(vb.right, vb.bottom), 7f, StrokeCap.Round)
                        drawLine(cc, Offset(vb.right, vb.bottom - cLen), Offset(vb.right, vb.bottom), 7f, StrokeCap.Round)
                    }

                    if (target.label.isNotBlank()) {
                        val measured = textMeasurer.measure(
                            text = target.label,
                            style = TextStyle(color = Color(0xFF042F2E), fontSize = 11.sp, fontWeight = FontWeight.ExtraBold)
                        )
                        val pillW = measured.size.width + 20f
                        val pillH = measured.size.height + 10f
                        val pillY = (vb.top - pillH - 6f).coerceAtLeast(6f)
                        val pillX = vb.left.coerceAtMost((viewW - pillW - 6f).coerceAtLeast(6f))
                        drawRoundRect(
                            color = pillBg,
                            topLeft = Offset(pillX, pillY),
                            size = Size(pillW, pillH),
                            cornerRadius = CornerRadius(10f, 10f)
                        )
                        drawText(measured, topLeft = Offset(pillX + 10f, pillY + 5f))
                    }
                }
            } else if (showIdleReticle) {
                // Vizir v pripravljenosti
                val guideW = viewW * 0.78f
                val guideH = viewH * 0.56f
                val gx = (viewW - guideW) / 2f
                val gy = (viewH - guideH) / 2f
                drawRoundRect(
                    color = Color(0x4038BDF8),
                    topLeft = Offset(gx, gy),
                    size = Size(guideW, guideH),
                    cornerRadius = CornerRadius(18f, 18f),
                    style = Stroke(width = 2.5f)
                )
                val cLen = 28f
                val cColor = Color(0xFF38BDF8)
                drawLine(cColor, Offset(gx, gy + cLen), Offset(gx, gy), 6f, StrokeCap.Round)
                drawLine(cColor, Offset(gx, gy), Offset(gx + cLen, gy), 6f, StrokeCap.Round)
                drawLine(cColor, Offset(gx + guideW - cLen, gy), Offset(gx + guideW, gy), 6f, StrokeCap.Round)
                drawLine(cColor, Offset(gx + guideW, gy), Offset(gx + guideW, gy + cLen), 6f, StrokeCap.Round)
                drawLine(cColor, Offset(gx, gy + guideH - cLen), Offset(gx, gy + guideH), 6f, StrokeCap.Round)
                drawLine(cColor, Offset(gx, gy + guideH), Offset(gx + cLen, gy + guideH), 6f, StrokeCap.Round)
                drawLine(cColor, Offset(gx + guideW - cLen, gy + guideH), Offset(gx + guideW, gy + guideH), 6f, StrokeCap.Round)
                drawLine(cColor, Offset(gx + guideW, gy + guideH - cLen), Offset(gx + guideW, gy + guideH), 6f, StrokeCap.Round)

                if (isAnalysisActive) {
                    val ly = gy + 12f + (guideH - 24f) * laserProgress
                    drawLine(
                        color = Color(0xAA38BDF8),
                        start = Offset(gx + 14f, ly),
                        end = Offset(gx + guideW - 14f, ly),
                        strokeWidth = 3f,
                        cap = StrokeCap.Round
                    )
                }
            }

            // Krog za Tap-to-Select ali Tap-to-Focus
            val tapPos = focusTapOffset
            if (tapPos != null && System.currentTimeMillis() - focusTapTimestamp < 1000L) {
                drawCircle(
                    color = if (tapWasTarget) Color(0xFF34D399) else Color(0xFF38BDF8),
                    radius = if (tapWasTarget) 44f else 36f,
                    center = tapPos,
                    style = Stroke(width = 4f)
                )
            }
        }
    }
}
