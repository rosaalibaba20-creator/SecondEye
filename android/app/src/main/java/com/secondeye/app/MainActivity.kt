package com.secondeye.app

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.speech.tts.TextToSpeech
import java.util.Locale
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFF55DCCB), onPrimary = Color(0xFF0B1220), background = Color(0xFF0B1220), surface = Color(0xFF1C2B40))) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) { SecondEye() }
            }
        }
    }
}

class EyeViewModel(app: Application) : AndroidViewModel(app) {
    var page by mutableStateOf("intro"); private set
    var photo by mutableStateOf<ByteArray?>(null); private set
    var error by mutableStateOf<String?>(null); private set
    var result by mutableStateOf(""); private set
    var isMock by mutableStateOf(true); private set
    var nextSteps by mutableStateOf<List<String>>(emptyList()); private set
    private val api = ApiClient()
    private var key = ""
    fun go(next: String) { error = null; page = next; if (next == "home") { photo = null; result = ""; nextSteps = emptyList(); isMock = true } }
    fun report(message: String) { error = message }
    fun prepare(uri: Uri, captured: File? = null) {
        if (page == "busy" || (captured != null && page != "camera")) { captured?.delete(); return }
        page = "busy"; error = null
        viewModelScope.launch {
            try {
                photo = withContext(Dispatchers.IO) { ImagePrep.prepare(getApplication(), uri) }
                key = UUID.randomUUID().toString(); page = "preview"
            } catch (e: Exception) { page = "home"; error = "تصویر قابل خواندن نیست یا بیش از حد بزرگ است." }
            finally { captured?.delete() }
        }
    }
    fun analyze() {
        val bytes = photo ?: return
        if (page != "preview") return
        page = "busy"; error = null
        viewModelScope.launch {
            try {
                val r = withContext(Dispatchers.IO) { api.analyze(bytes, key) }
                isMock = r.getBoolean("is_mock")
                val array = r.optJSONArray("safe_next_steps")
                nextSteps = if (array == null) emptyList() else List(array.length()) { array.getString(it) }
                result = r.getJSONObject("device").getString("display_name") + "\n\n" + r.getString("summary") + "\n\n" + r.getJSONObject("safety").getString("message")
                page = "result"; photo = null
            } catch (e: Exception) { page = "preview"; error = "ارتباط یا پردازش ناموفق بود. سرور محلی و آدرس را بررسی کن و دوباره تلاش کن." }
        }
    }
}

@Composable private fun SecondEye(vm: EyeViewModel = viewModel()) {
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let { vm.prepare(it) } }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) vm.go("camera") else vm.report("مجوز دوربین داده نشد. از گالری استفاده کن یا مجوز را در تنظیمات فعال کن.")
    }
    val openCamera = {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) vm.go("camera")
        else permission.launch(Manifest.permission.CAMERA)
    }
    BackHandler(enabled = vm.page != "home" && vm.page != "intro") { if (vm.page != "busy") vm.go("home") }
    Scaffold { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Image(painterResource(R.drawable.ic_eye), "لوگو", Modifier.size(48.dp))
                Text("Second Eye | چشم دوم من", style = MaterialTheme.typography.titleMedium)
            }
            if (vm.page == "camera") {
                CameraScreen(Modifier.weight(1f), onPhoto = { file -> vm.prepare(Uri.fromFile(file), file) }, onError = vm::report)
                OutlinedButton(onClick = { vm.go("home") }) { Text("بازگشت") }
            } else {
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    when (vm.page) {
                        "intro" -> {
                            Spacer(Modifier.height(48.dp)); Text("هر چیزی را که نمی‌شناسی، نشان بده.", style = MaterialTheme.typography.headlineMedium)
                            Text("نسخه آزمایشی ۰.۲.۰ — تحلیل اختیاری تصویر")
                            MainButton("شروع", { vm.go("home") })
                        }
                        "home" -> {
                            Text("امروز چه چیزی را می‌خواهی بشناسی؟", style = MaterialTheme.typography.headlineMedium)
                            Text("از یک وسیله عکس بگیر یا تصویر را از گالری انتخاب کن.")
                            MainButton("باز کردن دوربین", openCamera)
                            OutlinedButton(onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, modifier = Modifier.fillMaxWidth()) { Text("انتخاب از گالری") }
                            Text("حالت آزمایشی: فقط از تصاویر غیرحساس استفاده کن. نتیجه ممکن است نمونه یا تحلیل تأییدنشده باشد.")
                        }
                        "preview" -> {
                            Text("آیا تصویر واضح است؟", style = MaterialTheme.typography.headlineSmall)
                            vm.photo?.let { bytes ->
                                val image = remember(bytes) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size).asImageBitmap() }
                                Image(image, "پیش‌نمایش عکس دستگاه", Modifier.fillMaxWidth().height(260.dp), contentScale = ContentScale.Fit)
                            }
                            Text("با تأیید، تصویر به سرور آزمایشی ارسال می‌شود و در حالت فعال AI ممکن است به OpenAI منتقل شود. فقط عکس غیرحساس ارسال کن.")
                            MainButton("تأیید و ارسال", vm::analyze)
                            OutlinedButton(onClick = { vm.go("home") }) { Text("رد تصویر") }
                        }
                        "busy" -> { CircularProgressIndicator(); Text("در حال آماده‌سازی یا ارسال تصویر…") }
                        "result" -> {
                            Text(if (vm.isMock) "نتیجه نمونه (Mock)" else "شناسایی احتمالی — تأیید نشده", style = MaterialTheme.typography.headlineSmall)
                            Text(vm.result)
                            if (vm.nextSteps.isNotEmpty()) {
                                Text("گام‌های ایمن بعدی", style = MaterialTheme.typography.titleMedium)
                                vm.nextSteps.forEachIndexed { index, step -> Text("${index + 1}. $step") }
                            }
                            ResultAudio(vm.result + "\n" + vm.nextSteps.joinToString("\n"))
                            MainButton("بازگشت به خانه", { vm.go("home") })
                        }
                    }
                }
            }
            vm.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable private fun MainButton(label: String, action: () -> Unit) {
    Button(onClick = action, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text(label) }
}

