package org.beamcam

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings as AndroidSettings
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.RadioButton
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.Cameraswitch
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.outlined.VideocamOff
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import java.net.Inet4Address
import java.net.NetworkInterface

class MainActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(AppLanguage.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent { BeamcamTheme { App() } }
    }

    override fun onStart() {
        super.onStart()
        WebcamState.appVisible = true
        AppUpdates.dismissUpdatedNotification(this)
    }

    override fun onStop() {
        WebcamState.appVisible = false
        super.onStop()
    }
}

private val requiredPermissions = buildList {
    add(Manifest.permission.CAMERA)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
}.toTypedArray()

private fun Context.hasCamera() =
    ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun App() {
    val context = LocalContext.current
    val settings = remember { Settings(context) }
    val state by WebcamState.state.collectAsStateWithLifecycle()
    var cameraGranted by remember { mutableStateOf(context.hasCamera()) }
    var askedOnce by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val forgotAllMessage = stringResource(R.string.forgot_computers)
    val forgotOneMessage = stringResource(R.string.forgot_computer)
    val unknownComputer = stringResource(R.string.unknown_computer)
    var allowedComputers by remember { mutableStateOf<List<AllowedComputer>?>(null) }
    var choosingLanguage by remember { mutableStateOf(false) }
    var choosingCamera by remember { mutableStateOf(false) }
    // Some camera details are only readable with the permission.
    val cameras = remember(cameraGranted) { if (cameraGranted) Cameras.list(context) else emptyList() }
    // Front and back already choose between the main cameras.
    val moreCameras = cameras.size > cameras.map { it.facing }.distinct().size
    val scope = rememberCoroutineScope()
    val canUpdate = remember { AppUpdates.canUpdateItself(context) }
    var checkUpdates by remember { mutableStateOf(settings.checkUpdates) }
    var showPreview by remember { mutableStateOf(settings.showPreview) }
    val update by AppUpdates.status.collectAsStateWithLifecycle()

    fun setCheckUpdates(on: Boolean) {
        settings.checkUpdates = on
        checkUpdates = on
        if (on) AppUpdates.checkIfDue(context, now = true) else AppUpdates.turnedOff()
    }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        askedOnce = true
        cameraGranted = context.hasCamera()
        if (cameraGranted) WebcamService.start(context)
    }

    // Returning from system settings may have changed the permission; the service is (re)started
    // whenever the app is opened so the phone is discoverable without extra taps.
    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        cameraGranted = context.hasCamera()
        if (cameraGranted && WebcamState.state.value.status == WebcamStatus.Stopped) WebcamService.start(context)
        AppUpdates.appStarted()
        if (canUpdate && settings.checkUpdates == true) AppUpdates.checkIfDue(context)
    }

    // Android's "Install?" screen, started from here because the app is on screen now. Installing
    // restarts the app, so it never opens during a stream.
    val streaming = state.status is WebcamStatus.Streaming
    LaunchedEffect(update, streaming) {
        (update as? UpdateStatus.Confirm)?.takeUnless { streaming }?.let {
            AppUpdates.confirming(it.update)
            runCatching { context.startActivity(it.intent) }.onFailure { _ -> AppUpdates.finished(it.update, failed = true) }
        }
    }

    LaunchedEffect(state.message) {
        state.message?.let {
            snackbar.showSnackbar(it)
            WebcamState.dismissMessage()
        }
    }

    fun setShowPreview(on: Boolean) {
        settings.showPreview = on
        showPreview = on
    }

    val menu: @Composable () -> Unit = {
        if (cameraGranted) {
            OverflowMenu(
                onAllowedComputers = { allowedComputers = settings.allowedComputers() },
                onLanguage = { choosingLanguage = true },
                onChooseCamera = { choosingCamera = true }.takeIf { moreCameras && state.status != WebcamStatus.Stopped },
                checkUpdates = if (canUpdate) checkUpdates == true else null,
                onCheckUpdates = { setCheckUpdates(!(checkUpdates ?: false)) },
                onTurnOff = { WebcamService.stop(context) },
                canTurnOff = state.status != WebcamStatus.Stopped,
            )
        }
    }

    val status = state.status
    if (cameraGranted && status is WebcamStatus.Streaming && showPreview) {
        CameraScreen(
            computerName = status.computerName,
            facing = state.facing,
            cameraId = state.cameraId,
            onFacing = { WebcamService.setFacing(context, it) },
            onHidePreview = { setShowPreview(false) },
            onStop = { WebcamService.disconnect(context) },
            menu = menu,
            snackbar = snackbar,
        )
    } else {
        Scaffold(
            topBar = { TopAppBar(title = { Text(stringResource(R.string.app_name)) }, actions = { menu() }) },
            snackbarHost = { SnackbarHost(snackbar) },
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                when {
                    !cameraGranted -> PermissionScreen(
                        showSettings = askedOnce,
                        onAllow = { permissionLauncher.launch(requiredPermissions) },
                        onOpenSettings = {
                            context.startActivity(
                                Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
                            )
                        },
                    )
                    status is WebcamStatus.Streaming -> StreamingScreen(
                        computerName = status.computerName,
                        facing = state.facing,
                        onFacing = { WebcamService.setFacing(context, it) },
                        onShowPreview = { setShowPreview(true) },
                        onStop = { WebcamService.disconnect(context) },
                    )
                    status == WebcamStatus.Stopped -> OffScreen(onTurnOn = { WebcamService.start(context) })
                    else -> ReadyScreen(deviceName = settings.deviceName, port = state.port)
                }
                // Installing restarts the app, so never while streaming.
                if (canUpdate && cameraGranted && status !is WebcamStatus.Streaming) {
                    UpdateCard(
                        asking = checkUpdates == null,
                        status = if (checkUpdates == true) update else UpdateStatus.None,
                        onAnswer = ::setCheckUpdates,
                        onUpdate = { AppUpdates.install(context, it) },
                    )
                }
            }
        }
    }

    allowedComputers?.let { computers ->
        fun forgot(message: String) {
            allowedComputers = settings.allowedComputers()
            // Only a streaming computer has to be stopped; starting the service just for this would turn Beamcam on.
            if (state.status is WebcamStatus.Streaming) WebcamService.forgotComputers(context)
            scope.launch { snackbar.showSnackbar(message) }
        }
        AllowedComputersDialog(
            computers = computers,
            streamingTo = (state.status as? WebcamStatus.Streaming)?.secretHash,
            onForget = { computer ->
                settings.forgetComputer(computer.secretHash)
                forgot(forgotOneMessage.format(computer.name ?: unknownComputer))
            },
            onForgetAll = {
                settings.forgetComputers()
                forgot(forgotAllMessage)
                allowedComputers = null
            },
            onDismiss = { allowedComputers = null },
        )
    }

    if (choosingCamera) {
        CameraDialog(
            cameras = cameras,
            chosen = remember(state.facing, state.cameraId) { CameraStreamer.pick(context, state.facing, state.cameraId) },
            onChoose = { camera ->
                choosingCamera = false
                WebcamService.setCamera(context, camera)
            },
            onDismiss = { choosingCamera = false },
        )
    }

    if (choosingLanguage) {
        LanguageDialog(
            chosen = AppLanguage.chosen(context),
            onChoose = { tag ->
                choosingLanguage = false
                (context as? android.app.Activity)?.let { AppLanguage.choose(it, tag, state.status != WebcamStatus.Stopped) }
            },
            onDismiss = { choosingLanguage = false },
        )
    }

    val pending = state.status as? WebcamStatus.AwaitingApproval
    if (pending != null) {
        AlertDialog(
            onDismissRequest = {},
            icon = { Icon(Icons.Outlined.Videocam, contentDescription = null) },
            title = { Text(stringResource(R.string.approval_title, pending.computerName), textAlign = TextAlign.Center) },
            text = { Text(stringResource(R.string.approval_text, pending.code)) },
            confirmButton = { Button(onClick = { WebcamState.respondToApproval(true) }) { Text(stringResource(R.string.action_allow)) } },
            dismissButton = { TextButton(onClick = { WebcamState.respondToApproval(false) }) { Text(stringResource(R.string.action_deny)) } },
        )
    }
}

