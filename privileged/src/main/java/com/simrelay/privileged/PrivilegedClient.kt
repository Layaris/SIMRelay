package com.simrelay.privileged

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeout
import rikka.shizuku.Shizuku

/** Stato del motore privilegiato (Shizuku). */
enum class EngineStatus {
    /** App Shizuku non installata. */
    NOT_INSTALLED,
    /** Installata ma server non in esecuzione (tipico dopo un riavvio senza auto-start). */
    NOT_RUNNING,
    /** Server attivo ma permesso non ancora concesso alla nostra app. */
    PERMISSION_REQUIRED,
    /** Permesso negato in modo permanente dall'utente. */
    PERMISSION_DENIED,
    /** Pronto: il servizio privilegiato può essere collegato. */
    READY,
}

/**
 * Collegamento al servizio privilegiato via Shizuku UserService.
 * Istanza unica per processo (vedi [get]).
 */
class PrivilegedClient private constructor(private val appContext: Context) {

    private val _status = MutableStateFlow(EngineStatus.NOT_RUNNING)
    val status: StateFlow<EngineStatus> = _status.asStateFlow()

    @Volatile private var service: IPrivilegedService? = null
    @Volatile private var pending: CompletableDeferred<IPrivilegedService>? = null
    private val lock = Any()

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(ComponentName(appContext.packageName, PrivilegedService::class.java.name))
            .daemon(false)
            .processNameSuffix("privileged")
            .debuggable(BuildConfig.DEBUG)
            .version(serviceVersion())
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (binder != null && binder.pingBinder()) {
                val s = IPrivilegedService.Stub.asInterface(binder)
                // Chiavi stabili delle SIM calcolate come HMAC con il segreto di questa installazione
                runCatching { s.setKeySecret(InstallSecret.hex(appContext)) }
                service = s
                pending?.complete(s)
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
        }
    }

    private val binderReceived = Shizuku.OnBinderReceivedListener { refreshStatus() }
    private val binderDead = Shizuku.OnBinderDeadListener {
        service = null
        refreshStatus()
    }
    private val permissionResult = Shizuku.OnRequestPermissionResultListener { _, _ -> refreshStatus() }

    init {
        Shizuku.addBinderReceivedListenerSticky(binderReceived)
        Shizuku.addBinderDeadListener(binderDead)
        Shizuku.addRequestPermissionResultListener(permissionResult)
        refreshStatus()
    }

    /**
     * Versione del servizio privilegiato per Shizuku: deve cambiare a ogni aggiornamento
     * dell'app, altrimenti il server Shizuku riusa un record obsoleto dell'installazione
     * precedente ("unable to find token", osservato sull'emulatore) e il servizio non parte.
     * Deriva dalla data di installazione dell'APK, combinata con la versione dell'interfaccia.
     */
    private fun serviceVersion(): Int {
        val installed = runCatching {
            appContext.packageManager.getPackageInfo(appContext.packageName, 0).lastUpdateTime / 1000
        }.getOrDefault(0L)
        return ((installed % 1_000_000L) * 100 + PrivilegedService.SERVICE_VERSION).toInt()
    }

    fun isShizukuInstalled(): Boolean = SHIZUKU_PACKAGES.any { pkg ->
        runCatching { appContext.packageManager.getPackageInfo(pkg, 0) }.isSuccess
    }

    fun shizukuVersionName(): String? = SHIZUKU_PACKAGES.firstNotNullOfOrNull { pkg ->
        runCatching { appContext.packageManager.getPackageInfo(pkg, 0).versionName }.getOrNull()
    }

    /**
     * Stato del motore. Tollerante alle race di Shizuku: il binder arriva su un thread binder
     * mentre l'app si avvia, e tra pingBinder() e checkSelfPermission() l'interfaccia del
     * servizio può non essere ancora pronta (IllegalStateException "binder haven't been
     * received", osservata sull'emulatore: crash all'avvio). In quel caso lo stato è
     * NOT_RUNNING e viene ricalcolato dal listener di binder ricevuto.
     */
    fun refreshStatus(): EngineStatus {
        val s = try {
            when {
                !Shizuku.pingBinder() -> if (isShizukuInstalled()) EngineStatus.NOT_RUNNING else EngineStatus.NOT_INSTALLED
                Shizuku.isPreV11() -> EngineStatus.NOT_RUNNING
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> EngineStatus.READY
                Shizuku.shouldShowRequestPermissionRationale() -> EngineStatus.PERMISSION_DENIED
                else -> EngineStatus.PERMISSION_REQUIRED
            }
        } catch (e: RuntimeException) {
            // IllegalStateException (binder non ancora pronto) o binder morto durante la chiamata
            EngineStatus.NOT_RUNNING
        }
        _status.value = s
        return s
    }

    /** uid del server Shizuku: 0 = root, 2000 = shell (ADB). null se non raggiungibile. */
    fun serverUid(): Int? = runCatching { Shizuku.getUid() }.getOrNull()

    fun requestPermission(requestCode: Int = 1001) {
        try {
            if (Shizuku.pingBinder() && Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                Shizuku.requestPermission(requestCode)
            }
        } catch (_: RuntimeException) {
            refreshStatus()
        }
    }

    /**
     * Restituisce il servizio collegato, avviandolo se necessario.
     *
     * Il primo avvio crea un processo app_process tramite Shizuku: su un telefono appena
     * riavviato o sotto carico può richiedere decine di secondi (misurati oltre 15 s
     * sull'emulatore). Richieste concorrenti condividono lo stesso collegamento in corso.
     */
    suspend fun await(timeoutMs: Long = BIND_TIMEOUT_MS): IPrivilegedService {
        service?.let { if (it.asBinder().pingBinder()) return it }
        check(refreshStatus() == EngineStatus.READY) { "Motore privilegiato non pronto: ${_status.value}" }
        val deferred = synchronized(lock) {
            pending?.takeIf { it.isActive } ?: CompletableDeferred<IPrivilegedService>().also {
                pending = it
                Shizuku.bindUserService(userServiceArgs, connection)
            }
        }
        return try {
            withTimeout(timeoutMs) { deferred.await() }
        } catch (e: TimeoutCancellationException) {
            // Il prossimo tentativo ripartirà con un nuovo collegamento.
            synchronized(lock) { if (pending === deferred) pending = null }
            throw IllegalStateException("Servizio privilegiato non avviato entro ${timeoutMs / 1000} s", e)
        }
    }

    fun unbind() {
        runCatching { Shizuku.unbindUserService(userServiceArgs, connection, true) }
        service = null
    }

    companion object {
        const val BIND_TIMEOUT_MS = 90_000L

        /** Package dell'app Shizuku (upstream RikkaApps e fork compatibili usano lo stesso id). */
        val SHIZUKU_PACKAGES = listOf("moe.shizuku.privileged.api")

        @Volatile private var instance: PrivilegedClient? = null

        fun get(context: Context): PrivilegedClient =
            instance ?: synchronized(this) {
                instance ?: PrivilegedClient(context.applicationContext).also { instance = it }
            }
    }
}
