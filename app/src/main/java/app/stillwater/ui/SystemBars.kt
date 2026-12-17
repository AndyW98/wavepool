package app.stillwater.ui

import android.app.Activity
import android.content.ContextWrapper
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/** The window's system bars (status and navigation), behind a port so tests can watch what is asked of them. */
interface SystemBarsController {
    /** Hides the bars; a swipe from the edge shows them briefly. */
    fun hide()
    fun show()
}

/** Finds the controller for the window that hosts a view; tests replace it. */
val LocalSystemBarsController = compositionLocalOf<(View) -> SystemBarsController?> { ::windowSystemBars }

private fun windowSystemBars(view: View): SystemBarsController? {
    val window = generateSequence(view.context) { (it as? ContextWrapper)?.baseContext }
        .filterIsInstance<Activity>().firstOrNull()?.window ?: return null
    val controller = WindowCompat.getInsetsController(window, view)
    return object : SystemBarsController {
        override fun hide() {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
        override fun show() = controller.show(WindowInsetsCompat.Type.systemBars())
    }
}

/**
 * The one place a screen asks for the system bars to be hidden (video fullscreen) or shown. Bars are
 * shown again whenever the effect leaves the composition or [hidden] turns false, whatever route led there, so a
 * screen that is left (or an activity state that was restored) can never keep the next screen full screen.
 * A screen with `hidden = false` also guarantees the bars are visible on entry.
 */
@Composable
fun SystemBars(hidden: Boolean) {
    val view = LocalView.current
    val controllerOf = LocalSystemBarsController.current
    DisposableEffect(hidden, view) {
        val controller = controllerOf(view)
        if (hidden) controller?.hide() else controller?.show()
        onDispose { if (hidden) controller?.show() }
    }
}