@Composable
private fun AllowedComputersDialog(
    computers: List<AllowedComputer>,
    streamingTo: String?,
    onForget: (AllowedComputer) -> Unit,
    onForgetAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.allowed_title)) },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                Text(stringResource(if (computers.isEmpty()) R.string.allowed_empty else R.string.allowed_text))
                for (computer in computers) {
                    Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                computer.name ?: stringResource(R.string.unknown_computer),
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            lastConnected(computer, streamingTo)?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        TextButton(onClick = { onForget(computer) }) { Text(stringResource(R.string.action_remove)) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_done)) } },
        dismissButton = if (computers.size > 1) {
            { TextButton(onClick = onForgetAll) { Text(stringResource(R.string.action_remove_all)) } }
        } else {
            null
        },
    )
}

@Composable
private fun CameraDialog(cameras: List<PhoneCamera>, chosen: String?, onChoose: (PhoneCamera) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.menu_choose_camera)) },
        text = {
            Column(Modifier.selectableGroup().verticalScroll(rememberScrollState())) {
                for (camera in cameras) {
                    val selected = camera.id == chosen
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .selectable(selected = selected, role = Role.RadioButton, onClick = { if (selected) onDismiss() else onChoose(camera) }),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = selected, onClick = null)
                        Text(cameraName(camera), modifier = Modifier.padding(start = 16.dp))
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}

@Composable
private fun cameraName(camera: PhoneCamera): String {
    val side = stringResource(if (camera.facing == Facing.FRONT) R.string.camera_name_front else R.string.camera_name_back)
    val named = when (camera.lens) {
        Lens.WIDE -> stringResource(R.string.camera_wide, side)
        Lens.ZOOM -> stringResource(R.string.camera_zoom, side)
        Lens.MAIN, Lens.OTHER -> side
    }
    return if (camera.number > 0) stringResource(R.string.camera_numbered, named, camera.number) else named
}

@Composable
private fun LanguageDialog(chosen: String?, onChoose: (String?) -> Unit, onDismiss: () -> Unit) {
    val options = listOf<Pair<String?, String>>(null to stringResource(R.string.language_system, AppLanguage.phoneLanguageName(LocalContext.current))) +
        AppLanguage.SUPPORTED.map { (tag, name) -> tag to name }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.menu_language)) },
        text = {
            Column(Modifier.selectableGroup()) {
                for ((tag, name) in options) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .selectable(selected = tag == chosen, role = Role.RadioButton, onClick = { onChoose(tag) }),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = tag == chosen, onClick = null)
                        Text(name, modifier = Modifier.padding(start = 16.dp))
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}

