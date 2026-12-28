package io.github.lazy.dsh.feature.connect

import android.app.Activity
import android.app.Application
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import io.github.lazy.dsh.R
import io.github.lazy.dsh.core.data.SecretStore
import io.github.lazy.dsh.core.data.ThemeMode
import io.github.lazy.dsh.core.designsystem.DshTheme
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowAlertDialog

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [36], qualifiers = "w360dp-h800dp-xxhdpi")
class ComputerLinkTest {
    @get:Rule val compose = createComposeRule()

    @Test fun configuredShortcutAppearsOnlyAfterSaveAndDisappearsOnClear() {
        val configured = mutableStateOf(false)
        var opens = 0
        var label = ""
        compose.setContent {
            DshTheme(ThemeMode.Light) {
                label = stringResource(R.string.connect_shortcut)
                ComputerLinkShortcut(configured.value) { opens++ }
            }
        }
        compose.waitForIdle()
        val button = compose.onNodeWithContentDescription(label)
        button.assertDoesNotExist()
        compose.runOnIdle { configured.value = true }
        button.assertIsDisplayed().assertHasClickAction()
        assertEquals(0, opens)
        button.performClick()
        compose.runOnIdle { assertEquals(1, opens); configured.value = false }
        button.assertDoesNotExist()
    }

    @Test fun onlyOpensTheExplicitEmptyBrokerActivity() {
        val intent = computerLinkIntent()
        assertEquals("io.github.lazy.connect", intent.component?.packageName)
        assertEquals("io.github.lazy.connect.ConnectActivity", intent.component?.className)
        assertNull(intent.extras)
        assertNull(intent.data)
        assertNull(intent.clipData)
        assertEquals(0, intent.flags)
    }

    @Test fun unavailableOrUnreadableDefaultKeyKeepsShortcutHidden() = runBlocking {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val store = SecretStore(app)
        assertFalse(store.hasDeepSeekKey.first())
        File(app.noBackupFilesDir, "deepseek.key").writeText("invalid-test-data")
        try {
            assertFalse(store.hasDeepSeekKey.first())
        } finally {
            store.clear()
        }
        assertFalse(store.hasDeepSeekKey.first())
    }

    @Suppress("DEPRECATION")
    private fun installCompanion(activity: Activity, sameSigner: Boolean) {
        val pm = activity.packageManager
        val caller = pm.getPackageInfo(activity.packageName, PackageManager.GET_SIGNATURES)
        caller.signatures = arrayOf(Signature(byteArrayOf(1)))
        shadowOf(pm).installPackage(caller)
        val broker = computerLinkIntent().component!!
        shadowOf(pm).installPackage(PackageInfo().apply {
            packageName = broker.packageName
            signatures = arrayOf(Signature(byteArrayOf(if (sameSigner) 1 else 2)))
        })
        shadowOf(pm).addActivityIfNotPresent(broker)
        assertEquals(
            if (sameSigner) PackageManager.SIGNATURE_MATCH else PackageManager.SIGNATURE_NO_MATCH,
            pm.checkSignatures(activity.packageName, broker.packageName)
        )
    }

    @Test fun signedCompanionGetsAnEmptyRequestWithACaller() {
        val host = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = host.get()
            installCompanion(activity, sameSigner = true)
            openComputerLink(activity)
            val request = shadowOf(activity).nextStartedActivityForResult
            assertTrue(request.requestCode >= 0)
            assertEquals(computerLinkIntent().component, request.intent.component)
            assertNull(request.intent.extras)
            assertNull(request.intent.data)
            assertNull(request.intent.clipData)
        } finally {
            host.pause().stop().destroy()
        }
    }

    @Test fun samePackageWithDifferentSignerIsRejected() {
        val host = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = host.get()
            installCompanion(activity, sameSigner = false)
            openComputerLink(activity)
            assertNull(shadowOf(activity).nextStartedActivity)
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            assertTrue(dialog.isShowing)
            dialog.dismiss()
        } finally {
            host.pause().stop().destroy()
        }
    }

    @Test fun noCompanionShowsInstallHelpAndStartsNothing() {
        val host = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            openComputerLink(host.get())
            assertNull(shadowOf(host.get()).nextStartedActivity)
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            assertTrue(dialog.isShowing)
            assertEquals(host.get().getString(R.string.connect_install), shadowOf(dialog).message.toString())
            dialog.dismiss()
        } finally {
            host.pause().stop().destroy()
        }
    }
}
