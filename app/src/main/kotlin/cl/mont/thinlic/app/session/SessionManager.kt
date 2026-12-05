package cl.mont.thinlic.app.session

import android.content.Context
import cl.mont.thinlic.app.data.ProfileStore
import cl.mont.thinlic.protocol.rfb.RFBHandshakeException
import cl.mont.thinlic.transport.ByteStreamException
import cl.mont.thinlic.transport.HostKeyRecord
import cl.mont.thinlic.transport.HostKeyVerdict
import cl.mont.thinlic.transport.ServerProfile
import cl.mont.thinlic.transport.SshTunnel
import cl.mont.thinlic.transport.SshTunnelException
import cl.mont.thinlic.transport.ThinLincLoginException
import cl.mont.thinlic.transport.VsmClient
import cl.mont.thinlic.transport.VsmException
import cl.mont.thinlic.transport.VsmSession
import cl.mont.thinlic.transport.VsmSessionException
import cl.mont.thinlic.transport.reconnect
import cl.mont.thinlic.transport.sessions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Where a connection is. Each in-progress step names itself, because the UI
 * must say which step it is on: a spinner that just spins hid three separate
 * hangs in the iOS client.
 */
sealed interface ConnectionState {
    data object Idle : ConnectionState

    data class Working(val profile: ServerProfile, val step: Step) : ConnectionState

    /**
     * The server presented a key we have never seen. Shown to the user with
     * its fingerprint; stored only if they confirm.
     */
    data class ConfirmHostKey(val profile: ServerProfile, val presented: HostKeyRecord) : ConnectionState

    /** The server's key changed. A warning, never resolved silently. */
    data class HostKeyChanged(
        val profile: ServerProfile,
        val storedFingerprint: String,
        val presented: HostKeyRecord?,
    ) : ConnectionState

    /** Sessions to pick from; [VsmSession.isConnectedElsewhere] ones need a confirmation. */
    data class ChooseSession(val profile: ServerProfile, val sessions: List<VsmSession>) : ConnectionState

    data class Connected(val profile: ServerProfile, val desktop: DesktopController) : ConnectionState

    data class Failed(val profile: ServerProfile, val message: String) : ConnectionState

    enum class Step(val label: String) {
        Ssh("Conectando por SSH…"),
        Sessions("Buscando sesiones…"),
        Reconnecting("Abriendo la sesión…"),
        Desktop("Conectando al escritorio…"),
    }
}

/**
 * The one live connection, owned by the application rather than any Activity.
 *
 * Folding or unfolding the phone, rotating it, or switching apps must not
 * touch the SSH tunnel or the desktop, so nothing here knows about views.
 */
