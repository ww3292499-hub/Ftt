// MainActivity.kt — كاميرا بأسلوب الآيفون للأندرويد (Kotlin + Jetpack Compose + CameraX)
//
// الإعداد: مشروع Android Studio جديد (Empty Activity / Compose)، minSdk 29، واستبدل MainActivity بهذا الملف.
// في app/build.gradle (dependencies):
//   val camx = "1.4.1"
//   implementation("androidx.camera:camera-core:$camx")
//   implementation("androidx.camera:camera-camera2:$camx")
//   implementation("androidx.camera:camera-lifecycle:$camx")
//   implementation("androidx.camera:camera-video:$camx")
//   implementation("androidx.camera:camera-view:$camx")
//   implementation("androidx.camera:camera-extensions:$camx")   // HDR من الشركة المصنّعة
//   implementation("androidx.concurrent:concurrent-futures-ktx:1.2.0")
//   implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
//   implementation("androidx.compose.material3:material3:1.3.1")  (مع Compose BOM)
// في AndroidManifest.xml:
//   <uses-permission android:name="android.permission.CAMERA"/>
//   <uses-permission android:name="android.permission.RECORD_AUDIO"/>
//   <uses-feature android:name="android.hardware.camera.any"/>

package com.example.iphonecam

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas as ACanvas
import android.graphics.ColorMatrix as AColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint as APaint
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.*
import androidx.camera.view.PreviewView
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.concurrent.futures.await
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.min

private val Yellow = Color(0xFFFFD60A)

// ---------- فلاتر الآيفون العشرة (تقريب لونيّ، ليست مطابقة رقمياً) ----------
private fun fm(sat: Float = 1f, con: Float = 1f, br: Float = 0f, r: Float = 1f, b: Float = 1f): FloatArray {
    val s = AColorMatrix().apply { setSaturation(sat) }
    val o = 128f * (1 - con) + br * 255f
    s.postConcat(AColorMatrix(floatArrayOf(con * r, 0f, 0f, 0f, o, 0f, con, 0f, 0f, o, 0f, 0f, con * b, 0f, o, 0f, 0f, 0f, 1f, 0f)))
    return s.array
}
private val FILTERS = listOf(
    "أصلي" to fm(), "حيوي" to fm(1.35f, 1.08f), "حيوي دافئ" to fm(1.35f, 1.08f, r = 1.08f, b = .92f),
    "حيوي بارد" to fm(1.35f, 1.08f, r = .92f, b = 1.08f), "دراماتيكي" to fm(.9f, 1.3f, -.04f),
    "دراماتيكي دافئ" to fm(.9f, 1.3f, -.04f, 1.08f, .92f), "دراماتيكي بارد" to fm(.9f, 1.3f, -.04f, .92f, 1.08f),
    "أحادي" to fm(0f), "سيلفرتون" to fm(0f, 1.1f, .05f), "نوار" to fm(0f, 1.5f, -.05f)
)

private fun applyFilter(src: Bitmap, a: FloatArray): Bitmap {
    val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
    ACanvas(out).drawBitmap(src, 0f, 0f, APaint().apply { colorFilter = ColorMatrixColorFilter(AColorMatrix(a)) })
    return out
}

private fun saveJpeg(ctx: Context, bmp: Bitmap): Uri? {
    val v = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, "IMG_${System.currentTimeMillis()}.jpg")
        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        put(MediaStore.Images.Media.RELATIVE_PATH, "DCIM/iCam")
    }
    val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v) ?: return null
    ctx.contentResolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
    return uri
}

private suspend fun ImageCapture.snap(ctx: Context): ImageProxy = suspendCancellableCoroutine { c ->
    takePicture(ContextCompat.getMainExecutor(ctx), object : ImageCapture.OnImageCapturedCallback() {
        override fun onCaptureSuccess(image: ImageProxy) = c.resume(image)
        override fun onError(e: ImageCaptureException) = c.resumeWithException(e)
    })
}

data class Shot(val id: Long, val img: Bitmap, val uri: Uri?, val frames: List<Bitmap>, val fi: Int)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) { Root() } }
    }
}

