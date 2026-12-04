package com.cortex.glasses

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings as SysSettings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    private val notifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        GlassesService.start(this)
        setContent {
            CortexTheme {
                Surface(Modifier.fillMaxSize(), color = Color.Black) { CortexApp() }
            }
        }
    }
}


private val Silver = Color(0xFFC9D1D9)
private val CardBg = Color(0xFF15181C)
private val OkGreen = Color(0xFF4ADE80)
private val WarnYellow = Color(0xFFFBBF24)
private val BadRed = Color(0xFFF87171)
private const val GLASSES_ONLINE_MS = 150_000L

@Composable
fun CortexTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Silver,
            onPrimary = Color.Black,
            secondary = Silver,
            background = Color.Black,
            onBackground = Color.White,
            surface = CardBg,
            onSurface = Color.White
        ),
        content = content
    )
}


@Composable
fun Logo(logoHeight: Dp = 170.dp) {
    Image(
        painter = painterResource(R.drawable.logo),
        contentDescription = "Cortex, AI Vision Systems",
        modifier = Modifier.fillMaxWidth().height(logoHeight),
        contentScale = ContentScale.Fit
    )
}

@Composable
fun Title(text: String) {
    Text(
        text,
        fontSize = 24.sp,
        fontWeight = FontWeight.Bold,
        color = Color.White,
        modifier = Modifier.semantics { heading() }
    )
}

@Composable
fun Body(text: String, color: Color = Color(0xFFD1D5DB)) {
    Text(text, fontSize = 18.sp, lineHeight = 26.sp, color = color)
}

@Composable
fun BigButton(text: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp),
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Silver, contentColor = Color.Black)
    ) { Text(text, fontSize = 19.sp, fontWeight = FontWeight.SemiBold) }
}

@Composable
fun SecondaryButton(text: String, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
        shape = RoundedCornerShape(16.dp)
    ) { Text(text, fontSize = 17.sp, color = Silver) }
}

@Composable
fun InfoCard(content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = CardBg)
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { content() }
    }
}

@Composable
fun StatusRow(label: String, value: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(14.dp).background(color, CircleShape))
        Spacer(Modifier.width(12.dp))
        Column {
            Text(label, fontSize = 14.sp, color = Color(0xFF9CA3AF))
            Text(value, fontSize = 18.sp, color = Color.White, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
fun rememberNow(): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(3000)
            now = System.currentTimeMillis()
        }
    }
    return now
}