/** Dates and times in the phone's own format; relative phrases would mix its language into ours. */
@Composable
private fun lastConnected(computer: AllowedComputer, streamingTo: String?): String? {
    val context = LocalContext.current
    val millis = computer.lastConnectedMillis
    return when {
        computer.secretHash == streamingTo -> stringResource(R.string.allowed_streaming_now)
        millis <= 0 -> null
        DateUtils.isToday(millis) -> stringResource(R.string.allowed_last_connected_today, DateFormat.getTimeFormat(context).format(millis))
        else -> stringResource(R.string.allowed_last_connected_on, DateFormat.getDateFormat(context).format(millis))
    }
}

/** Asks once whether to look for new versions, then offers one when there is. */
@Composable
private fun UpdateCard(asking: Boolean, status: UpdateStatus, onAnswer: (Boolean) -> Unit, onUpdate: (Update) -> Unit) {
    if (!asking && status == UpdateStatus.None) return
    Spacer(Modifier.height(32.dp))
    Card(modifier = Modifier.fillMaxWidth().widthIn(max = 480.dp)) {
        Column(Modifier.padding(20.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            val title = status.update?.takeUnless { asking }?.let { stringResource(R.string.update_available_title, it.version) }
                ?: stringResource(R.string.update_ask_title)
            Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            Spacer(Modifier.height(8.dp))
            val text = when {
                asking -> stringResource(R.string.update_ask_text)
                status is UpdateStatus.Available && status.failed -> stringResource(R.string.update_failed)
                status is UpdateStatus.Available -> stringResource(R.string.update_available_text)
                else -> stringResource(R.string.update_downloading)
            }
            Text(text, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
            Spacer(Modifier.height(16.dp))
            when {
                asking -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(onClick = { onAnswer(false) }) { Text(stringResource(R.string.action_no)) }
                    Button(onClick = { onAnswer(true) }) { Text(stringResource(R.string.action_yes)) }
                }
                status is UpdateStatus.Available -> Button(onClick = { onUpdate(status.update) }) { Text(stringResource(R.string.action_update)) }
                else -> CircularProgressIndicator(Modifier.size(32.dp))
            }
        }
    }
}

@Composable
private fun OverflowMenu(
    onAllowedComputers: () -> Unit,
    onLanguage: () -> Unit,
    /** Null hides "Choose camera". */
    onChooseCamera: (() -> Unit)?,
    checkUpdates: Boolean?,
    onCheckUpdates: () -> Unit,
    onTurnOff: () -> Unit,
    canTurnOff: Boolean,
) {
    var open by remember { mutableStateOf(false) }
    IconButton(onClick = { open = true }) {
        Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.menu_more))
    }
    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
        DropdownMenuItem(text = { Text(stringResource(R.string.menu_allowed_computers)) }, onClick = { open = false; onAllowedComputers() })
        if (onChooseCamera != null) {
            DropdownMenuItem(text = { Text(stringResource(R.string.menu_choose_camera)) }, onClick = { open = false; onChooseCamera() })
        }
        DropdownMenuItem(text = { Text(stringResource(R.string.menu_language)) }, onClick = { open = false; onLanguage() })
        if (checkUpdates != null) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.menu_check_updates)) },
                trailingIcon = { Checkbox(checked = checkUpdates, onCheckedChange = null) },
                onClick = { open = false; onCheckUpdates() },
            )
        }
        if (canTurnOff) {
            DropdownMenuItem(text = { Text(stringResource(R.string.action_turn_off)) }, onClick = { open = false; onTurnOff() })
        }
    }
}

