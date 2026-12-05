package cl.mont.thinlic.app

import android.Manifest
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import cl.mont.thinlic.app.ui.AppRoot
import cl.mont.thinlic.app.ui.ThinlicTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as ThinlicApplication
        setContent { ThinlicTheme { AppRoot(app) } }
        // For the "connected" notification that keeps a session alive in the
        // background. The session works without it; only the notice is lost.
        if (savedInstanceState == null) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        runSelfTestIfAsked()
    }

    /** Debuggable builds only: see [SshSelfTest], and a profile seeded for UI testing. */
    private fun runSelfTestIfAsked() {
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        intent.getStringExtra("seed_host")?.let { host ->
            val app = application as ThinlicApplication
            val profile = cl.mont.thinlic.transport.ServerProfile(
                id = "seed", name = intent.getStringExtra("seed_name") ?: host, host = host,
                username = intent.getStringExtra("seed_user") ?: "",
                hostKey = intent.getStringExtra("seed_hostkey_b64")?.let { String(android.util.Base64.decode(it, 0)) } ?: "",
            )
            app.profiles.save(profile)
            intent.getStringExtra("seed_password_b64")?.let {
                app.profiles.setPassword(profile, String(android.util.Base64.decode(it, 0)).trimEnd('\n'))
            }
        }
        val host = intent.getStringExtra("selftest_host") ?: return
        lifecycleScope.launch {
            val result = SshSelfTest.run(
                host, intent.getIntExtra("selftest_port", 22), intent.getStringExtra("selftest_user")!!,
                String(android.util.Base64.decode(intent.getStringExtra("selftest_key_b64")!!, 0)),
                String(android.util.Base64.decode(intent.getStringExtra("selftest_hostkey_b64")!!, 0)),
            )
            Log.i("SshSelfTest", result)
        }
    }
}