fun toast(ctx: Context, msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()

fun openHotspotSettings(ctx: Context) {
    val candidates = listOf(
        Intent().setClassName("com.android.settings", "com.android.settings.TetherSettings"),
        Intent().setClassName("com.android.settings", "com.android.settings.Settings\$TetherSettingsActivity"),
        Intent(SysSettings.ACTION_WIRELESS_SETTINGS),
        Intent(SysSettings.ACTION_SETTINGS)
    )
    for (i in candidates) {
        try {
            ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        } catch (_: Exception) {
        }
    }
}

fun openTtsSettings(ctx: Context) {
    try {
        ctx.startActivity(Intent("com.android.settings.TTS_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: Exception) {
        openUrl(ctx, "market://details?id=com.google.android.tts")
    }
}

fun openUrl(ctx: Context, url: String) {
    try {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: Exception) {
    }
}

fun isIgnoringBattery(ctx: Context): Boolean {
    val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
    return pm.isIgnoringBatteryOptimizations(ctx.packageName)
}

fun requestIgnoreBattery(ctx: Context) {
    try {
        ctx.startActivity(
            Intent(SysSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + ctx.packageName))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    } catch (_: Exception) {
        try {
            ctx.startActivity(Intent(SysSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
        }
    }
}


class SyncUi {
    var running by mutableStateOf(false)
    var progress by mutableStateOf(0f)
    var current by mutableStateOf("")
    var result by mutableStateOf<CloudSync.Result?>(null)
}

fun startSync(scope: CoroutineScope, ctx: Context, ui: SyncUi, force: Boolean) {
    if (ui.running) return
    ui.running = true
    ui.result = null
    ui.progress = 0f
    scope.launch {
        val r = withContext(Dispatchers.IO) {
            CloudSync(ctx).sync(force) { done, total, name ->
                ui.progress = if (total == 0) 1f else done.toFloat() / total
                ui.current = name
            }
        }
        ui.result = r
        ui.running = false
    }
}


@Composable
fun HotspotInstructions() {
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current
    InfoCard {
        Title("Точка доступу для окулярів")
        Body(
            "Окуляри виходять в інтернет через ваш телефон. Android не дозволяє програмам " +
                "самостійно змінювати точку доступу, тому зробіть це один раз:"
        )
        listOf("Назва мережі" to BuildConfig.HOTSPOT_SSID, "Пароль" to BuildConfig.HOTSPOT_PASSWORD)
            .forEach { (label, value) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(label, fontSize = 14.sp, color = Color(0xFF9CA3AF))
                        Text(value, fontSize = 20.sp, color = Color.White, fontWeight = FontWeight.Bold)
                    }
                    TextButton(onClick = {
                        clipboard.setText(AnnotatedString(value))
                        toast(ctx, "$label скопійовано")
                    }) { Text("Копіювати", color = Silver, fontSize = 16.sp) }
                }
            }
        Body(
            "• Захист: WPA2-Personal\n" +
                "• Діапазон: 2,4 ГГц (обов'язково, окуляри не бачать 5 ГГц)\n" +
                "• Вимкніть «Автоматично вимикати точку доступу»\n" +
                "• Увімкніть мобільний інтернет"
        )
        BigButton("Відкрити налаштування точки доступу") { openHotspotSettings(ctx) }
    }
}


@Composable
fun CortexApp() {
    val ctx = LocalContext.current
    val settings = remember { AppSettings(ctx) }
    var setupDone by remember { mutableStateOf(settings.setupDone) }
    if (setupDone) {
        HomeScreen(settings)
    } else {
        SetupWizard {
            settings.setupDone = true
            setupDone = true
        }
    }
}

@Composable
fun SetupWizard(onFinish: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var step by rememberSaveable { mutableIntStateOf(0) }
    val sync = remember { SyncUi() }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        Logo()
        if (step > 0) Text("Крок $step з 3", color = Color(0xFF9CA3AF), fontSize = 16.sp)
        when (step) {
            0 -> {
                Title("Вітаємо!")
                Body(
                    "Ця програма - «мозок» ваших окулярів Cortex. Вона розпізнає текст, людей і предмети " +
                        "та відповідає голосом прямо в окуляри. Налаштування займе кілька хвилин."
                )
                BigButton("Почати налаштування") { step = 1 }
            }
            1 -> {
                LaunchedEffect(Unit) { if (sync.result == null) startSync(scope, ctx, sync, true) }
                Title("Завантаження файлів")
                val r = sync.result
                when {
                    sync.running || r == null -> {
                        Body("Завантажую файли з сервера Cortex…")
                        LinearProgressIndicator(progress = { sync.progress }, modifier = Modifier.fillMaxWidth())
                        if (sync.current.isNotEmpty()) Body(sync.current, Color(0xFF9CA3AF))
                    }
                    r.ok -> {
                        Body("✅ ${r.message}", OkGreen)
                        BigButton("Далі") { step = 2 }
                    }
                    else -> {
                        Body("❌ ${r.message}", BadRed)
                        BigButton("Спробувати ще раз") { startSync(scope, ctx, sync, true) }
                        SecondaryButton("Пропустити") { step = 2 }
                    }
                }
            }
            2 -> {
                HotspotInstructions()
                BigButton("Готово, точку доступу увімкнено") { step = 3 }
            }
            else -> {
                val lastSeen by ServerState.lastSeen.collectAsState()
                val now = rememberNow()
                Title("Увімкніть окуляри")
                if (lastSeen > 0 && now - lastSeen < GLASSES_ONLINE_MS) {
                    Body("✅ Окуляри підключено! Можна користуватися.", OkGreen)
                    BigButton("Завершити") { onFinish() }
                } else {
                    Body(
                        "Увімкніть окуляри перемикачем. Вони самі підключаться до точки доступу " +
                            "«${BuildConfig.HOTSPOT_SSID}» і привітаються голосом."
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(color = Silver, modifier = Modifier.size(28.dp))
                        Spacer(Modifier.width(14.dp))
                        Body("Чекаю на окуляри…")
                    }
                    SecondaryButton("Назад до точки доступу") { step = 2 }
                    TextButton(onClick = onFinish) { Text("Завершити без перевірки", color = Color(0xFF9CA3AF)) }
                }
            }
        }
    }
}


@Composable
fun HomeScreen(settings: AppSettings) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val sync = remember { SyncUi() }
    val running by ServerState.running.collectAsState()
    val serverError by ServerState.serverError.collectAsState()
    val lastSeen by ServerState.lastSeen.collectAsState()
    val glassesIp by ServerState.glassesIp.collectAsState()
    val events by ServerState.events.collectAsState()
    val ukrainian by ServerState.ttsUkrainian.collectAsState()
    val now = rememberNow()
    var dialog by remember { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) { startSync(scope, ctx, sync, false) }

    @Suppress("UNUSED_VARIABLE") val r = refresh
    val hasKey = settings.geminiApiKey.isNotEmpty() || settings.aiProviders.isNotEmpty()
    val hasRelative = settings.telegramBotToken.isNotEmpty() && settings.telegramChatId.isNotEmpty()
    val online = lastSeen > 0 && now - lastSeen < GLASSES_ONLINE_MS
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Logo(140.dp)

        InfoCard {
            StatusRow(
                "Окуляри",
                if (online) "Підключено ($glassesIp)" else "Не підключено",
                if (online) OkGreen else WarnYellow
            )
            StatusRow(
                "Програма",
                when {
                    serverError != null -> serverError ?: ""
                    running -> "Працює"
                    else -> "Запускається…"
                },
                if (serverError != null) BadRed else if (running) OkGreen else WarnYellow
            )
            val res = sync.result
            StatusRow(
                "Файли з сервера",
                when {
                    sync.running -> "Перевіряю оновлення…"
                    res != null && !res.ok -> "Не вдалося оновити"
                    settings.lastSyncAt > 0 -> "Актуальні (версія ${settings.syncedVersion})"
                    else -> "Не завантажено"
                },
                if (res != null && !res.ok) WarnYellow else OkGreen
            )
        }

        if (!hasKey) InfoCard {
            Body("⚠️ Немає ключа штучного інтелекту. Оновіть файли з сервера або введіть ключ у налаштуваннях.", WarnYellow)
        }
        if (!ukrainian) InfoCard {
            Body("⚠️ На телефоні не встановлено український голос. Окуляри можуть говорити неправильно.", WarnYellow)
            SecondaryButton("Встановити український голос") { openTtsSettings(ctx) }
        }
        if (!isIgnoringBattery(ctx)) InfoCard {
            Body("Щоб окуляри працювали з вимкненим екраном, дозвольте програмі працювати у фоні.")
            SecondaryButton("Дозволити роботу у фоні") { requestIgnoreBattery(ctx) }
        }
        if (!hasRelative) InfoCard {
            Body("Функція «Повідомлення родичу» ще не налаштована. Вкажіть Telegram родича в налаштуваннях.")
        }

        BigButton("Точка доступу") { dialog = "hotspot" }
        SecondaryButton("Знайомі люди") { dialog = "people" }
        SecondaryButton(if (sync.running) "Оновлюю…" else "Оновити файли з сервера") { startSync(scope, ctx, sync, true) }
        SecondaryButton("Налаштування") { dialog = "settings" }

        if (events.isNotEmpty()) {
            InfoCard {
                Title("Останні дії")
                events.take(20).forEach { e ->
                    Text("${timeFmt.format(Date(e.time))}  ${e.text}", color = Color(0xFFD1D5DB), fontSize = 15.sp)
                    HorizontalDivider(color = Color(0xFF262A30))
                }
            }
        }
        Text("Cortex ${BuildConfig.VERSION_NAME}", color = Color(0xFF6B7280), fontSize = 13.sp)
    }

    when (dialog) {
        "hotspot" -> AlertDialog(
            onDismissRequest = { dialog = "" },
            confirmButton = { TextButton(onClick = { dialog = "" }) { Text("Закрити", color = Silver) } },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) { HotspotInstructions() } },
            containerColor = Color.Black
        )
        "people" -> PeopleDialog { dialog = "" }
        "settings" -> SettingsDialog(settings) {
            dialog = ""
            refresh++
        }
    }
}