@Composable
private fun Hero(icon: ImageVector, title: String, tint: Color = MaterialTheme.colorScheme.primary) {
    // A phone mounted sideways as a webcam has little height; keep the controls on screen.
    if (!isShortScreen()) {
        Spacer(Modifier.height(32.dp))
        Icon(icon, contentDescription = null, modifier = Modifier.size(96.dp), tint = tint)
        Spacer(Modifier.height(24.dp))
    }
    Text(title, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
    Spacer(Modifier.height(12.dp))
}

@Composable
private fun isShortScreen(): Boolean {
    val height = LocalWindowInfo.current.containerSize.height
    return with(LocalDensity.current) { height.toDp() } < 480.dp
}

@Composable
private fun Body(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyLarge,
        textAlign = TextAlign.Center,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.widthIn(max = 480.dp),
    )
}

@Composable
private fun PermissionScreen(showSettings: Boolean, onAllow: () -> Unit, onOpenSettings: () -> Unit) {
    Hero(Icons.Outlined.Videocam, stringResource(R.string.permission_title))
    Body(stringResource(R.string.permission_text))
    Spacer(Modifier.height(32.dp))
    Button(onClick = onAllow) { Text(stringResource(R.string.permission_button)) }
    if (showSettings) {
        Spacer(Modifier.height(16.dp))
        Body(stringResource(R.string.permission_denied))
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = onOpenSettings) { Text(stringResource(R.string.permission_settings_button)) }
    }
}

