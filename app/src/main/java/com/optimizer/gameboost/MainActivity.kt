package com.optimizer.gameboost

import android.app.AppOpsManager
import android.content.ComponentCallbacks2
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.util.Log
import android.util.LruCache
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.optimizer.gameboost.data.GameProfilePreset
import com.optimizer.gameboost.data.RefreshRateMode
import com.optimizer.gameboost.data.SettingsStore
import com.optimizer.gameboost.data.ProfileRepositoryImpl
import com.optimizer.gameboost.data.profileDataStore
import kotlinx.coroutines.flow.map
import com.optimizer.gameboost.engine.DeviceCapabilities
import com.optimizer.gameboost.engine.ProfileEngineImpl
import com.optimizer.gameboost.engine.Telemetry
import com.optimizer.gameboost.engine.TelemetryProviderImpl
import com.optimizer.gameboost.monitor.GameMonitorService
import com.optimizer.gameboost.shizuku.MiuiDiagnostics
import com.optimizer.gameboost.shizuku.MiuiDiagnosticValue
import com.optimizer.gameboost.shizuku.ShizukuShell
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import rikka.shizuku.Shizuku

class MainActivity : ComponentActivity() {
    private companion object {
        const val SHIZUKU_REQUEST_CODE = 1001
        const val LOG_TAG = "GameBoost"
        val GAME_OPTIONS = listOf(
            "com.dts.freefireth" to "Free Fire",
            "com.garena.ffvn" to "Free Fire VN",
            "com.nexon.bluearchive" to "Blue Archive",
            "com.garena.game.kgvn" to "Liên Quân Mobile"
        )
        private val RESTRICTABLE_APPS = listOf(
            "com.ss.android.ugc.trill" to "TikTok",
            "com.facebook.katana" to "Facebook",
            "com.instagram.android" to "Instagram",
            "com.lemon.lvoverseas" to "CapCut",
            "com.shopee.vn" to "Shopee"
        )
    }

    private lateinit var settings: SettingsStore
    private val engine by lazy { GameMonitorService.sharedEngine(this) }

    private var shizukuReady by mutableStateOf(false)
    private var status by mutableStateOf("Đang kiểm tra Shizuku…")
    private var temperature by mutableStateOf("—")
    private var batteryPct by mutableStateOf("—")
    private var ram by mutableStateOf("—")
    private var ramUsedPercent by mutableStateOf<Int?>(null)
    private var ramUsedDetail by mutableStateOf("—")
    private var jankyFrames by mutableStateOf("—")
    private var usageGranted by mutableStateOf(false)
    private var notifGranted by mutableStateOf(true)
    private var selectedGame by mutableStateOf(SettingsStore.DEFAULT_GAME)
    private var customGames by mutableStateOf<Set<String>>(emptySet())
    private var removedGames by mutableStateOf<Set<String>>(emptySet())
    private var installedApps by mutableStateOf<List<Pair<String, String>>>(emptyList())
    private var appLabels by mutableStateOf<Map<String, String>>(emptyMap())
    private var showAppPicker by mutableStateOf(false)
    private var showBackgroundPicker by mutableStateOf(false)
    private var showCustomHzDialog by mutableStateOf(false)
    private var loadingApps by mutableStateOf(false)
    private val iconCache = LruCache<String, ImageBitmap>(24)
    private var dndEnabled by mutableStateOf(true)
    private var forceStopEnabled by mutableStateOf(true)
    private var autoDetectEnabled by mutableStateOf(false)
    private var autoDetectLoaded by mutableStateOf(false)
    private var restrictedApps by mutableStateOf<Set<String>>(emptySet())
    private var heavyRamSuggestions by mutableStateOf<List<Pair<String, Int>>>(emptyList())
    private var gameDownscales by mutableStateOf<Map<String, String>>(emptyMap())
    private var gamePresets by mutableStateOf<Map<String, GameProfilePreset>>(emptyMap())
    private var supportedRefreshRates by mutableStateOf<List<Int>>(listOf(60))
    private var snapshotCount by mutableStateOf(0)
    private var compiling by mutableStateOf(false)
    private var realZenMode by mutableStateOf<Int?>(null)
    private var realDownscale by mutableStateOf("không xác định")
    private var miuiReport by mutableStateOf<String?>(null)
    private var diagnosing by mutableStateOf(false)
    private var profileBusy by mutableStateOf(false)

    /** Đặt true trong lúc rollback để collector autoDetect không startMonitor() lại sau stopService. */
    @Volatile private var rollingBack = false

    private lateinit var profileRepo: ProfileRepositoryImpl
    private val telemetryProvider by lazy { TelemetryProviderImpl(applicationContext, engine) }

    private val permissionListener = Shizuku.OnRequestPermissionResultListener { _, result ->
        refreshShizuku()
        status = if (result == PackageManager.PERMISSION_GRANTED) "Shizuku đã sẵn sàng" else "Chưa cấp quyền Shizuku"
    }

    private val notifLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        notifGranted = granted
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        settings = SettingsStore(this)
        profileRepo = ProfileRepositoryImpl(applicationContext)
        supportedRefreshRates = ProfileEngineImpl.readSupportedRefreshRates(this)
        Shizuku.addRequestPermissionResultListener(permissionListener)
        refreshShizuku()
        refreshPermissions()

