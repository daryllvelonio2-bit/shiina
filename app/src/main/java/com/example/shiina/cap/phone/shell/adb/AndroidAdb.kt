package com.example.shiina.cap.phone.shell.adb

import com.example.shiina.diagnostics.DiagLog

import android.content.Context
import android.net.ssl.SSLSockets
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.example.shiina.core.device.adb.AdbIdentity
import com.example.shiina.core.device.adb.AdbIdentitySource
import com.example.shiina.core.device.adb.AdbKeyStore
import com.example.shiina.core.device.adb.AdbTls
import com.example.shiina.core.device.adb.KeyingMaterialExporter
import com.example.shiina.core.device.adb.WrappedKeyFile
import com.example.shiina.device.DeviceProfiles
import java.io.File
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.net.ssl.SSLException

/** ADB identity and TLS on Android: the key is wrapped with an AES key from the Keystore and stored in the app's private directory; key export goes through the platform TLS stack. */
object AndroidAdb {
    private const val KEYSTORE = "AndroidKeyStore"
    private const val WRAP_ALIAS = "shiina_adb_key_wrap"
    private const val TAG = "ShiinaAdbKey"

    // On-device export passes no context; in TLS 1.3 an empty context gives the same result as no context (RFC 8446 section 7.5).
    // The platform export API requires Android 12; the built-in shell itself is also only enabled from 12 onward.
    val exporter = KeyingMaterialExporter { socket, label, length ->
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) throw SSLException("keying material export needs Android 12")
        SSLSockets.exportKeyingMaterial(socket, label, ByteArray(0), length) ?: throw SSLException("keying material export failed")
    }

    @Volatile private var source: AdbIdentitySource? = null

    /** The single identity source for this process: pairing and connecting both take from here and get the same key. */
    fun identities(context: Context): AdbIdentitySource = source ?: synchronized(this) {
        source ?: AdbIdentitySource(keyStore(context), { "shiina@${DeviceProfiles.identity.modelName}" }) { msg, e -> DiagLog.warn(TAG, msg, e) }.also { source = it }
    }

    /** Identity for connecting; throws [com.example.shiina.core.device.adb.AdbKeyUnreadableException] when the stored key cannot be read. */
    fun identity(context: Context): AdbIdentity = identities(context).forConnect()

    /** Identity for pairing: replaces the key with a new one when the stored key cannot be read (see [AdbIdentitySource.forPairing]). */
    fun pairingIdentity(context: Context): AdbIdentity = identities(context).forPairing()

    fun tls(identity: AdbIdentity) = AdbTls(identity, exporter)

    /** Deletes the key and this process's cache (for "unpair"); the authorization record on the device side must be revoked by the user in system settings. */
    fun forget(context: Context) = identities(context).forget()

    /** Key file + the Keystore key wrapping it: both are deleted together when cleared. */
    private fun keyStore(context: Context): AdbKeyStore {
        val file = WrappedKeyFile(File(context.applicationContext.noBackupFilesDir, "adb/adbkey.bin")) { wrappingKey() }
        return object : AdbKeyStore by file {
            override fun clear() {
                file.clear()
                runCatching { KeyStore.getInstance(KEYSTORE).apply { load(null) }.deleteEntry(WRAP_ALIAS) }
            }
        }
    }

    private fun wrappingKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (ks.getKey(WRAP_ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(WRAP_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }
}