@Composable
private fun ReadyScreen(deviceName: String, port: Int) {
    val addresses = rememberLocalAddresses()
    if (addresses.isEmpty()) {
        Hero(Icons.Outlined.WifiOff, stringResource(R.string.ready_title), tint = MaterialTheme.colorScheme.error)
        Body(stringResource(R.string.no_network))
        return
    }
    Hero(Icons.Outlined.Videocam, stringResource(R.string.ready_title))
    Body(stringResource(R.string.ready_text, deviceName))
    Spacer(Modifier.height(8.dp))
    Body(stringResource(R.string.ready_same_wifi))
    Spacer(Modifier.height(40.dp))
    Card(modifier = Modifier.fillMaxWidth().widthIn(max = 480.dp)) {
        Column(Modifier.padding(20.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(R.string.ready_manual), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
            Spacer(Modifier.height(8.dp))
            SelectionContainer {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    addresses.forEach { address ->
                        Text(
                            if (port == Protocol.DEFAULT_PORT) address else "$address:$port",
                            style = MaterialTheme.typography.headlineSmall,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StreamingScreen(
    computerName: String,
    facing: Facing,
    onFacing: (Facing) -> Unit,
    onShowPreview: () -> Unit,
    onStop: () -> Unit,
) {
    val context = LocalContext.current
    val options = remember {
        listOf(Facing.FRONT, Facing.BACK).filter { CameraStreamer.hasCamera(context, it) }
    }
    Hero(Icons.Outlined.Videocam, stringResource(R.string.streaming_title, computerName))
    Body(stringResource(R.string.streaming_text))
    val gap = if (isShortScreen()) 16.dp else 32.dp
    Spacer(Modifier.height(gap))
    if (options.size > 1) {
        SingleChoiceSegmentedButtonRow(Modifier.widthIn(max = 320.dp).fillMaxWidth()) {
            options.forEachIndexed { index, option ->
                SegmentedButton(
                    selected = facing == option,
                    onClick = { onFacing(option) },
                    shape = SegmentedButtonDefaults.itemShape(index, options.size),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        stringResource(if (option == Facing.FRONT) R.string.camera_front else R.string.camera_back),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Spacer(Modifier.height(gap / 2))
    }
    Row(
        Modifier
            .widthIn(max = 320.dp)
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(value = false, role = Role.Switch, onValueChange = { onShowPreview() }),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.show_preview), modifier = Modifier.weight(1f))
        Switch(checked = false, onCheckedChange = null)
    }
    Spacer(Modifier.height(gap / 2))
    OutlinedButton(onClick = onStop) { Text(stringResource(R.string.action_stop_streaming)) }
}

/** Streaming with the preview: the picture as large as the screen allows, the controls over it like in a camera app. */
@Composable
private fun CameraScreen(
    computerName: String,
    facing: Facing,
    cameraId: String?,
    onFacing: (Facing) -> Unit,
    onHidePreview: () -> Unit,
    onStop: () -> Unit,
    menu: @Composable () -> Unit,
    snackbar: SnackbarHostState,
) {
    val context = LocalContext.current
    val canSwitch = remember { Facing.entries.all { CameraStreamer.hasCamera(context, it) } }
    // Dark enough for white text over a white wall.
    val scrim = Color.Black.copy(alpha = 0.6f)
    WhiteSystemBarIcons()
    BeamcamTheme(dark = true) {
        Surface(Modifier.fillMaxSize(), color = Color.Black, contentColor = Color.White) {
            BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                val wide = maxWidth > maxHeight
                val height = maxHeight
                // Toward the top (or start), leaving the rest for the controls. Always this first child, so
                // turning the phone keeps the preview's surface and the camera session.
                Box(Modifier.align(if (wide) Alignment.CenterStart else Alignment.TopCenter)) { CameraPreview(facing, cameraId) }
                Row(
                    // Held sideways the buttons take the right edge; keep the menu clear of them.
                    Modifier.align(Alignment.TopStart).fillMaxWidth().padding(8.dp).padding(end = if (wide) CameraButtonWidth + 16.dp else 0.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        Modifier.weight(1f, fill = false).background(scrim, CircleShape).padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(8.dp).background(Color(0xFFEF4444), CircleShape))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            stringResource(R.string.streaming_title, computerName),
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Box(Modifier.background(scrim, CircleShape)) { menu() }
                }
                @Composable
                fun Buttons(modifier: Modifier) {
                    if (canSwitch) {
                        val other = if (facing == Facing.FRONT) Facing.BACK else Facing.FRONT
                        CameraButton(Icons.Outlined.Cameraswitch, stringResource(R.string.switch_camera), { onFacing(other) }, modifier)
                    }
                    CameraButton(Icons.Filled.Stop, stringResource(R.string.action_stop_streaming), onStop, modifier, prominent = true)
                    CameraButton(Icons.Outlined.VisibilityOff, stringResource(R.string.hide_preview), onHidePreview, modifier)
                }
                if (wide) {
                    // Scrolls when large text or a short window leaves too little height for all three.
                    Column(Modifier.align(Alignment.CenterEnd).fillMaxHeight().background(scrim).verticalScroll(rememberScrollState())) {
                        Column(
                            Modifier.heightIn(min = height).padding(horizontal = 8.dp),
                            verticalArrangement = Arrangement.SpaceEvenly,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) { Buttons(Modifier.width(CameraButtonWidth)) }
                    }
                } else {
                    Row(
                        Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(scrim).padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) { Buttons(Modifier.weight(1f)) }
                }
                SnackbarHost(snackbar, Modifier.align(Alignment.Center))
            }
        }
    }
}

private val CameraButtonWidth = 96.dp

@Composable
private fun CameraButton(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier, prominent: Boolean = false) {
    Column(
        modifier
            .clip(MaterialTheme.shapes.medium)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(if (prominent) 64.dp else 52.dp)
                .background(if (prominent) Color(0xFFDC2626) else Color.White.copy(alpha = 0.2f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = Color.White)
        }
        Spacer(Modifier.height(6.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** White status and navigation bar icons over the black camera screen, whatever the theme. */
@Composable
private fun WhiteSystemBarIcons() {
    val view = LocalView.current
    val dark = isSystemInDarkTheme()
    // enableEdgeToEdge() applies its own bar style again on every configuration change (turning the
    // phone), so apply this one again after it.
    val configuration = LocalConfiguration.current
    DisposableEffect(view, dark, configuration) {
        val window = (view.context as? Activity)?.window
        val bars = window?.let { WindowCompat.getInsetsController(it, view) }
        bars?.isAppearanceLightStatusBars = false
        bars?.isAppearanceLightNavigationBars = false
        // Before Android 10 the navigation bar has an opaque, light background in a light theme.
        val navigationBar = window?.navigationBarColor
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) window?.navigationBarColor = android.graphics.Color.BLACK
        onDispose {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && navigationBar != null) window.navigationBarColor = navigationBar
            bars?.isAppearanceLightStatusBars = !dark
            bars?.isAppearanceLightNavigationBars = !dark
        }
    }
}

/** What the camera sends, drawn by the camera itself into a surface the streaming session also targets. */
@Composable
private fun CameraPreview(facing: Facing, cameraId: String?) {
    val context = LocalContext.current
    val format = WebcamService.FORMAT
    val sensor = remember(facing, cameraId) { CameraStreamer.sensorOrientation(context, facing, cameraId) }
    val portrait = previewIsPortrait(sensor, displayRotation())
    val ratio = if (portrait) format.height.toFloat() / format.width else format.width.toFloat() / format.height
    val description = stringResource(R.string.preview_description)
    AndroidView(
        factory = {
            SurfaceView(it).apply {
                holder.setFixedSize(format.width, format.height)
                holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(holder: SurfaceHolder) = WebcamState.showPreview(holder.surface)
                    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
                    override fun surfaceDestroyed(holder: SurfaceHolder) = WebcamState.hidePreview(holder.surface)
                })
            }
        },
        modifier = Modifier
            .aspectRatio(ratio)
            .semantics { contentDescription = description },
    )
}

/**
 * Degrees the display is turned from its natural orientation. The screen is not recreated when it
 * turns, but a quarter turn changes the configuration, which recomposes this; a half turn keeps the
 * preview's shape. (Some phones report the new rotation to a display listener too late.)
 */
@Composable
private fun displayRotation(): Int {
    LocalConfiguration.current
    return (LocalView.current.display?.rotation ?: Surface.ROTATION_0) * 90
}

@Composable
private fun OffScreen(onTurnOn: () -> Unit) {
    Hero(Icons.Outlined.VideocamOff, stringResource(R.string.off_title), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    Body(stringResource(R.string.off_text))
    Spacer(Modifier.height(32.dp))
    Row(horizontalArrangement = Arrangement.Center) {
        Button(onClick = onTurnOn) { Text(stringResource(R.string.action_turn_on)) }
    }
}

/** IPv4 addresses a computer on the same network (or on this phone's hotspot) can reach. */
@Composable
private fun rememberLocalAddresses(): List<String> {
    val context = LocalContext.current
    var addresses by remember { mutableStateOf(localAddresses()) }
    DisposableEffect(Unit) {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { addresses = localAddresses() }
            override fun onLost(network: Network) { addresses = localAddresses() }
            override fun onLinkPropertiesChanged(network: Network, lp: android.net.LinkProperties) { addresses = localAddresses() }
        }
        manager.registerDefaultNetworkCallback(callback)
        onDispose { manager.unregisterNetworkCallback(callback) }
    }
    return addresses
}

private val cellularInterface = Regex("^(rmnet|ccmni|pdp|v4-rmnet|dummy|tun|ppp).*")

private fun localAddresses(): List<String> = runCatching {
    NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback && !cellularInterface.matches(it.name) }
        .flatMap { it.inetAddresses.toList() }
        .filterIsInstance<Inet4Address>()
        .filter { !it.isLinkLocalAddress }
        .map { it.hostAddress.orEmpty() }
        .filter { it.isNotEmpty() }
        .distinct()
}.getOrDefault(emptyList())

@Composable
private fun BeamcamTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val context = LocalContext.current
    val brand = Color(0xFF0F766E)
    val colors = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> darkColorScheme(primary = Color(0xFF2DD4BF))
        else -> lightColorScheme(primary = brand)
    }
    MaterialTheme(colorScheme = colors, content = content)
}
