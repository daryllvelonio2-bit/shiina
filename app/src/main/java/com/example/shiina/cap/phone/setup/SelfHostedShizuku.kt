package com.example.shiina.cap.phone.setup

import android.content.Context
import android.content.pm.PackageManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import com.example.shiina.core.device.adb.AdbPublicKey
import com.example.shiina.core.device.adb.LocalAdbShell
import com.example.shiina.core.workspace.AtomicFiles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import java.util.zip.ZipFile

/**
 * Lets Shiina start Shizuku itself after a reboot, using its own ADB identity.
 *
 * The PC is still needed once per boot to put adbd into TCP mode (EMUI does not let
 * a shell process set persist.adb.tcp.port); after that Shiina connects to adbd on
 * 127.0.0.1, presents its Keystore-backed key, and runs Shizuku's own `rish` loader.
 * Nothing here starts Shizuku by reflection or modifies Shizuku's private files.
 */
class SelfHostedShizuku(
    context: Context,
    private val shizukuRunning: () -> Boolean,
    private val refreshShizuku: () -> Unit,
) {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    data class State(
        val keyReady: Boolean = false,
        val authorized: Boolean = false,
        val shizukuRunning: Boolean = false,
        val busy: Boolean = false,
        val autoStart: Boolean = false,
        val lastMessage: String? = null,
    )

    private val _state = MutableStateFlow(State(autoStart = autoStartFile().exists()))
    val state: StateFlow<State> = _state.asStateFlow()

    @Volatile private var monitorStarted = false
    @Volatile private var lastStartAttempt = 0L

    private val dir: File? get() = app.getExternalFilesDir(null)?.let { File(it, DIR) }

    private fun keyStore(): KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    private fun keyPair(): Pair<PrivateKey, String>? {
        // EMUI's adbd refuses to persist keys from its authorization dialog (the
        // prompt returns even with "Always allow"), so prefer a key the PC already
        // authorized, copied into the app's private files as PKCS#8 PEM.
        val imported = importedKeyPair()
        if (imported != null) return imported
        val ks = keyStore()
        if (!ks.containsAlias(KEY_ALIAS)) return null
        val privateKey = ks.getKey(KEY_ALIAS, null) as? PrivateKey ?: return null
        val publicKey = ks.getCertificate(KEY_ALIAS)?.publicKey as? RSAPublicKey ?: return null
        val base64 = Base64.getEncoder().encodeToString(AdbPublicKey.encode(publicKey))
        return privateKey to base64
    }

    private fun importedKeyPair(): Pair<PrivateKey, String>? {
        val file = File(app.filesDir, IMPORTED_KEY)
        if (!file.exists()) return null
        val pubFile = File(app.filesDir, IMPORTED_PUB)
        if (!pubFile.exists()) return null
        return runCatching {
            val pem = file.readText()
                .replace("-----BEGIN PRIVATE KEY-----", "")
                .replace("-----END PRIVATE KEY-----", "")
                .replace(Regex("\\s"), "")
            val private = KeyFactory.getInstance("RSA")
                .generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(pem)))
            val base64 = pubFile.readText().trim().substringBefore(' ').substringBefore('\t')
            private to base64
        }.getOrElse {
            Log.w(TAG, "cannot read imported ADB key", it)
            null
        }
    }

    private fun createKey() {
        val ks = keyStore()
        if (ks.containsAlias(KEY_ALIAS)) return
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_SIGN,
        )
            .setKeySize(2048)
            // ADB signs the 20-byte token with SHA1withRSA; SHA256 is included so the
            // same key can be used for other local shell auth if needed.
            .setDigests(KeyProperties.DIGEST_SHA1, KeyProperties.DIGEST_SHA256)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_PKCS1)
            .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
            .build()
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, ANDROID_KEYSTORE)
            .apply { initialize(spec) }
            .generateKeyPair()
    }

    private fun adb(): LocalAdbShell? {
        val (privateKey, publicKey) = keyPair() ?: return null
        return LocalAdbShell(privateKey, publicKey)
    }

    private fun prepareFiles() {
        val target = dir ?: error("external files dir unavailable")
        target.mkdirs()
        val pub = keyPair()?.second ?: error("ADB key unavailable")
        AtomicFiles.write(File(target, PUB_FILE), "$pub shiina-self-host\n".toByteArray(), durable = false)
        writeRishFiles(target)
    }

    private fun writeRishFiles(target: File) {
        val rish = File(target, "rish")
        val dex = File(target, "rish_shizuku.dex")
        if (rish.exists() && dex.exists()) return
        val info = try {
            app.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
        } catch (_: PackageManager.NameNotFoundException) {
            error("Shizuku is not installed")
        }
        val apk = info.applicationInfo?.sourceDir ?: error("Shizuku APK path unavailable")
        ZipFile(apk).use { zip ->
            for ((name, out) in listOf("assets/rish" to rish, "assets/rish_shizuku.dex" to dex)) {
                val entry = zip.getEntry(name) ?: error("Shizuku APK is missing $name")
                zip.getInputStream(entry).use { input ->
                    AtomicFiles.write(out, input.readBytes(), durable = false)
                }
            }
        }
        rish.setReadable(true, false)
        dex.setReadable(true, false)
        if (android.os.Build.VERSION.SDK_INT >= 34) dex.setWritable(false, false)
    }

    private fun autoStartFile(): File = File(app.getExternalFilesDir(null), AUTO_FLAG)

    fun setAutoStart(enabled: Boolean) {
        val f = autoStartFile()
        if (enabled) {
            runCatching { f.writeText("1\n") }
        } else {
            runCatching { if (f.exists()) f.delete() }
        }
        _state.value = _state.value.copy(autoStart = enabled)
        if (enabled) startMonitor()
    }

    /** Polls only while auto-start is on: re-start after Shizuku dies or the phone reboots, at most once per 30 s. */
    private fun startMonitor() {
        if (monitorStarted) return
        monitorStarted = true
        scope.launch {
            while (true) {
                delay(10_000L)
                if (!_state.value.autoStart || shizukuRunning() || _state.value.busy) continue
                if (android.os.SystemClock.elapsedRealtime() - lastStartAttempt < 30_000L) continue
                lastStartAttempt = android.os.SystemClock.elapsedRealtime()
                start()
            }
        }
    }

    /** Called when the app starts or the Shizuku binder dies; only acts when the user enabled auto-start. */
    fun autoStartIfEnabled() {
        if (!_state.value.autoStart) return
        startMonitor()
        if (!shizukuRunning()) scope.launch { start() }
    }

    /** Generate the key, export rish, and test the ADB authorization (adbd prompts on first use). */
    fun prepare() = scope.launch {
        mutex.withLock {
            setBusy(true)
            try {
                withContext(Dispatchers.IO) {
                    createKey()
                    prepareFiles()
                    val result = try {
                        adb()?.run(LocalAdbShell.withExitCode("echo shiina-adb-ready"))
                    } catch (e: Exception) {
                        // Not authorized yet (dialog pending) or adbd TCP is off: both are
                        // recoverable, neither is a preparation failure of the key/files.
                        _state.value = _state.value.copy(
                            keyReady = keyPair() != null,
                            authorized = false,
                            lastMessage = "Approve the 'Allow USB debugging' dialog, or plug in once and run: adb tcpip 5555",
                        )
                        return@withContext
                    } ?: error("ADB identity unavailable")
                    val authorized = result.output.contains("shiina-adb-ready")
                    _state.value = _state.value.copy(
                        keyReady = true,
                        authorized = authorized,
                        lastMessage = if (authorized) "ADB authorized; Shiina can start Shizuku itself"
                        else "Approve the 'Allow USB debugging' dialog, then retry",
                    )
                    if (authorized) {
                        // One tap sets up the whole laptop-free path: remember auto-start
                        // (monitor + app-start + boot restore now bring Shizuku up alone)
                        // and start it right away so phone control works immediately.
                        setAutoStart(true)
                        startBlockingCapture()
                    }
                }
            } catch (e: Exception) {
                _state.value = _state.value.copy(
                    keyReady = keyPair() != null,
                    lastMessage = e.message ?: "Preparation failed",
                )
            } finally {
                setBusy(false)
            }
        }
    }

    /** Inline start used right after a successful prepare (already holding [mutex]). */
    private suspend fun startBlockingCapture() {
        runCatching { startBlockingInner() }
    }

    /** Lock-free rish start; callers hold [mutex] (or use [startBlocking] which takes it). Returns whether Shizuku is running afterwards. */
    private suspend fun startBlockingInner(): Boolean {
        var started = false
        try {
            withContext(Dispatchers.IO) {
                createKey()
                prepareFiles()
                val shell = adb() ?: error("ADB identity unavailable")
                val target = dir ?: error("external files dir unavailable")
                val rish = File(target, "rish").absolutePath
                val command = "RISH_APPLICATION_ID=com.android.shell sh $rish -c 'echo shizuku-started'"
                val result = shell.run(LocalAdbShell.withExitCode(command))
                started = result.output.contains("shizuku-started") || shizukuRunning()
                refreshShizuku()
                _state.value = _state.value.copy(
                    authorized = true,
                    shizukuRunning = shizukuRunning(),
                    lastMessage = if (started) "Shizuku started by Shiina; phone control is ready without a PC"
                    else result.output.trim().ifEmpty { "Shizuku did not start" },
                )
            }
        } catch (e: Exception) {
            _state.value = _state.value.copy(lastMessage = e.message ?: "Could not start Shizuku")
        }
        return started || shizukuRunning()
    }

    /** Run Shizuku's own rish loader over our ADB connection; this starts its privileged service. */
    fun start() = scope.launch { startBlocking() }

    /**
     * Blocking form of [start] for the helper watchdog, which already runs on IO and
     * holds its launch lock: runs the same rish command inline and reports whether
     * Shizuku is running afterwards. Also refreshes the Shizuku platform state.
     */
    suspend fun startBlocking(): Boolean {
        setBusy(true)
        try {
            return mutex.withLock { startBlockingInner() }
        } finally {
            setBusy(false)
        }
    }

    fun refresh() {
        _state.value = _state.value.copy(
            keyReady = keyPair() != null,
            shizukuRunning = shizukuRunning(),
            autoStart = autoStartFile().exists(),
        )
    }

    private fun setBusy(value: Boolean) {
        _state.value = _state.value.copy(busy = value)
    }

    companion object {
        private const val TAG = "ShiinaSelfShizuku"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "shiina-self-shizuku-adb"
        private const val IMPORTED_KEY = "adbkey-pk8.pem"
        private const val IMPORTED_PUB = "adbkey.pub"
        private const val DIR = "shizuku"
        private const val PUB_FILE = "adbkey.pub"
        private const val AUTO_FLAG = "shizuku-auto-start"
        private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
    }
}