@Composable
fun PeopleDialog(onClose: () -> Unit) {
    val ctx = LocalContext.current
    val store = remember { PeopleStore(ctx) }
    val people = remember { mutableStateListOf<String>().apply { addAll(store.list()) } }
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(onClick = onClose) { Text("Закрити", color = Silver) } },
        title = { Text("Знайомі люди") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Body("Щоб додати людину, натисніть кнопку окулярів і скажіть: «Запам'ятай, це Олена».")
                if (people.isEmpty()) Body("Поки що нікого немає.", Color(0xFF9CA3AF))
                people.toList().forEach { name ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(name, fontSize = 18.sp, modifier = Modifier.weight(1f))
                        TextButton(onClick = {
                            store.remove(name)
                            people.remove(name)
                        }) { Text("Видалити", color = BadRed) }
                    }
                }
            }
        }
    )
}

@Composable
fun SettingsDialog(settings: AppSettings, onClose: () -> Unit) {
    var tgChat by remember { mutableStateOf(settings.getLocal(AppSettings.KEY_TG_CHAT)) }
    var tgToken by remember { mutableStateOf(settings.getLocal(AppSettings.KEY_TG_TOKEN)) }
    var geminiKey by remember { mutableStateOf(settings.getLocal(AppSettings.KEY_GEMINI_KEY)) }
    var model by remember { mutableStateOf(settings.getLocal(AppSettings.KEY_GEMINI_MODEL)) }
    var manifest by remember { mutableStateOf(settings.manifestUrl) }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Налаштування") },
        confirmButton = {
            TextButton(onClick = {
                settings.setLocal(AppSettings.KEY_TG_CHAT, tgChat)
                settings.setLocal(AppSettings.KEY_TG_TOKEN, tgToken)
                settings.setLocal(AppSettings.KEY_GEMINI_KEY, geminiKey)
                settings.setLocal(AppSettings.KEY_GEMINI_MODEL, model)
                settings.manifestUrl = manifest
                onClose()
            }) { Text("Зберегти", color = Silver) }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Скасувати", color = Color(0xFF9CA3AF)) } },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Родич (Telegram)", fontWeight = FontWeight.Bold)
                Field("Chat ID родича", tgChat, if (settings.telegramChatId.isNotEmpty()) "задано з сервера" else "наприклад 123456789") { tgChat = it }
                Field("Токен Telegram-бота", tgToken, if (settings.telegramBotToken.isNotEmpty()) "задано з сервера" else "необов'язково", true) { tgToken = it }
                Text("Штучний інтелект", fontWeight = FontWeight.Bold)
                Field("Ключ Gemini API", geminiKey, if (settings.geminiApiKey.isNotEmpty()) "задано з сервера" else "AIza…", true) { geminiKey = it }
                Field("Модель Gemini", model, settings.geminiModel) { model = it }
                Text("Сервер файлів", fontWeight = FontWeight.Bold)
                Field("Адреса manifest.json", manifest, BuildConfig.CLOUD_MANIFEST_URL) { manifest = it }
                Text("Порожні поля = значення з сервера Google Cloud.", color = Color(0xFF9CA3AF), fontSize = 13.sp)
            }
        }
    )
}

@Composable
fun Field(label: String, value: String, hint: String, secret: Boolean = false, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        placeholder = { Text(hint, color = Color(0xFF6B7280)) },
        singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        modifier = Modifier.fillMaxWidth()
    )
}