        lifecycleScope.launch { settings.selectedGameFlow.collect { selectedGame = it } }
        lifecycleScope.launch { settings.customGamesFlow.collect { customGames = it } }
        lifecycleScope.launch { settings.removedGamesFlow.collect { removedGames = it } }
        lifecycleScope.launch { settings.dndEnabledFlow.distinctUntilChanged().collect { dndEnabled = it } }
        lifecycleScope.launch { settings.forceStopEnabledFlow.distinctUntilChanged().collect { forceStopEnabled = it } }
        lifecycleScope.launch { settings.gameDownscalesFlow.distinctUntilChanged().collect { gameDownscales = it } }
        lifecycleScope.launch { settings.gamePresetsFlow.distinctUntilChanged().collect { gamePresets = it } }
        lifecycleScope.launch {
            profileRepo.restrictList().distinctUntilChanged().collect { restrictedApps = it }
        }
        // Theo dõi Snapshot thật do ProfileEngineImpl lưu qua ProfileRepositoryImpl (profileDataStore).
        lifecycleScope.launch {
            applicationContext.profileDataStore.data
                .catch { if (it is CancellationException) throw it; emit(androidx.datastore.preferences.core.emptyPreferences()) }
                .map { runCatching { profileRepo.loadSnapshot()?.apps?.size ?: 0 }.getOrDefault(0) }
                .distinctUntilChanged()
                .collect { snapshotCount = it }
        }
        // Chỉ khởi động service khi autoDetect đã đọc xong từ DataStore và là true;
        // chỉ gọi stopService khi thật sự chuyển từ true -> false (tránh gọi stopService ngay sau startForegroundService gây FGS crash).
        lifecycleScope.launch {
            var previous: Boolean? = null
            settings.autoDetectEnabledFlow.distinctUntilChanged().collect { enabled ->
                autoDetectEnabled = enabled
                autoDetectLoaded = true
                val turnedOn = enabled && previous != true
                val turnedOff = !enabled && previous == true
                previous = enabled
                if (turnedOn && !rollingBack) {
                    if (usageGranted) startMonitor()
                    else status = "Cần cấp Usage Access để tự nhận diện game"
                } else if (turnedOff) {
                    GameMonitorService.stop(this@MainActivity)
                }
            }
        }
        // Telemetry chỉ chạy khi Activity ở trạng thái STARTED; tự dừng khi app vào nền.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                telemetryProvider.observe().collect { applyTelemetry(it) }
            }
        }

        setContent {
            val capabilities = remember { DeviceCapabilities.current() }
            val activeGame by engine.activeGame.collectAsStateWithLifecycle()
            val profileEnabled by engine.isGaming.collectAsStateWithLifecycle()
            val recentLogs by engine.logs.collectAsStateWithLifecycle()
            var showSettings by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
            androidx.activity.compose.BackHandler(enabled = showSettings) { showSettings = false }
            val crimsonPrimary = Color(0xFFD9163B)
            val crimsonDeep = Color(0xFFBE123C)
            val crimsonBright = Color(0xFFFB7185)
            val crimsonBg = Color(0xFF121215)
            val crimsonSurface = Color(0xFF1A1A1F)
            val crimsonSurface2 = Color(0xFF23232A)
            val crimsonBorder = Color(0xFF2B2B34)
            val crimsonText = Color(0xFFF4F4F6)
            val crimsonMuted = Color(0xFFA1A1AA)
            val okGreen = Color(0xFF34D399)
            val colors = androidx.compose.material3.darkColorScheme(
                primary = crimsonDeep,
                onPrimary = Color.White,
                secondary = crimsonBright,
                onSecondary = Color.White,
                background = crimsonBg,
                onBackground = crimsonText,
                surface = crimsonSurface,
                onSurface = crimsonText,
                surfaceVariant = crimsonSurface2,
                onSurfaceVariant = crimsonMuted,
                outline = crimsonBorder,
                error = Color(0xFFFB7185)
            )
            MaterialTheme(colorScheme = colors) {
                if (showAppPicker) {
                    AppPickerDialog(
                        title = "Chọn ứng dụng để boost",
                        apps = installedApps.filter { (pkg, _) -> pkg !in customGames && (pkg in removedGames || GAME_OPTIONS.none { it.first == pkg }) },
                        loading = loadingApps,
                        onDismiss = {
                            showAppPicker = false
                            installedApps = emptyList()
                        },
                        onSelect = { pkg ->
                            val pickedLabel = installedApps.firstOrNull { it.first == pkg }?.second
                            if (pickedLabel != null) appLabels = appLabels + (pkg to pickedLabel)
                            showAppPicker = false
                            installedApps = emptyList()
                            selectedGame = pkg
                            lifecycleScope.launch { settings.addCustomGame(pkg); refreshSystemState() }
                        }
                    )
                }
                if (showBackgroundPicker) {
                    val trackedGamePkgs = (GAME_OPTIONS.map { it.first }.filter { it !in removedGames } + customGames).toSet()
                    MultiAppPickerDialog(
                        title = "Chọn ứng dụng nền",
                        apps = installedApps.filter { (pkg, _) -> pkg !in restrictedApps && pkg !in trackedGamePkgs },
                        loading = loadingApps,
                        onDismiss = {
                            showBackgroundPicker = false
                            installedApps = emptyList()
                        },
                        onConfirm = { selectedPkgs ->
                            val newLabels = installedApps.filter { it.first in selectedPkgs }.toMap()
                            if (newLabels.isNotEmpty()) appLabels = appLabels + newLabels
                            showBackgroundPicker = false
                            installedApps = emptyList()
                            if (selectedPkgs.isNotEmpty()) {
                                updateRestrictedApps(restrictedApps + selectedPkgs)
                            }
                        }
                    )
                }
                if (showCustomHzDialog && selectedGame.isNotBlank()) {
                    CustomHzDialog(
                        currentMode = gamePresets[selectedGame]?.refreshRateMode ?: GameProfilePreset.REFRESH_DEFAULT,
                        supportedRates = supportedRefreshRates,
                        onDismiss = { showCustomHzDialog = false },
                        onConfirm = { hz ->
                            showCustomHzDialog = false
                            updatePreset(selectedGame) { it.copy(refreshRateMode = hz.toString()) }
                        }
                    )
                }
                LaunchedEffect(customGames, restrictedApps, selectedGame) {
                    loadDisplayedAppLabels((customGames + restrictedApps + selectedGame).filter { it.isNotBlank() }.toSet())
                }
                Surface(Modifier.fillMaxSize(), color = colors.background) {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .background(crimsonBg)
                            .verticalScroll(rememberScrollState())
                            .windowInsetsPadding(WindowInsets.safeDrawing)
                            .padding(horizontal = 16.dp, vertical = 16.dp),
                        horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Column(Modifier.fillMaxWidth().widthIn(max = 700.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            if (showSettings) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Box(
                                        modifier = Modifier
                                            .size(38.dp)
                                            .clip(RoundedCornerShape(11.dp))
                                            .background(crimsonSurface2)
                                            .border(1.dp, crimsonBorder, RoundedCornerShape(11.dp))
                                            .clickable { showSettings = false },
                                        contentAlignment = androidx.compose.ui.Alignment.Center
                                    ) {
                                        Text("‹", style = MaterialTheme.typography.headlineSmall, color = Color.White)
                                    }
                                    Text("●  CÀI ĐẶT CƠ KHÍ", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.5.sp, color = crimsonBright)
                                }
                                MechaCard {
                                    Text("TỰ ĐỘNG HÓA", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.4.sp, color = crimsonBright)
                                    SettingSwitch("Tự nhận diện game", "Dùng Usage Access để theo dõi game đang mở", autoDetectEnabled) { enabled ->
                                        lifecycleScope.launch { settings.setAutoDetectEnabled(enabled) }
                                    }
                                    SettingSwitch("Không làm phiền (Chặn thông báo nổi)", "Bật DND ưu tiên & tắt pop-up thông báo nổi (giữ nguyên tiếng game)", dndEnabled) { enabled ->
                                        lifecycleScope.launch { settings.setDndEnabled(enabled) }
                                    }
                                    SettingSwitch("Đóng hẳn app nền khi vào game", "Bật: đóng hẳn (am force-stop) · Tắt: xả RAM nhẹ (am kill + trim)", forceStopEnabled) { enabled ->
                                        lifecycleScope.launch { settings.setForceStopEnabled(enabled) }
                                    }
                                    if (!usageGranted) OutlinedButton(onClick = ::openUsageAccess, border = BorderStroke(1.dp, crimsonBorder)) { Text("Cấp Usage Access") }
                                    if (!notifGranted) OutlinedButton(onClick = { notifLauncher.launch(NOTIFICATION_PERMISSION) }, border = BorderStroke(1.dp, crimsonBorder)) { Text("Cấp quyền thông báo") }
                                }
                                MechaCard {
                                    Text("ỨNG DỤNG NỀN", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.4.sp, color = crimsonBright)
                                    Text("Các ứng dụng trong danh sách sẽ bị hạn chế trong phiên chơi tiếp theo. Ứng dụng được bảo vệ không thể chọn.", style = MaterialTheme.typography.bodySmall, color = crimsonMuted)
                                    OutlinedButton(onClick = { showBackgroundPicker = true; loadInstalledApps() }, modifier = Modifier.fillMaxWidth(), border = BorderStroke(1.dp, crimsonBorder)) {
                                        Text("＋  Thêm ứng dụng nền", color = crimsonText)
                                    }
                                    if (heavyRamSuggestions.isNotEmpty()) {
                                        Text(
                                            "ĐANG NGỐN RAM NGOÀI DANH SÁCH (CHẠM ĐỂ THÊM)",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = crimsonBright
                                        )
                                        Row(
                                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            heavyRamSuggestions.forEach { (pkg, mb) ->
                                                FilterChip(
                                                    selected = false,
                                                    onClick = {
                                                        updateRestrictedApps(restrictedApps + pkg)
                                                        heavyRamSuggestions = heavyRamSuggestions.filterNot { it.first == pkg }
                                                        status = "Đã thêm ${resolveAppLabel(pkg)} vào danh sách hạn chế nền"
                                                    },
                                                    label = { Text("＋ ${resolveAppLabel(pkg)} · ${mb}MB", fontSize = 12.sp, maxLines = 1) },
                                                    shape = RoundedCornerShape(10.dp),
                                                    colors = FilterChipDefaults.filterChipColors(
                                                        containerColor = crimsonSurface2,
                                                        labelColor = crimsonText
                                                    ),
                                                    border = FilterChipDefaults.filterChipBorder(
                                                        enabled = true,
                                                        selected = false,
                                                        borderColor = crimsonBorder
                                                    )
                                                )
                                            }
                                        }
                                    }
                                    if (restrictedApps.isEmpty()) Text("Chưa có ứng dụng nền nào", style = MaterialTheme.typography.bodySmall, color = crimsonMuted)
                                    restrictedApps
                                        .map { pkg -> pkg to resolveAppLabel(pkg) }
                                        .sortedBy { it.second.lowercase() }
                                        .forEach { (pkg, label) ->
                                            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                                AppIcon(pkg, Modifier.size(36.dp))
                                                Text(
                                                    text = label,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f).padding(start = 10.dp)
                                                )
                                                TextButton(onClick = { updateRestrictedApps(restrictedApps - pkg) }) { Text("Xóa", color = crimsonBright) }
                                            }
                                        }
                                }
                                MechaCard {
                                    Text("CÔNG CỤ", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.4.sp, color = crimsonBright)
                                    OutlinedButton(onClick = ::compileSelectedGame, enabled = shizukuReady && !compiling && selectedGame.isNotBlank(), modifier = Modifier.fillMaxWidth(), border = BorderStroke(1.dp, crimsonBorder)) {
                                        Text(if (compiling) "Đang biên dịch…" else "Biên dịch an toàn (speed-profile)", color = crimsonText)
                                    }
                                    Text("Chỉ chạy khi pin trên 50% và nhiệt độ dưới 37°C.", style = MaterialTheme.typography.bodySmall, color = crimsonMuted)
                                    val isXiaomiDevice = capabilities.isXiaomi
                                    OutlinedButton(onClick = ::runMiuiDiagnostics, enabled = shizukuReady && !diagnosing, modifier = Modifier.fillMaxWidth(), border = BorderStroke(1.dp, crimsonBorder)) {
                                        Text(
                                            when {
                                                diagnosing -> "Đang kiểm tra…"
                                                isXiaomiDevice -> "Chẩn đoán MIUI"
                                                else -> "Chẩn đoán hệ thống (DND / AppOps)"
                                            },
                                            color = crimsonText
                                        )
                                    }
                                    Text("DND hệ thống: ${realZenMode?.toString() ?: "chưa xác định"}", style = MaterialTheme.typography.bodySmall, color = crimsonMuted)
                                    miuiReport?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = crimsonText) }
                                    if (snapshotCount > 0) Text("Bản khôi phục đang giữ cho $snapshotCount ứng dụng.", style = MaterialTheme.typography.bodySmall, color = crimsonMuted)
                                }
                            } else {
                                MechaCard {
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Image(
                                            painter = painterResource(R.drawable.logo_lloyd_visor),
                                            contentDescription = "Frontera Boost",
                                            contentScale = ContentScale.Fit,
                                            modifier = Modifier
                                                .size(36.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                        )
                                        Text(
                                            "FRONTERA BOOST",
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.ExtraBold,
                                            letterSpacing = 1.6.sp,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Box(
                                            modifier = Modifier
                                                .size(38.dp)
                                                .clip(RoundedCornerShape(11.dp))
                                                .background(crimsonSurface2)
                                                .border(1.dp, crimsonBorder, RoundedCornerShape(11.dp))
                                                .clickable { showSettings = true },
                                            contentAlignment = androidx.compose.ui.Alignment.Center
                                        ) {
                                            Text("⚙", style = MaterialTheme.typography.titleMedium, color = Color.White)
                                        }
                                    }
                                    LloydHeroBanner(profileEnabled = profileEnabled)
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceEvenly) {
                                        DashboardStat("PIN", batteryPct, Modifier.weight(1f))
                                        MemoryGauge(ramUsedPercent, ramUsedDetail, profileEnabled, Modifier.weight(1.45f))
                                        DashboardStat("NHIỆT ĐỘ", temperature, Modifier.weight(1f))
                                    }
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(99.dp))
                                            .background(crimsonSurface2)
                                            .border(1.dp, crimsonBorder, RoundedCornerShape(99.dp))
                                            .padding(vertical = 8.dp, horizontal = 12.dp),
                                        horizontalArrangement = Arrangement.Center,
                                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                                    ) {
                                        Box(
                                            Modifier
                                                .size(7.dp)
                                                .clip(CircleShape)
                                                .background(if (shizukuReady) okGreen else colors.error)
                                        )
                                        Text(
                                            if (shizukuReady) "  SHIZUKU SẴN SÀNG · CHẾ ĐỘ CƠ KHÍ" else "  SHIZUKU NGOẠI TUYẾN",
                                            color = if (shizukuReady) crimsonText else colors.error,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                            letterSpacing = 0.6.sp
                                        )
                                    }
                                }
                                if (!shizukuReady) OutlinedButton(onClick = ::requestShizuku, modifier = Modifier.fillMaxWidth(), border = BorderStroke(1.dp, crimsonPrimary)) { Text("Kết nối Shizuku", color = crimsonBright) }
                                if (!usageGranted || !notifGranted) {
                                    MechaCard {
                                        Text("CẦN CẤP QUYỀN", color = crimsonBright, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.4.sp)
                                        if (!usageGranted) OutlinedButton(onClick = ::openUsageAccess, modifier = Modifier.fillMaxWidth(), border = BorderStroke(1.dp, crimsonBorder)) { Text("Mở cài đặt Usage Access", color = crimsonText) }
                                        if (!notifGranted) OutlinedButton(onClick = { notifLauncher.launch(NOTIFICATION_PERMISSION) }, modifier = Modifier.fillMaxWidth(), border = BorderStroke(1.dp, crimsonBorder)) { Text("Cấp quyền thông báo", color = crimsonText) }
                                    }
                                }
                                MechaCard(highlightBorder = profileEnabled) {
                                    Text("GAMING PROFILE · OVERDRIVE", color = crimsonBright, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.5.sp)
                                    Text(
                                        if (profileBusy) "Đang xử lý…" else if (profileEnabled) "Ác Quỷ Overclock!" else "Chế độ chờ ép xung",
                                        style = MaterialTheme.typography.headlineSmall,
                                        fontWeight = FontWeight.ExtraBold
                                    )
                                    val displayPkg = if (profileEnabled) (activeGame ?: selectedGame) else selectedGame
                                    val displayName = resolveAppLabel(displayPkg)
                                    Text(
                                        if (profileEnabled) "Đang áp dụng cho $displayName" else if (selectedGame.isBlank()) "Hãy thêm ứng dụng để boost" else "Đã chọn: $displayName",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = crimsonMuted
                                    )
                                    Button(
                                        onClick = ::toggleProfile,
                                        enabled = !profileBusy && (profileEnabled || (shizukuReady && selectedGame.isNotBlank())),
                                        shape = RoundedCornerShape(14.dp),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = if (profileEnabled) crimsonSurface2 else crimsonDeep,
                                            contentColor = Color.White,
                                            disabledContainerColor = crimsonSurface2,
                                            disabledContentColor = crimsonMuted
                                        ),
                                        border = if (profileEnabled) BorderStroke(1.dp, crimsonPrimary) else null,
                                        modifier = Modifier.fillMaxWidth().height(52.dp)
                                    ) {
                                        Text(
                                            if (profileBusy) "ĐANG CHẠY LỆNH TỐI ƯU…" else if (profileEnabled) "TẮT GAMING PROFILE" else "⚡ BẬT GAMING PROFILE + MỞ GAME",
                                            fontWeight = FontWeight.ExtraBold,
                                            letterSpacing = 0.6.sp
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = ::rollback,
                                        enabled = !profileBusy && (shizukuReady || profileEnabled || snapshotCount > 0),
                                        shape = RoundedCornerShape(12.dp),
                                        border = BorderStroke(1.dp, crimsonBorder),
                                        modifier = Modifier.fillMaxWidth()
                                    ) { Text("Khôi phục nguyên bản", color = crimsonText, fontWeight = FontWeight.SemiBold) }
                                    Text(status, style = MaterialTheme.typography.bodySmall, color = if (status.contains("lỗi", true) || status.contains("chưa hoàn tất", true)) colors.error else crimsonMuted)
                                    if (profileEnabled && recentLogs.isNotEmpty()) Text(recentLogs.takeLast(3).joinToString("\n"), style = MaterialTheme.typography.labelSmall, color = crimsonMuted)
                                }
                                MechaCard {
                                    Text("DANH SÁCH TRÒ CHƠI", color = crimsonBright, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.4.sp)
                                    OutlinedButton(
                                        onClick = ::openAppPicker,
                                        shape = RoundedCornerShape(12.dp),
                                        border = BorderStroke(1.dp, crimsonBorder),
                                        modifier = Modifier.fillMaxWidth()
                                    ) { Text("＋  Thêm ứng dụng để boost", color = crimsonText) }
                                    (GAME_OPTIONS.filter { it.first !in removedGames } + customGames.sorted().map { pkg -> pkg to resolveAppLabel(pkg) }).forEach { (pkg, label) ->
                                        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                            FilterChip(
                                                selected = selectedGame == pkg,
                                                onClick = {
                                                    selectedGame = pkg
                                                    lifecycleScope.launch { settings.setSelectedGame(pkg); refreshSystemState() }
                                                    miuiReport = null
                                                },
                                                label = { Text(label, fontWeight = FontWeight.SemiBold) },
                                                leadingIcon = { AppIcon(pkg, Modifier.size(28.dp)) },
                                                shape = RoundedCornerShape(13.dp),
                                                colors = FilterChipDefaults.filterChipColors(
                                                    containerColor = crimsonSurface2,
                                                    labelColor = crimsonMuted,
                                                    selectedContainerColor = Color(0x24D9163B),
                                                    selectedLabelColor = crimsonText
                                                ),
                                                border = FilterChipDefaults.filterChipBorder(
                                                    enabled = true,
                                                    selected = selectedGame == pkg,
                                                    borderColor = Color.Transparent,
                                                    selectedBorderColor = Color(0x8CD9163B)
                                                ),
                                                modifier = Modifier.weight(1f)
                                            )
                                            TextButton(onClick = { lifecycleScope.launch { settings.removeCustomGame(pkg); refreshSystemState() } }) { Text("Xóa", color = crimsonMuted) }
                                        }
                                    }
                                    Text("ĐỘ PHÂN GIẢI RENDER (ÁP DỤNG CỐ ĐỊNH TRƯỚC KHI MỞ GAME)", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = crimsonBright)
                                    val effectiveDownscale = gameDownscales[selectedGame]
                                        ?: realDownscale.takeIf { it.startsWith("APPLIED:") }?.removePrefix("APPLIED:")
                                        ?: if (realDownscale == "NOT_APPLIED") "disable" else null
                                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        listOf("0.5", "0.6", "0.7", "0.75", "0.8", "0.85", "disable").forEach { ratio ->
                                            FilterChip(
                                                selected = effectiveDownscale == ratio,
                                                enabled = capabilities.supportsDownscale,
                                                onClick = {
                                                    val pkg = selectedGame
                                                    gameDownscales = gameDownscales + (pkg to ratio)
                                                    lifecycleScope.launch {
                                                        settings.setGameDownscale(pkg, ratio)
                                                        if (shizukuReady && pkg.isNotBlank()) {
                                                            val res = ShizukuShell.downscale(pkg, ratio, Build.VERSION.SDK_INT)
                                                            status = if (res.isSuccess) {
                                                                if (ratio == "disable") "Đã đưa $pkg về độ phân giải gốc (mở lại game để áp dụng)"
                                                                else "Đã lưu downscale $ratio cho $pkg (mở mới game để áp dụng)"
                                                            } else {
                                                                "Lỗi áp downscale: ${res.exceptionOrNull()?.message}"
                                                            }
                                                            refreshSystemState()
                                                        }
                                                    }
                                                },
                                                label = { Text(if (ratio == "disable") "Gốc" else ratio, fontWeight = FontWeight.Bold) },
                                                shape = RoundedCornerShape(10.dp),
                                                colors = FilterChipDefaults.filterChipColors(
                                                    containerColor = crimsonSurface2,
                                                    labelColor = crimsonMuted,
                                                    selectedContainerColor = crimsonDeep,
                                                    selectedLabelColor = Color.White
                                                ),
                                                border = FilterChipDefaults.filterChipBorder(
                                                    enabled = true,
                                                    selected = effectiveDownscale == ratio,
                                                    borderColor = crimsonBorder,
                                                    selectedBorderColor = crimsonPrimary
                                                )
                                            )
                                        }
                                    }
                                    Text(
                                        when {
                                            !capabilities.supportsDownscale -> "Downscale & Game Mode yêu cầu Android 12+"
                                            realDownscale == "NOT_APPLIED" -> "Downscale hệ thống: Chưa áp dụng (chạm tỉ lệ ở trên để áp trước khi mở game)"
                                            else -> "Downscale hệ thống: $realDownscale"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = crimsonMuted
                                    )
                                    if (selectedGame.isNotBlank()) {
                                        val selectedLabel = resolveAppLabel(selectedGame)
                                        val currentPreset = gamePresets[selectedGame] ?: GameProfilePreset()
                                        val effectiveDnd = currentPreset.dndEnabled ?: dndEnabled
                                        val refreshChoices = remember(supportedRefreshRates) {
                                            GameProfilePreset.buildRefreshRateChoices(supportedRefreshRates)
                                        }
                                        val maxHz = supportedRefreshRates.maxOrNull() ?: 60
                                        val customHzValue = GameProfilePreset.parseCustomHz(currentPreset.refreshRateMode)
                                        val isCustomOutsideChoices = customHzValue != null && customHzValue !in refreshChoices
                                        val isMultiHzDisplay = supportedRefreshRates.size > 1

                                        @Composable
                                        fun presetChip(
                                            label: String,
                                            selected: Boolean,
                                            enabled: Boolean = true,
                                            modifier: Modifier = Modifier,
                                            onClick: () -> Unit
                                        ) {
                                            val bgColor = if (selected) crimsonDeep else crimsonSurface2
                                            val borderColor = if (selected) crimsonPrimary else crimsonBorder
                                            val textColor = when {
                                                !enabled -> crimsonMuted.copy(alpha = 0.5f)
                                                selected -> Color.White
                                                else -> crimsonMuted
                                            }
                                            Box(
                                                modifier = Modifier
                                                    .then(modifier)
                                                    .fillMaxHeight()
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .background(bgColor)
                                                    .border(1.dp, borderColor, RoundedCornerShape(10.dp))
                                                    .clickable(enabled = enabled, onClick = onClick)
                                                    .padding(horizontal = 8.dp, vertical = 10.dp),
                                                contentAlignment = androidx.compose.ui.Alignment.Center
                                            ) {
                                                Text(
                                                    text = label,
                                                    color = textColor,
                                                    fontSize = 12.5.sp,
                                                    lineHeight = 16.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    textAlign = TextAlign.Center,
                                                    maxLines = 2
                                                )
                                            }
                                        }

                                        Text(
                                            "PRESET RIÊNG CHO ${selectedLabel.uppercase()}",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = crimsonBright,
                                            modifier = Modifier.padding(top = 6.dp)
                                        )
                                        Row(
                                            Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            presetChip(
                                                label = "Chặn quét Wi-Fi/BLE",
                                                selected = currentPreset.blockNetworkScan,
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                updatePreset(selectedGame) { it.copy(blockNetworkScan = !it.blockNetworkScan) }
                                            }
                                            presetChip(
                                                label = "Xả RAM nền",
                                                selected = currentPreset.clearBgRam,
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                updatePreset(selectedGame) { it.copy(clearBgRam = !it.clearBgRam) }
                                            }
                                        }
                                        Row(
                                            Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            presetChip(
                                                label = "Game Mode hiệu năng",
                                                selected = currentPreset.performanceGameMode,
                                                enabled = capabilities.supportsGameMode,
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                updatePreset(selectedGame) { it.copy(performanceGameMode = !it.performanceGameMode) }
                                            }
                                            presetChip(
                                                label = "DND + Chặn pop-up",
                                                selected = effectiveDnd,
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                updatePreset(selectedGame) { preset ->
                                                    val next = !(preset.dndEnabled ?: dndEnabled)
                                                    preset.copy(dndEnabled = next)
                                                }
                                            }
                                        }
                                        Row(
                                            Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            presetChip(
                                                label = "Tạm tắt Auto-Sync",
                                                selected = currentPreset.disableAutoSync,
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                updatePreset(selectedGame) { it.copy(disableAutoSync = !it.disableAutoSync) }
                                            }
                                            presetChip(
                                                label = "Tắt mờ & Hiệu ứng",
                                                selected = currentPreset.reduceUiEffects,
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                updatePreset(selectedGame) { it.copy(reduceUiEffects = !it.reduceUiEffects) }
                                            }
                                        }
                                        Text(
                                            "TẦN SỐ QUÉT MÀN HÌNH",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = crimsonBright,
                                            modifier = Modifier.padding(top = 4.dp)
                                        )
                                        Row(
                                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).height(IntrinsicSize.Min),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            presetChip(
                                                label = "Mặc định",
                                                selected = currentPreset.refreshRateMode == GameProfilePreset.REFRESH_DEFAULT,
                                                modifier = Modifier.widthIn(min = 78.dp)
                                            ) {
                                                updatePreset(selectedGame) { it.copy(refreshRateMode = GameProfilePreset.REFRESH_DEFAULT) }
                                            }
                                            refreshChoices.forEach { hz ->
                                                val isMaxMatch = currentPreset.refreshRateMode == GameProfilePreset.REFRESH_MAX && hz == maxHz
                                                val selectedHz = currentPreset.refreshRateMode == hz.toString() || isMaxMatch
                                                presetChip(
                                                    label = "${hz}Hz",
                                                    selected = selectedHz,
                                                    enabled = isMultiHzDisplay || hz == maxHz,
                                                    modifier = Modifier.widthIn(min = 66.dp)
                                                ) {
                                                    updatePreset(selectedGame) { it.copy(refreshRateMode = hz.toString()) }
                                                }
                                            }
                                            if (isMultiHzDisplay) {
                                                presetChip(
                                                    label = if (isCustomOutsideChoices) "Tùy chỉnh (${customHzValue}Hz)" else "Tùy chỉnh",
                                                    selected = isCustomOutsideChoices,
                                                    modifier = Modifier.widthIn(min = 84.dp)
                                                ) {
                                                    showCustomHzDialog = true
                                                }
                                            }
                                        }
                                        Text(
                                            if (!isMultiHzDisplay) "Màn hình máy này chỉ hỗ trợ ${maxHz}Hz (tự mở rộng đủ mức Hz trên máy 90/120/144Hz+)"
                                            else "Màn hình hỗ trợ: ${supportedRefreshRates.joinToString(" / ") { "${it}Hz" }} (mức tùy chỉnh như 90Hz áp dụng nếu tấm nền hỗ trợ)",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = crimsonMuted
                                        )
                                        val fpsSdkSupported = capabilities.supportsFpsCap
                                        val fpsChoices = remember(maxHz) {
                                            GameProfilePreset.FPS_OPTIONS.filter { it <= maxHz.coerceAtLeast(60) }
                                        }
                                        Text(
                                            "TRẦN FPS (ANDROID 13+)",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = crimsonBright,
                                            modifier = Modifier.padding(top = 4.dp)
                                        )
                                        Row(
                                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).height(IntrinsicSize.Min),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            presetChip(
                                                label = "Mặc định",
                                                selected = currentPreset.targetFps == null,
                                                enabled = fpsSdkSupported,
                                                modifier = Modifier.widthIn(min = 78.dp)
                                            ) {
                                                updatePreset(selectedGame) { it.copy(targetFps = null) }
                                            }
                                            fpsChoices.forEach { fps ->
                                                presetChip(
                                                    label = "$fps FPS",
                                                    selected = currentPreset.targetFps == fps,
                                                    enabled = fpsSdkSupported,
                                                    modifier = Modifier.widthIn(min = 66.dp)
                                                ) {
                                                    updatePreset(selectedGame) { it.copy(targetFps = fps) }
                                                }
                                            }
                                        }
                                        Text(
                                            if (!fpsSdkSupported) "Trần FPS riêng cần Android 13+ (Android 12 giới hạn theo Hz màn hình)"
                                            else "Giới hạn trần FPS hệ thống qua game_overlay (không vượt mức game hỗ trợ)",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = crimsonMuted
                                        )
                                    }
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Metric("RAM khả dụng", ram, Modifier.weight(1f))
                                    Metric("Khựng (tích lũy)", jankyFrames, Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun resolveAppLabel(pkg: String): String {
        if (pkg.isBlank()) return ""
        return appLabels[pkg]
            ?: GAME_OPTIONS.firstOrNull { it.first == pkg }?.second
            ?: RESTRICTABLE_APPS.firstOrNull { it.first == pkg }?.second
            ?: pkg
    }

    private suspend fun loadDisplayedAppLabels(pkgs: Set<String>) {
        val missing = pkgs.filter { pkg ->
            pkg.isNotBlank() &&
                pkg !in appLabels &&
                GAME_OPTIONS.none { it.first == pkg } &&
                RESTRICTABLE_APPS.none { it.first == pkg }
        }
        if (missing.isEmpty()) return
        val resolved = withContext(Dispatchers.IO) {
            missing.mapNotNull { pkg ->
                runCatching {
                    val info = packageManager.getApplicationInfo(pkg, 0)
                    pkg to packageManager.getApplicationLabel(info).toString()
                }.getOrNull()
            }.toMap()
        }
        if (resolved.isNotEmpty()) {
            appLabels = appLabels + resolved
        }
    }

    private fun updatePreset(pkg: String, transform: (GameProfilePreset) -> GameProfilePreset) {
        if (pkg.isBlank()) return
        val updated = transform(gamePresets[pkg] ?: GameProfilePreset())
        gamePresets = gamePresets + (pkg to updated)
        lifecycleScope.launch { settings.setGamePreset(pkg, updated) }
    }

    private fun updateRestrictedApps(packages: Set<String>) {
        restrictedApps = packages
        lifecycleScope.launch { profileRepo.setRestrictList(packages) }
    }

    private fun openAppPicker() {
        showAppPicker = true
        loadInstalledApps()
    }

    private fun loadInstalledApps() {
        if (loadingApps) return
        loadingApps = true
        lifecycleScope.launch {
            try {
                installedApps = withContext(Dispatchers.IO) {
                    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                    @Suppress("DEPRECATION")
                    packageManager.queryIntentActivities(intent, 0)
                        .map { it.activityInfo.packageName to it.loadLabel(packageManager).toString() }
                        .distinctBy { it.first }
                        .filter { (pkg, _) -> pkg != packageName && ShizukuShell.isSafeToRestrict(pkg, packageManager) }
                        .sortedBy { it.second.lowercase() }
                }
            } finally {
                loadingApps = false
            }
        }
    }

    @Composable
    private fun AppPickerDialog(
        title: String,
        apps: List<Pair<String, String>>,
        loading: Boolean,
        onDismiss: () -> Unit,
        onSelect: (String) -> Unit
    ) {
        var query by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
        val filtered = apps.filter { (pkg, label) ->
            label.contains(query, ignoreCase = true) || pkg.contains(query, ignoreCase = true)
        }
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(title) },
            text = {
                Column {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = { Text("Tìm ứng dụng") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
                    )
                    if (loading) Text("Đang tải ứng dụng…")
                    else if (filtered.isEmpty()) Text("Không tìm thấy ứng dụng phù hợp")
                    else LazyColumn(Modifier.height(360.dp)) {
                        items(filtered, key = { it.first }) { (pkg, label) ->
                            TextButton(onClick = { onSelect(pkg) }, modifier = Modifier.fillMaxWidth()) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                    AppIcon(pkg, Modifier.size(40.dp))
                                    Text(
                                        text = label,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f).padding(start = 12.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = onDismiss) { Text("Đóng") } }
        )
    }

    @Composable
    private fun MultiAppPickerDialog(
        title: String,
        apps: List<Pair<String, String>>,
        loading: Boolean,
        onDismiss: () -> Unit,
        onConfirm: (Set<String>) -> Unit
    ) {
        var query by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
        var selected by remember { mutableStateOf(emptySet<String>()) }
        val filtered = apps.filter { (pkg, label) ->
            label.contains(query, ignoreCase = true) || pkg.contains(query, ignoreCase = true)
        }
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(title) },
            text = {
                Column {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = { Text("Tìm ứng dụng") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
                    )
                    if (loading) Text("Đang tải ứng dụng…")
                    else if (filtered.isEmpty()) Text(
                        if (apps.isEmpty()) "Không còn ứng dụng nào để thêm" else "Không tìm thấy ứng dụng phù hợp"
                    )
                    else LazyColumn(Modifier.height(360.dp)) {
                        items(filtered, key = { it.first }) { (pkg, label) ->
                            val isSelected = pkg in selected
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        selected = if (isSelected) selected - pkg else selected + pkg
                                    }
                                    .padding(vertical = 8.dp, horizontal = 4.dp),
                                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                            ) {
                                AppIcon(pkg, Modifier.size(40.dp))
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f).padding(horizontal = 12.dp)
                                )
                                Checkbox(
                                    checked = isSelected,
                                    onCheckedChange = null
                                )
                            }
                        }
                    }
                }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text("Hủy") } },
            confirmButton = {
                Button(
                    onClick = { onConfirm(selected) },
                    enabled = selected.isNotEmpty()
                ) {
                    Text(if (selected.isEmpty()) "Xác nhận" else "Xác nhận (${selected.size})")
                }
            }
        )
    }

    @Composable
    private fun CustomHzDialog(
        currentMode: String,
        supportedRates: List<Int>,
        onDismiss: () -> Unit,
        onConfirm: (Int) -> Unit
    ) {
        val minHz = supportedRates.minOrNull() ?: 60
        val maxHz = supportedRates.maxOrNull() ?: 144
        var input by androidx.compose.runtime.saveable.rememberSaveable {
            mutableStateOf(GameProfilePreset.parseCustomHz(currentMode)?.toString() ?: "90")
        }
        val parsed = input.trim().toIntOrNull()
        val valid = parsed != null && parsed in 30..240
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Tùy chỉnh tần số quét (Hz)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Nhập mức Hz (30–240), ví dụ 90Hz. Tấm nền máy hỗ trợ: ${supportedRates.joinToString(", ") { "${it}Hz" }} (khoảng $minHz–${maxHz}Hz).",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = input,
                        onValueChange = { s -> input = s.filter { it.isDigit() }.take(3) },
                        label = { Text("Tần số quét (Hz)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text("Hủy") } },
            confirmButton = {
                Button(enabled = valid, onClick = { parsed?.let(onConfirm) }) {
                    Text("Áp dụng")
                }
            }
        )
    }

    @Composable
    private fun AppIcon(packageName: String, modifier: Modifier = Modifier) {
        val icon by androidx.compose.runtime.produceState<ImageBitmap?>(
            initialValue = iconCache.get(packageName),
            key1 = packageName
        ) {
            if (value == null) {
                value = withContext(Dispatchers.IO) {
                    runCatching {
                        val drawable = try {
                            packageManager.getApplicationIcon(packageName)
                        } catch (_: PackageManager.NameNotFoundException) {
                            packageManager.defaultActivityIcon
                        }
                        val size = 96
                        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                        val canvas = Canvas(bmp)
                        drawable.setBounds(0, 0, size, size)
                        drawable.draw(canvas)
                        bmp.asImageBitmap().also { iconCache.put(packageName, it) }
                    }.getOrNull()
                }
            }
        }
        val currentIcon = icon
        if (currentIcon != null) {
            Image(
                bitmap = currentIcon,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = modifier
            )
        } else {
            Box(modifier)
        }
    }

    @Composable
    private fun MechaCard(
        modifier: Modifier = Modifier,
        highlightBorder: Boolean = false,
        content: @Composable ColumnScope.() -> Unit
    ) {
        val shape = RoundedCornerShape(20.dp)
        Surface(
            modifier = modifier.fillMaxWidth(),
            shape = shape,
            color = Color(0xFF1A1A1F),
            border = BorderStroke(1.dp, if (highlightBorder) Color(0x8CD9163B) else Color(0xFF2B2B34))
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(11.dp),
                content = content
            )
        }
    }

    @Composable
    private fun LloydHeroBanner(profileEnabled: Boolean) {
        val shape = RoundedCornerShape(14.dp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(if (profileEnabled) Color(0x24D9163B) else Color(0xFF23232A))
                .border(1.dp, if (profileEnabled) Color(0x8CD9163B) else Color(0xFF2B2B34), shape)
                .padding(10.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Image(
                painter = painterResource(if (profileEnabled) R.drawable.lloyd_active else R.drawable.lloyd_idle),
                contentDescription = "Lloyd Frontera",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(64.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .border(1.5.dp, if (profileEnabled) Color(0xFFD9163B) else Color(0xA6D9163B), RoundedCornerShape(13.dp))
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    "KỸ SƯ ÉP XUNG · LLOYD MODE",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 1.2.sp,
                    color = Color(0xFFFB7185)
                )
                Text(
                    if (profileEnabled) "\"TOÀN BỘ LÀ FPS CẢ ĐẤY!! UWAH HA HA HA!!\""
                    else "\"Nhìn đống RAM thừa kìa… để ta vác xẻng dọn sạch!\"",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFFF4F4F6)
                )
            }
        }
    }

    @Composable
    private fun DashboardStat(label: String, value: String, modifier: Modifier = Modifier) {
        Column(modifier, horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
            Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold, maxLines = 1, color = Color(0xFFF4F4F6))
            Text(label, style = MaterialTheme.typography.labelSmall, color = Color(0xFFA1A1AA))
        }
    }

    @Composable
    private fun MemoryGauge(percent: Int?, detail: String, profileEnabled: Boolean, modifier: Modifier = Modifier) {
        Column(modifier, horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
            Box(Modifier.widthIn(max = 150.dp).fillMaxWidth().aspectRatio(1f), contentAlignment = androidx.compose.ui.Alignment.Center) {
                androidx.compose.foundation.Canvas(Modifier.fillMaxSize().padding(12.dp)) {
                    val stroke = 10.dp.toPx()
                    val inset = stroke / 2
                    val arcSize = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke)
                    val topLeft = androidx.compose.ui.geometry.Offset(inset, inset)
                    drawArc(Color(0xFF23232A), -90f, 360f, false, topLeft, arcSize, style = androidx.compose.ui.graphics.drawscope.Stroke(stroke, cap = androidx.compose.ui.graphics.StrokeCap.Round))
                    if (percent != null && percent > 0) drawArc(if (profileEnabled) Color(0xFFFB7185) else Color(0xFFD9163B), -90f, 360f * percent / 100f, false, topLeft, arcSize, style = androidx.compose.ui.graphics.drawscope.Stroke(stroke, cap = androidx.compose.ui.graphics.StrokeCap.Round))
                }
                Column(horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                    Text(percent?.let { "$it%" } ?: "—", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.ExtraBold, color = Color(0xFFF4F4F6))
                    Text(detail, style = MaterialTheme.typography.labelSmall, maxLines = 1, color = Color(0xFFA1A1AA))
                }
            }
            Text("BỘ NHỚ ĐÃ DÙNG", style = MaterialTheme.typography.labelSmall, color = Color(0xFFA1A1AA))
        }
    }

    @Composable
    private fun Metric(label: String, value: String, modifier: Modifier = Modifier) {
        Surface(
            modifier = modifier,
            shape = RoundedCornerShape(16.dp),
            color = Color(0xFF1A1A1F),
            border = BorderStroke(1.dp, Color(0xFF2B2B34))
        ) {
            Column(Modifier.padding(14.dp)) {
                Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold, color = Color(0xFFF4F4F6))
                Text(label, style = MaterialTheme.typography.labelMedium, color = Color(0xFFA1A1AA))
            }
        }
    }

    @Composable
    private fun SettingSwitch(title: String, detail: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(
                    value = checked,
                    role = Role.Switch,
                    onValueChange = onCheckedChange
                ),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                Text(detail, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f))
            }
            Switch(
                checked = checked,
                onCheckedChange = null,
                modifier = Modifier.clearAndSetSemantics { }
            )
        }
    }

    override fun onResume() {
        super.onResume()
        lifecycleScope.launch { refreshSystemState() }
        refreshShizuku()
        refreshPermissions()
        if (autoDetectLoaded && autoDetectEnabled && usageGranted) startMonitor()
    }

    private fun refreshShizuku() {
        shizukuReady = ShizukuShell.isAvailable() && ShizukuShell.hasPermission()
        if (!shizukuReady) status = "Shizuku chưa kết nối hoặc chưa được cấp quyền"
    }

    private fun refreshPermissions() {
        usageGranted = hasUsageAccess()
        notifGranted = !DeviceCapabilities.current().supportsPostNotificationsRuntime ||
            checkSelfPermission(NOTIFICATION_PERMISSION) == PackageManager.PERMISSION_GRANTED
    }

    private fun hasUsageAccess(): Boolean {
        val appOps = getSystemService(APP_OPS_SERVICE) as AppOpsManager
        val mode = appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName)
        return mode == AppOpsManager.MODE_ALLOWED
    }

    private fun openUsageAccess() {
        startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
    }

    private fun requestShizuku() {
        if (!Shizuku.pingBinder()) { status = "Hãy khởi động Shizuku hoặc Shizuku-Next"; return }
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) Shizuku.requestPermission(SHIZUKU_REQUEST_CODE)
        else refreshShizuku()
    }

    private fun startMonitor(): Boolean {
        val started = GameMonitorService.start(this)
        if (!started) {
            status = "Không khởi động được dịch vụ theo dõi nền (hệ thống chặn chạy nền)"
        }
        return started
    }

    private fun toggleProfile() {
        if (profileBusy) return
        try {
            toggleProfileInternal()
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.e(LOG_TAG, "toggleProfile lỗi", t)
            status = "Lỗi Gaming Profile: ${t.message ?: t.javaClass.simpleName}"
            profileBusy = false
        }
    }

    private fun toggleProfileInternal() {
        if (engine.isGaming.value) {
            exitGamingSession()
            return
        }
        val gamePkg = selectedGame
        profileBusy = true
        status = "Đang bật Gaming Profile…"
        lifecycleScope.launch {
            try {
                val result = engine.enterGame(gamePkg)
                if (result.isFailure) {
                    status = "Không bật được Gaming Profile: ${result.exceptionOrNull()?.message}"
                    return@launch
                }
                try {
                    settings.setGamingProfileEnabled(true)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                }
                val monitorOk = if (usageGranted) startMonitor() else false
                val scale = gameDownscales[gamePkg] ?: "0.8"
                val downscaleSupported = ShizukuShell.buildDowngradeCommand(gamePkg, scale, Build.VERSION.SDK_INT) != null
                try {
                    refreshSystemState()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                }
                val gameLabel = resolveAppLabel(gamePkg)
                val launchRes = launchGame(gamePkg)
                val appliedFps = engine.fpsCapApplied.value
                status = "Đã bật Gaming Profile" +
                    (if (engine.downscaleApplied.value) " · Downscale $scale" else if (downscaleSupported) " (downscale chưa được hệ thống xác nhận)" else " (SDK này không hỗ trợ downscale; chỉ siết nền)") +
                    (if (engine.dndApplied.value) " · DND bật" else "") +
                    (if (engine.headsUpBlocked.value) " · Chặn pop-up" else "") +
                    (if (engine.gameModeApplied.value) " · Game Mode" else "") +
                    (if (engine.miuiPerfApplied.value) " · MIUI Hiệu suất" else "") +
                    (if (engine.uiEffectsApplied.value) " · Tắt hiệu ứng" else "") +
                    (if (engine.autoSyncPaused.value) " · Tắt Auto-Sync" else "") +
                    (if (engine.networkScanBlocked.value) " · Chặn quét Wi-Fi/BLE" else "") +
                    (if (engine.refreshRateApplied.value) " · Khóa Hz" else "") +
                    (if (appliedFps != null) " · Trần ${appliedFps} FPS" else "") +
                    (if (engine.ramTrimmedCount.value > 0) " · Xả RAM ${engine.ramTrimmedCount.value} app" else "") +
                    (if (!usageGranted) " · Cấp Usage Access để tự tắt khi thoát game" else if (!monitorOk) " · Theo dõi nền tạm tắt" else "") +
                    (if (launchRes.isSuccess) " · Đã mở $gameLabel" else " · Không mở được $gameLabel: ${launchRes.exceptionOrNull()?.message}")
                if (launchRes.isSuccess) {
                    // Đóng UI sau khi đã mở game để giải phóng bộ nhớ Compose & GPU/EGL trong lúc chơi.
                    finish()
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.e(LOG_TAG, "Bật Gaming Profile lỗi", t)
                status = "Lỗi bật Gaming Profile: ${t.message ?: t.javaClass.simpleName}"
            } finally {
                profileBusy = false
            }
        }
    }

    private suspend fun launchGame(gamePkg: String): Result<Unit> {
        val launchIntent = packageManager.getLaunchIntentForPackage(gamePkg)
        if (launchIntent != null && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            val direct = runCatching {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(launchIntent)
            }
            if (direct.isSuccess) return Result.success(Unit)
        }
        if (shizukuReady) {
            val component = launchIntent?.component?.flattenToShortString()
                ?.takeIf { ShizukuShell.buildLaunchCommand(gamePkg, it) != null }
            val shellRes = ShizukuShell.launchApp(gamePkg, component)
            if (shellRes.isSuccess) return Result.success(Unit)
            return Result.failure(shellRes.exceptionOrNull() ?: IllegalStateException("Không mở được $gamePkg"))
        }
        if (launchIntent == null) {
            return Result.failure(IllegalStateException("Ứng dụng chưa được cài đặt"))
        }
        return runCatching {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(launchIntent)
        }
    }

    /** Đọc trạng thái thật từ hệ thống: zen_mode và downscale của game đang chọn. */
    private suspend fun refreshSystemState() {
        if (!shizukuReady || selectedGame.isBlank()) {
            realZenMode = null
            realDownscale = "không xác định"
            heavyRamSuggestions = emptyList()
            return
        }
        realZenMode = ShizukuShell.readZenMode().getOrNull()
        realDownscale = ShizukuShell.readDownscaleState(selectedGame).getOrNull()
            ?.trim()?.ifEmpty { null } ?: "không xác định"
        val trackedGames = (GAME_OPTIONS.map { it.first }.filter { it !in removedGames } + customGames).toSet() + selectedGame
        val topRam = withContext(Dispatchers.IO) { ShizukuShell.queryTopRamPackages() }.getOrNull()
            .orEmpty()
            .filter { (pkg, _) ->
                pkg !in restrictedApps &&
                    pkg !in trackedGames &&
                    ShizukuShell.isSafeForAutoCachedTrim(pkg, packageManager, trackedGames) &&
                    packageManager.getLaunchIntentForPackage(pkg) != null
            }
            .take(5)
        heavyRamSuggestions = topRam
        if (topRam.isNotEmpty()) {
            loadDisplayedAppLabels(topRam.map { it.first }.toSet())
        }
    }

    private fun fmtDiag(v: MiuiDiagnosticValue): String =
        v.value ?: ("không xác định" + (v.reason?.let { " ($it)" } ?: ""))

    private fun runMiuiDiagnostics() {
        val game = packageName // Kiểm tra quyền MIUIOP/DND trên chính GameBoost, không phải game.
        diagnosing = true
        lifecycleScope.launch {
            try {
                val r = MiuiDiagnostics.diagnose(game)
                val isXiaomi = DeviceCapabilities.current().isXiaomi
                miuiReport = buildList {
                    if (isXiaomi) {
                        add("MIUIOP 10021 (Tự khởi chạy): ${fmtDiag(r.appOp10021)}")
                        add("MIUIOP 10008 (Pop-up nền): ${fmtDiag(r.appOp10008)}")
                    } else {
                        if (r.appOp10021.isKnown) add("AppOp 10021: ${fmtDiag(r.appOp10021)}")
                        if (r.appOp10008.isKnown) add("AppOp 10008: ${fmtDiag(r.appOp10008)}")
                    }
                    add("zen_mode: ${fmtDiag(r.zenMode)}")
                    add("ACCESS_NOTIFICATION_POLICY: ${fmtDiag(r.notificationPolicyPermission)}")
                }.joinToString("\n")
                refreshSystemState()
            } catch (t: Throwable) {
                miuiReport = "Chẩn đoán thất bại: ${t.message}"
            } finally {
                diagnosing = false
            }
        }
    }

    private fun compileSelectedGame() {
        val game = selectedGame
        compiling = true
        lifecycleScope.launch {
            val result = engine.compileGame(game)
            compiling = false
            status = result.fold(
                onSuccess = { "Biên dịch xong: ${it.trim().ifEmpty { "OK" }}" },
                onFailure = { "Biên dịch thất bại: ${it.message}" }
            )
        }
    }

    private fun exitGamingSession() {
        if (profileBusy) return
        profileBusy = true
        status = "Đang thoát phiên Gaming (giữ downscale cố định)…"
        lifecycleScope.launch {
            try {
                val result = engine.exitGame()
                if (result.isSuccess) {
                    runCatching { settings.setGamingProfileEnabled(false) }
                    status = "Đã tắt Gaming Profile (downscale của game vẫn được giữ)"
                } else {
                    status = "Chưa thoát phiên xong: ${result.exceptionOrNull()?.message ?: "lỗi không rõ"}"
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                status = "Lỗi tắt Gaming Profile: ${t.message ?: t.javaClass.simpleName}"
            } finally {
                profileBusy = false
                runCatching { refreshSystemState() }
            }
        }
    }

    private fun rollback() {
        if (profileBusy) return
        profileBusy = true
        rollingBack = true
        status = "Đang khôi phục cấu hình đã lưu…"
        lifecycleScope.launch {
            try {
                // Engine khôi phục đúng game đã áp dụng và toàn bộ app đã siết, không phụ thuộc selectedGame.
                val result = engine.rollbackAll()
                // Gỡ luôn downscale đã áp trực tiếp bằng chip (kể cả khi không có Snapshot đang mở).
                var extraDownscaleFailed = 0
                if (shizukuReady) {
                    val gamesToReset = buildSet {
                        gameDownscales.filterValues { it != "disable" }.keys.forEach { add(it) }
                        if (selectedGame.isNotBlank() && realDownscale.startsWith("APPLIED")) add(selectedGame)
                    }
                    for (pkg in gamesToReset) {
                        if (!ShizukuShell.isSafe(pkg)) continue
                        val dsReset = ShizukuShell.downscale(pkg, "disable", Build.VERSION.SDK_INT)
                        if (dsReset.isSuccess) {
                            gameDownscales = gameDownscales + (pkg to "disable")
                            runCatching { settings.setGameDownscale(pkg, "disable") }
                        } else {
                            extraDownscaleFailed++
                        }
                    }
                }
                if (result.isSuccess && extraDownscaleFailed == 0) {
                    try {
                        settings.setGamingProfileEnabled(false)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                    }
                    try {
                        GameMonitorService.stop(this@MainActivity)
                    } catch (_: Throwable) {
                    }
                    status = "Đã khôi phục nguyên bản"
                } else {
                    val msg = result.exceptionOrNull()?.message
                        ?: if (extraDownscaleFailed > 0) "không gỡ được downscale cho $extraDownscaleFailed game" else "lỗi không rõ"
                    status = "Chưa khôi phục xong: $msg. Snapshot được giữ; hãy bấm Khôi phục để thử lại."
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                status = "Lỗi khôi phục: ${t.message ?: t.javaClass.simpleName}"
            } finally {
                rollingBack = false
                profileBusy = false
                try {
                    refreshSystemState()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                }
            }
        }
    }

    private suspend fun applyTelemetry(t: Telemetry) {
        batteryPct = t.batteryPercent?.let { "$it%" } ?: "—"
        temperature = t.batteryTempC?.takeIf { it > 0f }?.let { "%.1f°C".format(it) } ?: "—"
        ram = "%.2f GB".format(t.availRamMb / 1024f)
        ramUsedPercent = if (t.totalRamMb > 0) (((t.totalRamMb - t.availRamMb).coerceIn(0, t.totalRamMb) * 100) / t.totalRamMb).toInt() else null
        ramUsedDetail = if (t.totalRamMb > 0) "%.1f / %.1f GB".format((t.totalRamMb - t.availRamMb).coerceAtLeast(0) / 1024f, t.totalRamMb / 1024f) else "—"
        val providerJank = t.jankPercent
        jankyFrames = if (providerJank != null) {
            "%.1f%%".format(providerJank)
        } else {
            "—"
        }
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            iconCache.evictAll()
            if (!showAppPicker && !showBackgroundPicker) {
                installedApps = emptyList()
            }
        }
    }

    override fun onDestroy() {
        iconCache.evictAll()
        Shizuku.removeRequestPermissionResultListener(permissionListener)
        super.onDestroy()
    }

    private val NOTIFICATION_PERMISSION = "android.permission.POST_NOTIFICATIONS"
}