@Composable
fun Root() {
    val ctx = LocalContext.current
    var ok by remember {
        mutableStateOf(listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO).all {
            ContextCompat.checkSelfPermission(ctx, it) == android.content.pm.PackageManager.PERMISSION_GRANTED
        })
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { ok = it.values.all { v -> v } }
    LaunchedEffect(Unit) { if (!ok) ask.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)) }
    Box(Modifier.fillMaxSize().background(Color.Black).systemBarsPadding()) {
        if (ok) CameraScreen() else Text("اسمح بالكاميرا والميكروفون من الإعدادات", color = Color.White, modifier = Modifier.align(Alignment.Center))
    }
}

@Composable
fun CameraScreen() {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    var mode by remember { mutableStateOf(1) }          // 0 فيديو، 1 صورة، 2 مربع
    var front by remember { mutableStateOf(false) }
    var flash by remember { mutableStateOf(ImageCapture.FLASH_MODE_AUTO) }
    var hdr by remember { mutableStateOf(false) }
    var live by remember { mutableStateOf(true) }
    var timer by remember { mutableStateOf(0) }
    var fi by remember { mutableStateOf(0) }
    var showF by remember { mutableStateOf(false) }
    var zoom by remember { mutableStateOf(1f) }
    var minZ by remember { mutableStateOf(1f) }
    var maxZ by remember { mutableStateOf(1f) }
    var count by remember { mutableStateOf(0) }
    var secs by remember { mutableStateOf(0) }
    var rec by remember { mutableStateOf<Recording?>(null) }
    var focus by remember { mutableStateOf<Offset?>(null) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var viewer by remember { mutableStateOf<Shot?>(null) }
    val shots = remember { mutableStateListOf<Shot>() }
    val ring = remember { ArrayDeque<Bitmap>() }
    val pv = remember { PreviewView(ctx).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE } }
    val ic = remember { ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).build() }
    val rc = remember { Recorder.Builder().setQualitySelector(QualitySelector.from(Quality.FHD, FallbackStrategy.lowerQualityOrHigherThan(Quality.SD))).build() }
    val vc = remember { VideoCapture.withOutput(rc) }

    // ربط الكاميرا: HDR الحقيقي عبر CameraX Extensions (حيث يدعمه الجهاز)
    LaunchedEffect(front, hdr) {
        val prov = ProcessCameraProvider.getInstance(ctx).await()
        var sel = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        if (hdr) {
            val ext = ExtensionsManager.getInstanceAsync(ctx, prov).await()
            if (ext.isExtensionAvailable(sel, ExtensionMode.HDR)) sel = ext.getExtensionEnabledCameraSelector(sel, ExtensionMode.HDR)
            else { Toast.makeText(ctx, "HDR غير مدعوم في هذه الكاميرا", Toast.LENGTH_SHORT).show(); hdr = false; return@LaunchedEffect }
        }
        val preview = Preview.Builder().build().also { it.setSurfaceProvider(pv.surfaceProvider) }
        prov.unbindAll()
        camera = if (hdr) prov.bindToLifecycle(owner, sel, preview, ic) else prov.bindToLifecycle(owner, sel, preview, ic, vc)
        camera?.cameraInfo?.zoomState?.value?.let { minZ = it.minZoomRatio; maxZ = it.maxZoomRatio }
        zoom = 1f
    }

    // ذاكرة مؤقتة لآخر ~1.5 ثانية قبل الضغط (لميزة Live)
    LaunchedEffect(live, mode) {
        while (live && mode != 0) {
            pv.bitmap?.let { ring.addLast(Bitmap.createScaledBitmap(it, it.width / 2, it.height / 2, true)); if (ring.size > 15) ring.removeFirst() }
            delay(100)
        }
        ring.clear()
    }
    LaunchedEffect(rec) { secs = 0; while (rec != null) { delay(1000); secs++ } }

    fun setZoom(z: Float) {
        val v = z.coerceIn(minZ, maxZ); zoom = v; camera?.cameraControl?.setZoomRatio(v)
    }

    fun shoot() = scope.launch {
        for (i in timer downTo 1) { count = i; delay(1000) }
        count = 0
        val pre = if (live) ring.toList() else emptyList()
        ic.flashMode = flash
        val p = ic.snap(ctx)
        val rot = p.imageInfo.rotationDegrees.toFloat()
        var bmp = p.toBitmap(); p.close()
        bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(rot) }, true)
        if (mode == 2) { val s = min(bmp.width, bmp.height); bmp = Bitmap.createBitmap(bmp, (bmp.width - s) / 2, (bmp.height - s) / 2, s, s) }
        if (fi > 0) bmp = applyFilter(bmp, FILTERS[fi].second)
        val shot = Shot(System.nanoTime(), bmp, saveJpeg(ctx, bmp), emptyList(), fi)
        shots.add(0, shot)
        if (live) {
            delay(1500)
            val i = shots.indexOfFirst { it.id == shot.id }
            if (i >= 0) shots[i] = shot.copy(frames = pre + ring.toList())
        }
    }

    fun toggleRec() {
        if (rec != null) { rec?.stop(); rec = null; return }
        if (hdr) { Toast.makeText(ctx, "أوقف HDR لتسجيل الفيديو", Toast.LENGTH_SHORT).show(); return }
        val v = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "VID_${System.currentTimeMillis()}")
            put(MediaStore.Video.Media.RELATIVE_PATH, "DCIM/iCam")
        }
        val o = MediaStoreOutputOptions.Builder(ctx.contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI).setContentValues(v).build()
        rec = rc.prepareRecording(ctx, o).withAudioEnabled().start(ContextCompat.getMainExecutor(ctx)) { }
    }

    Column(Modifier.fillMaxSize()) {
        // ---- الشريط العلوي ----
        Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 16.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Chip(when (flash) { ImageCapture.FLASH_MODE_ON -> "⚡"; ImageCapture.FLASH_MODE_OFF -> "⚡̸"; else -> "⚡A" }, flash == ImageCapture.FLASH_MODE_ON) {
                flash = when (flash) { ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON; ImageCapture.FLASH_MODE_ON -> ImageCapture.FLASH_MODE_OFF; else -> ImageCapture.FLASH_MODE_AUTO }
            }
            Chip("HDR", hdr) { if (mode != 0 || !hdr) { if (mode == 0) mode = 1; hdr = !hdr } }
            Chip("◉ LIVE", live) { live = !live }
            if (rec != null) Text("%02d:%02d".format(secs / 60, secs % 60), color = Color.White, modifier = Modifier.background(Color.Red, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 2.dp))
            Chip(if (timer == 0) "⏱" else "${timer}s", timer > 0) { timer = when (timer) { 0 -> 3; 3 -> 10; else -> 0 } }
            Chip("◐", fi > 0) { showF = !showF }
        }

        // ---- المعاينة ----
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            Box(Modifier.then(if (mode == 2) Modifier.fillMaxWidth().aspectRatio(1f) else Modifier.fillMaxSize()).clip(RoundedCornerShape(14.dp))) {
                AndroidView(
                    factory = { pv }, modifier = Modifier.fillMaxSize().drawWithContent {
                        drawIntoCanvas { c ->
                            val p = APaint().apply { colorFilter = ColorMatrixColorFilter(AColorMatrix(FILTERS[fi].second)) }
                            c.nativeCanvas.saveLayer(0f, 0f, size.width, size.height, p); drawContent(); c.nativeCanvas.restore()
                        }
                    })
                Box(Modifier.fillMaxSize()
                    .pointerInput(Unit) { detectTapGestures { o ->
                        focus = o
                        camera?.cameraControl?.startFocusAndMetering(FocusMeteringAction.Builder(pv.meteringPointFactory.createPoint(o.x, o.y)).build())
                        scope.launch { delay(1200); focus = null }
                    } }
                    .pointerInput(Unit) { detectTransformGestures { _, _, z, _ -> setZoom(zoom * z) } })
                focus?.let { o -> Box(Modifier.offset { IntOffset((o.x - 37.dp.toPx()).toInt(), (o.y - 37.dp.toPx()).toInt()) }.size(74.dp).border(1.5.dp, Yellow)) }
                if (count > 0) Text("$count", color = Color.White, fontSize = 110.sp, fontWeight = FontWeight.Light, modifier = Modifier.align(Alignment.Center))
                Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp).background(Color(0x59000000), CircleShape).padding(4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(.5f, 1f, 2f, 5f).filter { it >= minZ - .01f && it <= maxZ }.forEach { z ->
                        val on = kotlin.math.abs(zoom - z) < .25f
                        Box(Modifier.size(34.dp).background(if (on) Color.Black else Color(0xCC282828), CircleShape).clickable { setZoom(z) }, Alignment.Center) {
                            Text(if (z < 1) ".5" else "${z.toInt()}×", color = if (on) Yellow else Color.White, fontSize = if (on) 14.sp else 12.sp)
                        }
                    }
                }
            }
        }

        // ---- شريط الفلاتر ----
        if (showF) LazyRow(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(horizontal = 12.dp)) {
            itemsIndexed(FILTERS) { i, f ->
                Text(f.first, color = if (i == fi) Color.Black else Color.White, fontSize = 13.sp,
                    modifier = Modifier.background(if (i == fi) Yellow else Color(0xFF2C2C2E), RoundedCornerShape(16.dp)).clickable { fi = i }.padding(horizontal = 12.dp, vertical = 6.dp))
            }
        }

        // ---- الأوضاع ----
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), Arrangement.Center) {
            listOf("فيديو", "صورة", "مربع").forEachIndexed { i, n ->
                Text(n, color = if (mode == i) Yellow else Color.White, fontWeight = if (mode == i) FontWeight.SemiBold else FontWeight.Normal,
                    modifier = Modifier.padding(horizontal = 14.dp).clickable { if (rec == null) { mode = i; if (i == 0) hdr = false } })
            }
        }

        // ---- الشريط السفلي ----
        Row(Modifier.fillMaxWidth().height(104.dp), Arrangement.SpaceAround, Alignment.CenterVertically) {
            Box(Modifier.size(54.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFF1C1C1E)).border(1.5.dp, Color(0xFF444444), RoundedCornerShape(10.dp)).clickable { shots.firstOrNull()?.let { viewer = it } }) {
                shots.firstOrNull()?.let { Image(it.img.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            }
            Box(Modifier.size(76.dp).border(4.dp, Color.White, CircleShape).clickable { if (mode == 0) toggleRec() else shoot() }, Alignment.Center) {
                val r = rec != null
                Box(Modifier.size(if (r) 30.dp else 60.dp).background(if (mode == 0) Color(0xFFFF3B30) else Color.White, if (r) RoundedCornerShape(8.dp) else CircleShape))
            }
            Box(Modifier.size(54.dp).background(Color(0xFF3A3A3C), CircleShape).clickable { if (rec == null) front = !front }, Alignment.Center) { Text("⟲", color = Color.White, fontSize = 24.sp) }
        }
    }

    // ---- عارض الصور (اضغط مطولاً لتشغيل Live) ----
    viewer?.let { v ->
        var playing by remember { mutableStateOf(false) }
        var cur by remember { mutableStateOf<Bitmap?>(null) }
        LaunchedEffect(playing) { if (playing) { for (f in v.frames) { cur = f; delay(100) }; cur = null; playing = false } }
        Box(Modifier.fillMaxSize().background(Color.Black).pointerInput(v) { detectTapGestures(onTap = { viewer = null }, onLongPress = { if (v.frames.isNotEmpty()) playing = true }) }, Alignment.Center) {
            val b = cur ?: v.img
            Image(b.asImageBitmap(), null, Modifier.fillMaxWidth(), contentScale = ContentScale.Fit,
                colorFilter = if (cur != null && v.fi > 0) ColorFilter.colorMatrix(ColorMatrix(FILTERS[v.fi].second)) else null)
            if (v.frames.isNotEmpty()) Text("◉ LIVE", color = Color.White, modifier = Modifier.align(Alignment.TopStart).padding(16.dp).background(Color(0x99000000), RoundedCornerShape(8.dp)).padding(8.dp, 4.dp))
        }
    }
}

@Composable
private fun Chip(label: String, on: Boolean, onClick: () -> Unit) {
    Text(label, color = if (on) Color.Black else Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.background(if (on) Yellow else Color(0xB83A3A3C), RoundedCornerShape(19.dp)).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp))
}
