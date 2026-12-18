package com.v2ray.ang.ui.mobile.main

import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.v2ray.ang.CryptoPhotoKey
import com.v2ray.ang.core.LauncherManager
import com.v2ray.ang.enums.PermissionType
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.service.CoreVpnService
import com.v2ray.ang.ui.mobile.base.HelperBaseComponentActivity
import com.v2ray.ang.vm.MainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : HelperBaseComponentActivity() {

    private val mainViewModel: MainViewModel by viewModels {
        MainViewModel.Factory(application)
    }

    private var hasProfileState by mutableStateOf(false)
    private var statusHintState by mutableStateOf<String?>(null)
    private var isErrorHintState by mutableStateOf(false)

    private val requestVpnPermission =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (it.resultCode == RESULT_OK) startV2Ray()
        }

    private val pickPhotoKeyLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri != null) {
                importPhotoKeyAsync(uri)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        if (!passesStealthGate()) {
            finishAndRemoveTask()
            return
        }

        super.onCreate(savedInstanceState)
        checkAndRequestPermission(PermissionType.POST_NOTIFICATIONS) {}
        loadSavedProfileStateAsync()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!passesStealthGate()) {
            finishAndRemoveTask()
        }
    }

    private fun passesStealthGate(): Boolean {
        if (isOurVpnRunning()) return true
        return isBluetoothEnabledSafe()
    }

    private fun isOurVpnRunning(): Boolean {
        val flag = try {
            MmkvManager.decodeSettingsBool(CoreVpnService.PREF_STEALTH_VPN_ACTIVE, false)
        } catch (_: Exception) {
            false
        }
        return flag && isSystemVpnActive()
    }

    private fun isBluetoothEnabledSafe(): Boolean {
        // 1. Системная настройка: работает на всех Android 7-17 и Huawei без runtime-разрешений
        val globalEnabled = try {
            Settings.Global.getInt(contentResolver, Settings.Global.BLUETOOTH_ON, 0) != 0
        } catch (_: Exception) {
            false
        }
        if (globalEnabled) return true

        // 2. Запасная проверка через BluetoothManager (при ошибке строго false!)
        return try {
            val bluetoothManager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            bluetoothManager?.adapter?.isEnabled == true
        } catch (_: Exception) {
            false
        }
    }

    private fun isSystemVpnActive(): Boolean {
        return try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            @Suppress("DEPRECATION")
            cm.allNetworks.any { network ->
                cm.getNetworkCapabilities(network)
                    ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun loadSavedProfileStateAsync() {
        lifecycleScope.launch(Dispatchers.IO) {
            val selectedGuid = MmkvManager.getSelectServer()
            val allServers = MmkvManager.decodeAllServerList()
            val targetGuid = when {
                !selectedGuid.isNullOrEmpty() && MmkvManager.decodeServerConfig(selectedGuid) != null -> selectedGuid
                allServers.isNotEmpty() -> {
                    val first = allServers.first()
                    MmkvManager.setSelectServer(first)
                    first
                }
                else -> null
            }

            withContext(Dispatchers.Main) {
                hasProfileState = targetGuid != null
                if (targetGuid != null) {
                    mainViewModel.updateSelectedGuid(targetGuid)
                }
            }
        }
    }

    private fun importPhotoKeyAsync(uri: Uri) {
        statusHintState = "Проверка ключа..."
        isErrorHintState = false

        lifecycleScope.launch(Dispatchers.IO) {
            val bytes = try {
                contentResolver.openInputStream(uri)?.use { it.readBytes() }
            } catch (_: Exception) {
                null
            }

            if (bytes == null) {
                withContext(Dispatchers.Main) {
                    statusHintState = "Не удалось прочитать файл"
                    isErrorHintState = true
                }
                return@launch
            }

            val decrypted = CryptoPhotoKey.extractAndDecrypt(bytes)
            decrypted.fold(
                onSuccess = { decoded ->
                    MmkvManager.removeAllServer()
                    val (count, _) = AngConfigManager.importBatchConfig(
                        decoded.configForImport,
                        "",
                        false
                    )
                    val targetGuid = MmkvManager.decodeAllServerList().firstOrNull()
                    if (count > 0 && targetGuid != null) {
                        MmkvManager.setSelectServer(targetGuid)
                        val wasRunning = mainViewModel.uiState.value.isRunning
                        withContext(Dispatchers.Main) {
                            mainViewModel.updateSelectedGuid(targetGuid)
                            hasProfileState = true
                            statusHintState = "Ключ добавлен: ${decoded.profileName}"
                            isErrorHintState = false
                            if (wasRunning) {
                                LauncherManager.restartService(this@MainActivity)
                            }
                        }
                    } else {
                        withContext(Dispatchers.Main) {
                            statusHintState = "Ключ повреждён (ошибка импорта)"
                            isErrorHintState = true
                        }
                    }
                },
                onFailure = { err ->
                    withContext(Dispatchers.Main) {
                        statusHintState = err.message ?: "Неверная картинка-ключ"
                        isErrorHintState = true
                    }
                }
            )
        }
    }

    @Composable
    override fun ScreenContent() {
        BackHandler { finishAndRemoveTask() }

        val uiState by mainViewModel.uiState.collectAsStateWithLifecycle()
        val isRunning = uiState.isRunning
        val hasProfile = hasProfileState
        val statusHint = statusHintState
        val isErrorHint = isErrorHintState

        val auraColor by animateColorAsState(
            targetValue = if (isRunning) Color(0xFF00E676) else Color(0xFF7E57C2).copy(alpha = 0.35f),
            animationSpec = tween(400),
            label = "auraColor"
        )

        val centerColor by animateColorAsState(
            targetValue = if (isRunning) Color(0xFF00C853) else Color(0xFF1E1B2E),
            animationSpec = tween(400),
            label = "centerColor"
        )

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF000000)),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier.size(180.dp),
                    contentAlignment = Alignment.Center
                ) {
                    if (isRunning) {
                        PulsingAura(auraColor = auraColor)
                    } else {
                        Box(
                            modifier = Modifier
                                .size(164.dp)
                                .clip(CircleShape)
                                .background(auraColor.copy(alpha = 0.12f))
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(148.dp)
                            .clip(CircleShape)
                            .background(auraColor.copy(alpha = if (isRunning) 0.55f else 0.25f))
                    )

                    Box(
                        modifier = Modifier
                            .size(130.dp)
                            .clip(CircleShape)
                            .background(centerColor)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) {
                                handleFabAction()
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Canvas(modifier = Modifier.size(52.dp)) {
                            val stroke = 5.dp.toPx()
                            val iconTint = if (isRunning) Color.White else Color(0xFFB39DDB)

                            drawArc(
                                color = iconTint,
                                startAngle = 135f,
                                sweepAngle = 270f,
                                useCenter = false,
                                style = Stroke(width = stroke, cap = StrokeCap.Round)
                            )

                            drawLine(
                                color = iconTint,
                                start = Offset(size.width / 2, 0f),
                                end = Offset(size.width / 2, size.height * 0.45f),
                                strokeWidth = stroke,
                                cap = StrokeCap.Round
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(28.dp))

                // Кнопка '+' для загрузки картинки-ключа
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF14111F))
                        .border(
                            width = 1.5.dp,
                            color = if (!hasProfile && isErrorHint) Color(0xFFFF5252) else Color(0xFF7E57C2).copy(alpha = 0.65f),
                            shape = CircleShape
                        )
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) {
                            pickPhotoKeyLauncher.launch(arrayOf("image/png", "image/*"))
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Canvas(modifier = Modifier.size(22.dp)) {
                        val stroke = 2.5.dp.toPx()
                        val plusColor = Color(0xFFB39DDB)
                        drawLine(
                            color = plusColor,
                            start = Offset(size.width / 2, 0f),
                            end = Offset(size.width / 2, size.height),
                            strokeWidth = stroke,
                            cap = StrokeCap.Round
                        )
                        drawLine(
                            color = plusColor,
                            start = Offset(0f, size.height / 2),
                            end = Offset(size.width, size.height / 2),
                            strokeWidth = stroke,
                            cap = StrokeCap.Round
                        )
                    }
                }

                Spacer(modifier = Modifier.height(18.dp))

                Box(
                    modifier = Modifier
                        .height(44.dp)
                        .padding(horizontal = 32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    if (!statusHint.isNullOrBlank()) {
                        Text(
                            text = statusHint,
                            color = if (isErrorHint) Color(0xFFFF6E6E) else Color(0xFFB39DDB),
                            fontSize = 14.sp,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun PulsingAura(auraColor: Color) {
        val infiniteTransition = rememberInfiniteTransition(label = "pulse")
        val pulseScale by infiniteTransition.animateFloat(
            initialValue = 1f,
            targetValue = 1.09f,
            animationSpec = infiniteRepeatable(
                animation = tween(1200, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "scale"
        )

        Box(
            modifier = Modifier
                .size(164.dp)
                .graphicsLayer {
                    scaleX = pulseScale
                    scaleY = pulseScale
                }
                .clip(CircleShape)
                .background(auraColor.copy(alpha = 0.35f))
        )
    }

    private fun handleFabAction() {
        if (mainViewModel.uiState.value.isRunning) {
            LauncherManager.stopService(this)
            return
        }

        if (!hasProfileState) {
            statusHintState = "Нажмите + и приложите картинку-ключ"
            isErrorHintState = true
            return
        }

        if (SettingsManager.isVpnMode()) {
            val intent = VpnService.prepare(this)
            if (intent == null) startV2Ray() else requestVpnPermission.launch(intent)
        } else {
            startV2Ray()
        }
    }

    private fun startV2Ray() {
        val targetGuid = MmkvManager.getSelectServer()
            ?: MmkvManager.decodeAllServerList().firstOrNull()

        if (targetGuid.isNullOrEmpty()) {
            hasProfileState = false
            statusHintState = "Нажмите + и приложите картинку-ключ"
            isErrorHintState = true
            return
        }

        MmkvManager.setSelectServer(targetGuid)
        mainViewModel.updateSelectedGuid(targetGuid)
        statusHintState = null
        isErrorHintState = false

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN) {
            checkAndRequestPermission(PermissionType.ACCESS_LOCAL_NETWORK) {}
        }

        LauncherManager.startService(this, targetGuid)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_BUTTON_B) {
            finishAndRemoveTask()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }
}