class SessionManager(
    private val context: Context,
    private val profiles: ProfileStore,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /**
     * Where sshj objects are closed. Never the main thread: Android forbids
     * network there, and sshj has already encrypted the close packet and
     * advanced its sequence number when the write is refused, so the next
     * packet fails the server's MAC check and the whole connection drops.
     */
    private val closer = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
    val state: StateFlow<ConnectionState> = _state.asStateFlow()

    private var tunnel: SshTunnel? = null
    private var vsm: VsmClient? = null
    private var job: Job? = null
    private var password: String = ""

    /** Starts connecting. [savePassword] stores it once the login has worked. */
    fun connect(profile: ServerProfile, password: String, savePassword: Boolean) {
        disconnect()
        this.password = password
        job = scope.launch {
            try {
                _state.value = ConnectionState.Working(profile, ConnectionState.Step.Ssh)
                val ssh = SshTunnel(profile.tunnelConfig(password))
                tunnel = ssh
                ssh.connect()
                if (savePassword) profiles.setPassword(profile, password)

                _state.value = ConnectionState.Working(profile, ConnectionState.Step.Sessions)
                val (client, _) = VsmClient.connect(ssh)
                vsm = client
                val found = client.sessions(profile.username.trim())
                val disconnected = found.filter { it.isDisconnected }
                when {
                    // Resume a waiting session straight away: nobody is using it.
                    disconnected.size == 1 && found.size == 1 -> open(profile, disconnected.single())
                    found.isEmpty() -> fail(
                        profile,
                        "No hay ninguna sesión que retomar. Crear una sesión nueva todavía no está implementado.",
                    )
                    else -> _state.value = ConnectionState.ChooseSession(profile, found)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                handleFailure(profile, e)
            }
        }
    }

    /** After [ConnectionState.ChooseSession]: open the one the user picked. */
    fun choose(session: VsmSession) {
        val current = _state.value as? ConnectionState.ChooseSession ?: return
        job = scope.launch {
            try {
                open(current.profile, session)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                handleFailure(current.profile, e)
            }
        }
    }

    /** The user checked the fingerprint and accepted it: store it and retry. */
    fun trustPresentedKey() {
        val current = _state.value as? ConnectionState.ConfirmHostKey ?: return
        val updated = current.profile.copy(hostKey = current.presented.openSshKey)
        profiles.save(updated)
        connect(updated, password, savePassword = false)
    }

    fun dismiss() {
        if (_state.value !is ConnectionState.Connected) disconnect()
    }

    private suspend fun open(profile: ServerProfile, session: VsmSession) {
        val ssh = tunnel ?: return
        val client = vsm ?: return
        _state.value = ConnectionState.Working(profile, ConnectionState.Step.Reconnecting)
        val info = client.reconnect(session)
        // The session manager channel is done; the desktop rides the tunnel.
        vsm = null
        withContext(Dispatchers.IO) { client.close() }

        _state.value = ConnectionState.Working(profile, ConnectionState.Step.Desktop)
        val desktop = DesktopController(context, scope, ssh, info, profile)
        desktop.awaitRunning()
        _state.value = ConnectionState.Connected(profile, desktop)
        SessionService.start(context, profile.title)
        // When the desktop ends on its own (taken over elsewhere, network
        // gone), say why instead of leaving a frozen picture.
        scope.launch {
            val reason = desktop.awaitEnded()
            if ((_state.value as? ConnectionState.Connected)?.desktop === desktop) {
                closeTransport()
                _state.value = ConnectionState.Failed(profile, reason)
            }
        }
    }

    fun disconnect() {
        job?.cancel()
        job = null
        closeTransport()
        _state.value = ConnectionState.Idle
    }

    /**
     * Closes everything off the main thread, desktop first so the key and
     * button releases it sends go out before the tunnel under them closes.
     */
    private fun closeTransport() {
        val desktop = (_state.value as? ConnectionState.Connected)?.desktop
        val client = vsm.also { vsm = null }
        val ssh = tunnel.also { tunnel = null }
        SessionService.stop(context)
        closer.launch {
            desktop?.closeAndWait()
            client?.close()
            ssh?.close()
        }
    }

    private fun fail(profile: ServerProfile, message: String) {
        closeTransport()
        _state.value = ConnectionState.Failed(profile, message)
    }

    /** Host key verdicts become questions for the user; everything else a message. */
    private fun handleFailure(profile: ServerProfile, e: Throwable) {
        closeTransport()
        val verdict = (e as? SshTunnelException.HostKeyRejected)?.verdict
        _state.value = when (verdict) {
            is HostKeyVerdict.Unknown -> ConnectionState.ConfirmHostKey(profile, verdict.presented)
            is HostKeyVerdict.Mismatch ->
                ConnectionState.HostKeyChanged(profile, verdict.storedFingerprint, verdict.presented)
            else -> ConnectionState.Failed(profile, describe(e))
        }
    }

    companion object {
        fun describe(e: Throwable): String = when (e) {
            is SshTunnelException.AuthenticationFailed -> "El servidor rechazó el usuario o la contraseña."
            is SshTunnelException.TimedOut -> e.message ?: "Sin respuesta del servidor."
            is SshTunnelException -> e.message ?: "Falló la conexión SSH."
            is ThinLincLoginException -> e.message ?: "El servidor no respondió como un servidor ThinLinc."
            is VsmException -> "El gestor de sesiones de ThinLinc falló: ${e.message}"
            is VsmSessionException -> e.message ?: "El servidor rechazó la sesión."
            is RFBHandshakeException -> e.message ?: "El servidor VNC rechazó la conexión."
            is DesktopController.Ended -> e.reason
            is ByteStreamException.Closed ->
                "La sesión se cerró. Puede que se haya abierto en otro dispositivo, que la toma."
            is java.net.UnknownHostException -> "No se encontró el servidor ${e.message}."
            is java.net.ConnectException -> "No se pudo conectar al servidor: ${e.message}"
            else -> "La conexión falló: ${e.message ?: e::class.simpleName}"
        }
    }
}
