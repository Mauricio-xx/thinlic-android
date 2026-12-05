package cl.mont.thinlic.app

import android.app.Application
import cl.mont.thinlic.app.data.ProfileStore
import cl.mont.thinlic.app.data.SecretStore
import cl.mont.thinlic.app.session.SessionManager
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.security.Security

class ThinlicApplication : Application() {
    lateinit var profiles: ProfileStore
        private set

    /** The live connection, owned here so no Activity lifecycle can touch it. */
    lateinit var sessions: SessionManager
        private set

    override fun onCreate() {
        super.onCreate()
        installBouncyCastle()
        profiles = ProfileStore(this, SecretStore(this))
        sessions = SessionManager(this, profiles)
    }

    companion object {
        /**
         * Android ships a stripped BouncyCastle registered under the same "BC"
         * name. sshj asks for "BC" by name and would get that one, which lacks
         * the curves a modern OpenSSH negotiates. Verified on the emulator:
         * with the full provider, curve25519 + ed25519 work.
         */
        fun installBouncyCastle() {
            Security.removeProvider(BouncyCastleProvider.PROVIDER_NAME)
            Security.insertProviderAt(BouncyCastleProvider(), 1)
        }
    }
}