@Composable private fun CameraScreen(modifier: Modifier, onPhoto: (File) -> Unit, onError: (String) -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val view = remember { PreviewView(context).apply { scaleType = PreviewView.ScaleType.FIT_CENTER } }
    val capture = remember { ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).build() }
    var ready by remember { mutableStateOf(false) }
    var taking by remember { mutableStateOf(false) }
    DisposableEffect(owner, view) {
        val future = ProcessCameraProvider.getInstance(context)
        var active = true
        var provider: ProcessCameraProvider? = null
        future.addListener({
            if (active) try {
                provider = future.get()
                val preview = Preview.Builder().build().also { it.setSurfaceProvider(view.surfaceProvider) }
                provider!!.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture)
                ready = true
            } catch (e: Exception) { onError("دوربین در دسترس نیست. از گالری استفاده کن.") }
        }, ContextCompat.getMainExecutor(context))
        onDispose { active = false; provider?.unbindAll() }
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        AndroidView(factory = { view }, modifier = Modifier.weight(1f).fillMaxWidth())
        Text("دستگاه را در کادر قرار بده.")
        Button(enabled = ready && !taking, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp), onClick = {
            taking = true
            val file = File(context.cacheDir, "capture-${UUID.randomUUID()}.jpg")
            view.display?.let { capture.targetRotation = it.rotation }
            capture.takePicture(ImageCapture.OutputFileOptions.Builder(file).build(), ContextCompat.getMainExecutor(context), object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) { taking = false; onPhoto(file) }
                override fun onError(exception: ImageCaptureException) { taking = false; file.delete(); onError("ثبت عکس ناموفق بود.") }
            })
        }) { Text("ثبت عکس") }
    }
}

@Composable private fun ResultAudio(message: String) {
    val context = LocalContext.current
    var engine by remember { mutableStateOf<TextToSpeech?>(null) }
    var initialized by remember { mutableStateOf(false) }
    var available by remember { mutableStateOf(false) }
    DisposableEffect(context) {
        val tts = TextToSpeech(context.applicationContext) { status ->
            initialized = status == TextToSpeech.SUCCESS
        }
        engine = tts
        onDispose { tts.stop(); tts.shutdown() }
    }
    LaunchedEffect(initialized, engine) {
        val tts = engine
        if (initialized && tts != null) {
            val status = tts.setLanguage(Locale.forLanguageTag("fa-IR"))
            available = status >= TextToSpeech.LANG_AVAILABLE
        }
    }
    if (available) {
        OutlinedButton(onClick = { engine?.speak(message, TextToSpeech.QUEUE_FLUSH, null, "second-eye-result") }) { Text("خواندن راهنما") }
        OutlinedButton(onClick = { engine?.stop() }) { Text("توقف صدا") }
    } else Text("اگر صدای فارسی روی دستگاه موجود نباشد، از متن راهنما استفاده کن.")
}
