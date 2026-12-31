package com.secondeye.app

import android.Manifest
import android.app.Application
import android.content.Intent
import org.json.JSONArray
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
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
    var analysisId by mutableStateOf(""); private set
    var risk by mutableStateOf("unknown"); private set
    var turns by mutableStateOf<List<Pair<String,String>>>(emptyList()); private set
    var question by mutableStateOf(""); private set
    var chatBusy by mutableStateOf(false); private set
    var guideBusy by mutableStateOf(false); private set
    var guideSteps by mutableStateOf<List<String>>(emptyList()); private set
    var guideNotice by mutableStateOf(""); private set
    var guideIndex by mutableStateOf(0); private set
    var guideFinished by mutableStateOf(false); private set
    private val dao = HistoryDb.get(app).history()
    var historyRows by mutableStateOf<List<SavedAnalysis>>(emptyList()); private set
    var historyBusy by mutableStateOf(false); private set
    var localOnly by mutableStateOf(false); private set
    var helpful by mutableStateOf<Boolean?>(null); private set
    var sourceLinks by mutableStateOf<List<Pair<String,String>>>(emptyList()); private set
    private var savedAt = 0L

    private suspend fun saveCurrent() {
        if (analysisId.isBlank()) return
        val blocked = risk !in listOf("low", "unknown")
        val row = SavedAnalysis(analysisId, result, isMock, risk, savedAt,
            JSONArray(if (blocked) emptyList<String>() else guideSteps).toString(), guideNotice,
            if (blocked) 0 else guideIndex, !blocked && guideFinished, helpful)
        try { dao.save(row) } catch (e: Exception) {
            if (blocked) runCatching { dao.delete(row.id) }
            error = "ذخیره محلی انجام نشد. برای حفظ پیشرفت دوباره تلاش کن."
        }
    }
    fun openHistory() {
        if (historyBusy || chatBusy || guideBusy) return
        historyBusy = true; error = null
        viewModelScope.launch {
            try { historyRows = dao.list(); page = "history" }
            catch (e: Exception) { error = "خواندن تاریخچه ناموفق بود." }
            finally { historyBusy = false }
        }
    }
    fun restore(row: SavedAnalysis) {
        if (historyBusy) return
        analysisId = row.id; result = row.summary; isMock = row.isMock; risk = row.risk
        savedAt = row.savedAt; helpful = row.helpful; localOnly = true
        nextSteps = emptyList(); turns = emptyList(); question = ""; questionKey = ""
        guideSteps = runCatching { row.steps() }.getOrDefault(emptyList())
        guideNotice = row.guideNotice
        guideIndex = row.guideIndex.coerceIn(0, guideSteps.lastIndex.coerceAtLeast(0))
        guideFinished = guideSteps.isNotEmpty() && row.guideFinished
        error = null; page = "result"
    }
    fun removeHistory(id: String?) {
        if (historyBusy) return
        historyBusy = true; error = null
        viewModelScope.launch {
            try { if (id == null) dao.deleteAll() else dao.delete(id); historyRows = dao.list() }
            catch (e: Exception) { error = "حذف تاریخچه ناموفق بود." }
            finally { historyBusy = false }
        }
    }
    fun rate(value: Boolean) {
        if (historyBusy || analysisId.isBlank()) return
        historyBusy = true; error = null
        viewModelScope.launch {
            val previous = helpful
            try {
                helpful = value
                saveCurrent()
                if (error != null) helpful = previous
            } finally { historyBusy = false }
        }
    }
    fun openSources() {
        if (historyBusy || chatBusy || guideBusy) return
        historyBusy = true; error = null
        viewModelScope.launch {
            try {
                val data = withContext(Dispatchers.IO) { api.sources() }.getJSONArray("portals")
                sourceLinks = List(data.length()) { i ->
                    val entry = data.getJSONObject(i)
                    entry.getString("brand") to entry.getString("url")
                }
                page = "sources"
            } catch (e: Exception) { error = "دسترسی به فهرست منابع برقرار نشد." }
            finally { historyBusy = false }
        }
    }
    private var questionKey = ""
    private val api = ApiClient()
    var serverUrl by mutableStateOf(BuildConfig.BASE_URL); private set
    fun connect(url: String, invite: String) {
        if (historyBusy || chatBusy || guideBusy || page != "home") return
        error = null
        try {
            api.configure(url, invite)
            serverUrl = url.trim()
        } catch (e: Exception) {
            error = "آدرس باید HTTPS و با پایان /api/v1/ باشد. HTTP فقط برای آزمایش محلی بدون دعوت‌نامه مجاز است."
        }
    }
    fun editQuestion(value: String) {
        if (!chatBusy && value.length <= 500 && question != value) {
            question = value; questionKey = UUID.randomUUID().toString()
        }
    }
    fun ask() {
        val text = question.trim()
        if (text.isEmpty() || chatBusy || guideBusy || historyBusy || localOnly || analysisId.isEmpty() || turns.size >= 20) return
        if (questionKey.isEmpty()) questionKey = UUID.randomUUID().toString()
        val id = analysisId
        chatBusy = true; error = null
        viewModelScope.launch {
            try {
                val reply = withContext(Dispatchers.IO) { api.ask(id, text, questionKey) }
                if (analysisId == id) {
                    risk = reply.getString("risk")
                    turns = turns + (text to reply.getString("answer"))
                    if (risk == "high" || risk == "emergency") { nextSteps = emptyList(); guideSteps = emptyList(); guideFinished = false; guideIndex = 0 }
                    question = ""; questionKey = ""
                    saveCurrent()
                }
            } catch (e: Exception) {
                error = "ارسال پرسش ناموفق بود. دوباره تلاش کن."
            } finally { chatBusy = false }
        }
    }
    fun openGuide() {
        if (analysisId.isEmpty() || guideBusy || chatBusy || historyBusy || risk !in listOf("low","unknown")) return
        if (localOnly) { if (guideSteps.isNotEmpty()) page = "guide"; return }
        val id = analysisId
        guideBusy = true; error = null
        viewModelScope.launch {
            try {
                val reply = withContext(Dispatchers.IO) { api.guide(id) }
                if (analysisId == id) {
                    guideNotice = reply.getString("message")
                    val rows = reply.getJSONArray("steps")
                    val updated = List(rows.length()) { rows.getJSONObject(it).getString("text") }
                    if (guideSteps != updated) { guideIndex = 0; guideFinished = false }
                    guideSteps = updated
                    saveCurrent()
                    page = "guide"
                }
            } catch (e: Exception) { error = "دریافت آموزش ناموفق بود. دوباره تلاش کن." }
            finally { guideBusy = false }
        }
    }
    private fun updateProgress(change: () -> Unit) {
        if (historyBusy || guideSteps.isEmpty()) return
        historyBusy = true; error = null
        viewModelScope.launch {
            try { change(); saveCurrent() } finally { historyBusy = false }
        }
    }
    fun nextGuide() = updateProgress {
        if (guideIndex < guideSteps.lastIndex) guideIndex++ else guideFinished = true
    }
    fun previousGuide() = updateProgress { if (guideFinished) guideFinished = false else if (guideIndex > 0) guideIndex-- }
    private var key = ""
    fun go(next: String) {
        if (chatBusy || guideBusy || historyBusy) return
        error = null; page = next
        if (next == "home") {
            photo = null; result = ""; nextSteps = emptyList(); isMock = true
            analysisId = ""; risk = "unknown"; turns = emptyList(); question = ""; questionKey = ""
            guideSteps = emptyList(); guideNotice = ""; guideIndex = 0; guideFinished = false
            localOnly = false; helpful = null; savedAt = 0L
        }
    }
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
                analysisId = r.getString("analysis_id")
                risk = r.getJSONObject("safety").getString("level")
                isMock = r.getBoolean("is_mock")
                val array = r.optJSONArray("safe_next_steps")
                nextSteps = if (array == null) emptyList() else List(array.length()) { array.getString(it) }
                result = r.getJSONObject("device").getString("display_name") + "\n\n" + r.getString("summary") + "\n\n" + r.getJSONObject("safety").getString("message")
                savedAt = System.currentTimeMillis(); localOnly = false; helpful = null
                saveCurrent()
                page = "result"; photo = null
            } catch (e: Exception) { page = "preview"; error = when ((e as? ApiClient.ApiError)?.code) { 403 -> "کد دعوت معتبر نیست."; 429 -> "سقف مصرف یا تعداد درخواست‌ها پر شده است."; 401 -> "نشست منقضی شده؛ دوباره تلاش کن."; else -> "ارتباط یا پردازش ناموفق بود. آدرس سرور را بررسی کن." } }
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
    BackHandler(enabled = vm.page != "home" && vm.page != "intro") { if (vm.page != "busy") vm.go(if (vm.page in listOf("chat","guide","sources")) "result" else "home") }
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
                            Text("نسخه آزمایشی ۰.۵.۰ — اتصال آنلاین آزمایشی")
                            MainButton("شروع", { vm.go("home") })
                        }
                        "home" -> {
                            Text("امروز چه چیزی را می‌خواهی بشناسی؟", style = MaterialTheme.typography.headlineMedium)
                            Text("از یک وسیله عکس بگیر یا تصویر را از گالری انتخاب کن.")
                            MainButton("باز کردن دوربین", openCamera)
                            OutlinedButton(onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, modifier = Modifier.fillMaxWidth()) { Text("انتخاب از گالری") }
                            OutlinedButton(onClick = vm::openHistory, enabled = !vm.historyBusy, modifier = Modifier.fillMaxWidth()) { Text("تاریخچه دستگاه‌ها") }
                            ServerSettings(vm.serverUrl, vm::connect)
                            Text("حالت آزمایشی: فقط از تصاویر غیرحساس استفاده کن. نتیجه متنی به صورت محلی ذخیره می‌شود و می‌توان آن را حذف کرد.")
                        }
                        "preview" -> {
                            Text("آیا تصویر واضح است؟", style = MaterialTheme.typography.headlineSmall)
                            vm.photo?.let { bytes ->
                                val image = remember(bytes) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size).asImageBitmap() }
                                Image(image, "پیش‌نمایش عکس دستگاه", Modifier.fillMaxWidth().height(260.dp), contentScale = ContentScale.Fit)
                            }
                            Text("با تأیید، تصویر به سرور تنظیم‌شده ارسال می‌شود و در حالت فعال AI ممکن است به OpenAI منتقل شود. فقط عکس غیرحساس ارسال کن.")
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
                            if (vm.risk == "high" || vm.risk == "emergency") {
                                Text("راهنمای عملی مسدود است؛ اگر خطر فوری وجود دارد از محل خطر دور شوید و با خدمات اضطراری تماس بگیرید.", color = MaterialTheme.colorScheme.error)
                            }
                            ResultAudio(vm.result + "\n" + vm.nextSteps.joinToString("\n"))
                            if (vm.localOnly) Text("نسخه ذخیره‌شده آفلاین؛ برای گفت‌وگوی جدید دوباره عکس بگیر.")
                            else MainButton("پرسش از دستیار", { vm.go("chat") })
                            if (vm.guideBusy || vm.historyBusy) CircularProgressIndicator()
                            else if (vm.risk in listOf("low","unknown") && (!vm.localOnly || vm.guideSteps.isNotEmpty())) MainButton(if (vm.guideSteps.isEmpty()) "آموزش تعاملی" else "ادامه آموزش", vm::openGuide)
                            if (vm.risk in listOf("low","unknown")) OutlinedButton(onClick = vm::openSources, enabled = !vm.historyBusy && !vm.guideBusy) { Text("منابع رسمی سازندگان") }
                            Text("آیا نتیجه مفید بود؟ (فقط ذخیره روی گوشی)")
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { vm.rate(true) }, enabled = !vm.historyBusy && !vm.guideBusy) { Text(if (vm.helpful == true) "✓ مفید بود" else "مفید بود") }
                                OutlinedButton(onClick = { vm.rate(false) }, enabled = !vm.historyBusy && !vm.guideBusy) { Text(if (vm.helpful == false) "✓ مفید نبود" else "مفید نبود") }
                            }
                            OutlinedButton(onClick = { vm.go("home") }, enabled = !vm.guideBusy, modifier = Modifier.fillMaxWidth()) { Text("بازگشت به خانه") }
                        }
                        "history" -> HistoryScreen(vm)
                        "sources" -> {
                            Text("منابع رسمی سازندگان", style = MaterialTheme.typography.headlineSmall)
                            Text("پیوندهای عمومی بازار آمریکا؛ مدل و دفترچه اختصاصی دستگاه هنوز تأیید نشده است.")
                            vm.sourceLinks.forEach { (brand, url) ->
                                OutlinedButton(onClick = {
                                    val uri = Uri.parse(url)
                                    val allowed = setOf("www.bosch-home.com", "www.lg.com", "www.samsung.com")
                                    if (uri.scheme == "https" && uri.host in allowed && uri.userInfo == null && uri.port in listOf(-1,443)) {
                                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }.onFailure { vm.report("مرورگر در دسترس نیست.") }
                                    } else vm.report("نشانی منبع معتبر نیست.")
                                }, modifier = Modifier.fillMaxWidth()) { Text(brand + " — پشتیبانی رسمی") }
                            }
                            OutlinedButton(onClick = { vm.go("result") }) { Text("بازگشت") }
                        }
                        "chat" -> {
                            Text("دستیار دستگاه", style = MaterialTheme.typography.headlineSmall)
                            Text("پاسخ‌های محدود و قاعده‌محور؛ بدون آموزش عملی تأییدنشده.", style = MaterialTheme.typography.bodySmall)
                            Text(vm.result, style = MaterialTheme.typography.bodyMedium)
                            if (vm.turns.isEmpty()) {
                                Text("از مدل، دکمه‌ها یا کد خطا بپرس.")
                                listOf("مدل دستگاه چیست؟", "این دکمه چه کاربردی دارد؟", "معنی کد خطا چیست؟").forEach { sample ->
                                    OutlinedButton(onClick = { vm.editQuestion(sample) }, enabled = !vm.chatBusy) { Text(sample) }
                                }
                            }
                            vm.turns.forEach { (q, a) ->
                                Card(modifier = Modifier.fillMaxWidth()) {
                                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text("شما: " + q, color = MaterialTheme.colorScheme.primary)
                                        Text("دستیار: " + a)
                                    }
                                }
                            }
                            if (vm.turns.isNotEmpty()) key(vm.turns.size) { ResultAudio(vm.turns.last().second) }
                            OutlinedTextField(value = vm.question, onValueChange = vm::editQuestion,
                                label = { Text("پرسش تکمیلی") }, modifier = Modifier.fillMaxWidth(),
                                enabled = !vm.chatBusy, maxLines = 4,
                                supportingText = { Text(vm.question.length.toString() + "/500") })
                            if (vm.chatBusy) CircularProgressIndicator()
                            Button(onClick = vm::ask, enabled = !vm.chatBusy && vm.question.isNotBlank() && vm.turns.size < 20, modifier = Modifier.fillMaxWidth()) { Text("ارسال پرسش") }
                            if (vm.turns.size >= 20) Text("سقف این گفت‌وگو به پایان رسید. در صورت خطر فوری از محل خطر دور شوید و با خدمات اضطراری تماس بگیرید.")
                            OutlinedButton(onClick = { vm.go("result") }, enabled = !vm.chatBusy) { Text("بازگشت به نتیجه") }
                        }
                        "guide" -> {
                            Text("آموزش تعاملی", style = MaterialTheme.typography.headlineSmall)
                            Text(vm.guideNotice)
                            if (vm.guideFinished) {
                                Text("مرور راهنمای عمومی پایان یافت.")
                                MainButton("بازگشت به نتیجه", { vm.go("result") })
                                OutlinedButton(onClick = vm::previousGuide) { Text("مرور مرحله آخر") }
                            } else if (vm.guideSteps.isNotEmpty()) {
                                Text("مرحله " + (vm.guideIndex + 1) + " از " + vm.guideSteps.size)
                                LinearProgressIndicator(progress = { (vm.guideIndex + 1).toFloat() / vm.guideSteps.size }, modifier = Modifier.fillMaxWidth())
                                Card(Modifier.fillMaxWidth()) { Text(vm.guideSteps[vm.guideIndex], Modifier.padding(20.dp), style = MaterialTheme.typography.titleMedium) }
                                key(vm.guideIndex) { ResultAudio(vm.guideSteps[vm.guideIndex]) }
                                MainButton(if (vm.guideIndex == vm.guideSteps.lastIndex) "پایان مرور" else "مرحله بعد", vm::nextGuide)
                                OutlinedButton(onClick = vm::previousGuide, enabled = vm.guideIndex > 0 && !vm.historyBusy) { Text("مرحله قبل") }
                            }
                            if (!vm.guideFinished) OutlinedButton(onClick = { vm.go("result") }) { Text("بازگشت به نتیجه") }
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

@Composable private fun HistoryScreen(vm: EyeViewModel) {
    var confirm by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<String?>(null) }
    Text("تاریخچه دستگاه‌ها", style = MaterialTheme.typography.headlineSmall)
    Text("فقط نتیجه متنی، پیشرفت و بازخورد در گوشی ذخیره می‌شود. حذف اینجا به سرور ارسال نمی‌شود.")
    if (vm.historyBusy) CircularProgressIndicator()
    if (vm.historyRows.isEmpty()) Text("هنوز سابقه‌ای وجود ندارد.")
    vm.historyRows.forEach { row ->
        key(row.id) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(row.summary.lineSequence().firstOrNull().orEmpty(), style = MaterialTheme.typography.titleMedium)
                    Text(if (row.isMock) "نمونه آزمایشی" else "شناسایی احتمالی")
                    Text(java.text.DateFormat.getDateTimeInstance().format(java.util.Date(row.savedAt)), style = MaterialTheme.typography.bodySmall)
                    if (row.risk in listOf("high","emergency")) Text("راهنما مسدود است", color = MaterialTheme.colorScheme.error)
                    else if (row.guideFinished) Text("آموزش مرور شده است")
                    else if (row.guideJson != "[]") Text("مرحله ذخیره‌شده: " + (row.guideIndex + 1))
                    if (row.helpful != null) Text(if (row.helpful) "بازخورد: مفید بود" else "بازخورد: مفید نبود")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { vm.restore(row) }, enabled = !vm.historyBusy) { Text("مشاهده") }
                        OutlinedButton(onClick = { selected = row.id; confirm = true }, enabled = !vm.historyBusy) { Text("حذف") }
                    }
                }
            }
        }
    }
    if (vm.historyRows.isNotEmpty()) OutlinedButton(onClick = { selected = null; confirm = true }, enabled = !vm.historyBusy) { Text("حذف همه سوابق محلی") }
    OutlinedButton(onClick = { vm.go("home") }, enabled = !vm.historyBusy) { Text("بازگشت به خانه") }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text("حذف سابقه محلی؟") },
        text = { Text("این عمل قابل بازگشت نیست و فقط اطلاعات روی همین گوشی را حذف می‌کند.") },
        confirmButton = { TextButton(onClick = { confirm = false; vm.removeHistory(selected) }) { Text("حذف") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("انصراف") } })
}

@Composable private fun ServerSettings(current: String, connect: (String,String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    var url by remember(current) { mutableStateOf(current) }
    var code by remember { mutableStateOf("") }
    Text("سرور: " + current, style = MaterialTheme.typography.bodySmall)
    OutlinedButton(onClick = { expanded = !expanded }) { Text("تنظیم اتصال آنلاین") }
    if (expanded) {
        OutlinedTextField(value = url, onValueChange = { if (it.length <= 250) url = it },
            label = { Text("آدرس HTTPS سرور") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = code, onValueChange = { if (it.length <= 256) code = it },
            label = { Text("کد دعوت آزمایشی") }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth())
        Text("کد دعوت و آدرس تنظیم‌شده فقط در حافظه نشست می‌مانند. این دکمه اتصال را تنظیم می‌کند؛ آزمون شبکه هنگام ارسال عکس انجام می‌شود.", style = MaterialTheme.typography.bodySmall)
        Button(onClick = { connect(url, code); code = "" }, modifier = Modifier.fillMaxWidth()) { Text("اعمال تنظیمات") }
    }
}
