package cl.mont.thinlic.app.ui.desktop

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Mouse
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.KeyboardCommandKey
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.ZoomOutMap
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import cl.mont.thinlic.app.session.DesktopController

/**
 * The remote desktop, full screen, laid out like AVNC: a handle on the left
 * edge opens a compact toolbar of session controls, and the key bar along the
 * bottom can be hidden to give the desktop the whole screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DesktopScreen(desktop: DesktopController, onDisconnect: () -> Unit) {
    var scrollMode by rememberSaveable { mutableStateOf(false) }
    var terminal by rememberSaveable { mutableStateOf(false) }
    var inputMode by rememberSaveable { mutableStateOf(InputMode.Touch) }
    var showKeys by rememberSaveable { mutableStateOf(true) }
    var moreKeys by rememberSaveable { mutableStateOf(false) }
    var toolbar by rememberSaveable { mutableStateOf(false) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var confirmClose by rememberSaveable { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val hardwareKeys = remember(desktop) { HardwareKeys(desktop) }
    val captureKeys = remember { FocusRequester() }
    // With a physical keyboard the key bar only gets in the way.
    val keysVisible = showKeys && inputMode != InputMode.MouseKeyboard
    val keyboard = LocalSoftwareKeyboardController.current
    val showKeyboard: () -> Unit = {
        focus.requestFocus()
        keyboard?.show()
    }
    fun fromToolbar(action: () -> Unit) {
        toolbar = false
        action()
    }

    ImmersiveMode()
    BackHandler { confirmClose = true }
    BackHandler(enabled = toolbar) { toolbar = false }

    // The desktop always takes the whole screen; the keys, the soft keyboard
    // and the toolbar float over it, so none of them resizes the remote
    // desktop. Zoom and pan reach what they cover.
    var keyBarHeight by remember { mutableIntStateOf(0) }
    val ime = WindowInsets.ime.getBottom(LocalDensity.current)
    val obscured = if (ime > 0) ime + (if (keysVisible) keyBarHeight else 0) else 0

    // A physical keyboard's keys are taken here, before whatever has focus.
    // Normally that is the soft keyboard's field; with a mouse and keyboard
    // the screen itself takes focus, so keys work without the soft keyboard.
    LaunchedEffect(inputMode) {
        if (inputMode == InputMode.MouseKeyboard) captureKeys.requestFocus()
    }
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onPreviewKeyEvent(hardwareKeys::onKeyEvent)
            .then(
                if (inputMode == InputMode.MouseKeyboard) Modifier.focusRequester(captureKeys).focusable()
                else Modifier,
            ),
    ) {
        DesktopCanvas(
            desktop,
            scrollMode,
            mouseMode = inputMode != InputMode.Touch,
            obscuredBottom = obscured,
            overlayBottom = if (ime == 0 && keysVisible) keyBarHeight else 0,
            onKeyboard = showKeyboard,
            onEdgeSwipe = { toolbar = true },
            modifier = Modifier.fillMaxSize(),
        )
        if (keysVisible) {
            // Safe drawing includes the soft keyboard: the keys ride on top of it.
            Box(Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing)) {
                Box(Modifier.onSizeChanged { keyBarHeight = it.height }) {
                KeyBar(
                    desktop = desktop,
                    moreKeys = moreKeys,
                    terminal = terminal,
                    onKeyboard = showKeyboard,
                    onHide = { showKeys = false; moreKeys = false },
                    onMoreKeys = { moreKeys = !moreKeys },
                    onTerminal = { terminal = !terminal },
                )
                }
            }
        }

        // A tap outside closes the toolbar without reaching the desktop.
        if (toolbar) {
            Box(
                Modifier.fillMaxSize().clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { toolbar = false },
            )
        }
        androidx.compose.animation.AnimatedVisibility(
            visible = toolbar,
            modifier = Modifier.align(Alignment.CenterStart),
            enter = slideInHorizontally { -it } + fadeIn(),
            exit = slideOutHorizontally { -it } + fadeOut(),
        ) {
            Column(
                Modifier
                    .background(TOOLBAR, RoundedCornerShape(topEnd = 12.dp, bottomEnd = 12.dp))
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 8.dp),
            ) {
                InputMode.entries.forEach { mode ->
                    ToolButton(mode.icon, mode.label, checked = inputMode == mode) { fromToolbar { inputMode = mode } }
                }
                Spacer(Modifier.height(8.dp))
                ToolButton(Icons.Default.Keyboard, "Keyboard") { fromToolbar(showKeyboard) }
                ToolButton(Icons.Default.KeyboardCommandKey, "Key bar", checked = showKeys) {
                    fromToolbar { showKeys = !showKeys; moreKeys = false }
                }
                ToolButton(Icons.Default.SwapVert, "One-finger scroll", checked = scrollMode) {
                    fromToolbar { scrollMode = !scrollMode }
                }
                ToolButton(Icons.Default.ZoomOutMap, "Fit to screen") {
                    fromToolbar { desktop.setViewport(desktop.viewport.value.copy(scale = null)) }
                }
                ToolButton(Icons.Default.Tune, "Display and quality") { fromToolbar { showSettings = true } }
                ToolButton(Icons.Default.LinkOff, "Disconnect") { fromToolbar { confirmClose = true } }
            }
        }
        KeyboardInput(desktop, focus)
    }

    if (showSettings) {
        ModalBottomSheet(onDismissRequest = { showSettings = false }) {
            Column(
                Modifier.padding(horizontal = 20.dp).padding(bottom = 24.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ResolutionPanel(desktop)
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                QualityPanel(desktop)
            }
        }
    }
    if (confirmClose) {
        AlertDialog(
            onDismissRequest = { confirmClose = false },
            title = { Text("Disconnect?") },
            text = { Text("The session stays open on the server, and you can resume it later.") },
            confirmButton = { TextButton(onClick = { confirmClose = false; onDisconnect() }) { Text("Disconnect") } },
            dismissButton = { TextButton(onClick = { confirmClose = false }) { Text("Stay") } },
        )
    }
}

/** What the desktop is driven with. Touch suits fingers alone. */
enum class InputMode(val icon: ImageVector, val label: String) {
    Touch(Icons.Default.TouchApp, "Touch"),

    /** A physical mouse: one pointer, the remote one. */
    Mouse(Icons.Default.Mouse, "Mouse"),

    /** A physical mouse and keyboard: keys go straight to the desktop, without the key bar. */
    MouseKeyboard(Icons.Default.Computer, "Mouse and keyboard"),
}

/** A flat toolbar icon; a toggled one shows in the accent colour. */
@Composable
private fun ToolButton(icon: ImageVector, label: String, checked: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier.size(TOOL_SIZE).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, Modifier.size(28.dp), tint = if (checked) ACCENT else Color.White)
    }
}

private val TOOL_SIZE = 48.dp
private val TOOLBAR = Color(0xFF121212)

/** Hides the status and navigation bars while the desktop is up; a swipe brings them back. */
@Composable
private fun ImmersiveMode() {
    val activity = LocalContext.current as? Activity ?: return
    DisposableEffect(activity) {
        val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { controller.show(WindowInsetsCompat.Type.systemBars()) }
    }
}
