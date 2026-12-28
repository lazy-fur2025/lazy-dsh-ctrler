package io.github.lazy.dsh.feature.connect

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.lazy.dsh.R
import io.github.lazy.dsh.core.designsystem.Dsh
import io.github.lazy.dsh.core.designsystem.IconBtn

private const val BROKER = "io.github.lazy.connect"

/** Visibility is a shortcut preference only. It never grants access to a computer. */
@Composable
internal fun ComputerLinkShortcut(visible: Boolean, onOpen: () -> Unit) {
    if (!visible) return
    IconBtn(
        R.drawable.dsw_computer_outline, onOpen,
        size = 44.dp, iconSize = 21.dp, tint = Dsh.colors.link,
        contentDescription = stringResource(R.string.connect_shortcut),
    )
}

internal fun computerLinkIntent() = Intent().setClassName(BROKER, "$BROKER.ConnectActivity")

// Launch only the blank foreground UI. No address, grant, session ID or chat data crosses this boundary.
@Suppress("DEPRECATION")
internal fun openComputerLink(context: Context) {
    val activity = generateSequence(context) { (it as? ContextWrapper)?.baseContext }
        .filterIsInstance<Activity>().firstOrNull() ?: return
    val pm = activity.packageManager
    val ready = pm.checkSignatures(activity.packageName, BROKER) == PackageManager.SIGNATURE_MATCH
    if (ready) {
        val intent = computerLinkIntent()
        try {
            activity.startActivityForResult(intent, 4892)
            return
        } catch (_: android.content.ActivityNotFoundException) {
            // An incomplete install may have been removed between the signature check and launch.
        } catch (_: SecurityException) {
            // The user's profile or the system can also refuse the signature permission.
        }
    }
    AlertDialog.Builder(activity)
        .setTitle(R.string.connect_computer)
        .setMessage(R.string.connect_install)
        .setPositiveButton(android.R.string.ok, null)
        .show()
}
