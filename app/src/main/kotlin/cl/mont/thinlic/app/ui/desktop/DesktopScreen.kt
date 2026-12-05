package cl.mont.thinlic.app.ui.desktop

import android.app.Activity
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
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
    var showKeys by rememberSaveable { mutableStateOf(true) }
    var moreKeys by rememberSaveable { mutableStateOf(false) }
    var toolbar by rememberSaveable { mutableStateOf(false) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var confirmClose by rememberSaveable { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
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

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                DesktopCanvas(desktop, scrollMode, onKeyboard = showKeyboard, modifier = Modifier.fillMaxSize())
                if (!toolbar) ToolbarHandle { toolbar = true }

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
                    Surface(
                        Modifier.padding(8.dp),
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        tonalElevation = 3.dp,
                        shadowElevation = 6.dp,
                    ) {
                        Column(
                            Modifier.verticalScroll(rememberScrollState()).padding(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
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
                            HorizontalDivider(Modifier.width(32.dp).align(Alignment.CenterHorizontally))
                            ToolButton(Icons.Default.LinkOff, "Disconnect") { fromToolbar { confirmClose = true } }
                        }
                    }
                }
            }
            if (showKeys) {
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

/** A round toolbar button; its name shows on long press. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ToolButton(icon: ImageVector, label: String, checked: Boolean = false, onClick: () -> Unit) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Right),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
    ) {
        FilledTonalIconToggleButton(
            checked = checked,
            onCheckedChange = { onClick() },
            modifier = Modifier.size(48.dp),
        ) { Icon(icon, label) }
    }
}

/**
 * A tab on the left edge that opens the toolbar on a tap or a swipe right.
 * Dragging it up or down moves it out of the way of what is behind it.
 * It is a handle rather than an edge swipe because a swipe from the edge is
 * the system back gesture.
 */
@Composable
private fun BoxScope.ToolbarHandle(onOpen: () -> Unit) {
    var bias by rememberSaveable { mutableFloatStateOf(0f) }
    val currentOnOpen by rememberUpdatedState(onOpen)
    BoxWithConstraints(Modifier.matchParentSize()) {
        val travel = with(LocalDensity.current) { (maxHeight - HANDLE_HEIGHT).toPx() / 2 }
        Box(
            Modifier
                .align(BiasAlignment(-1f, bias))
                .size(HANDLE_WIDTH + 12.dp, HANDLE_HEIGHT)
                .pointerInput(travel) {
                    detectDragGestures { change, drag ->
                        change.consume()
                        if (drag.x > 12.dp.toPx()) currentOnOpen()
                        else if (travel > 0) bias = (bias + drag.y / travel).coerceIn(-1f, 1f)
                    }
                }
                .clickable(onClick = onOpen),
        ) {
            Box(
                Modifier
                    .size(HANDLE_WIDTH, HANDLE_HEIGHT)
                    .background(Color.White.copy(alpha = 0.4f), RoundedCornerShape(topEnd = 6.dp, bottomEnd = 6.dp)),
            )
        }
    }
}

private val HANDLE_WIDTH = 8.dp
private val HANDLE_HEIGHT = 64.dp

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
