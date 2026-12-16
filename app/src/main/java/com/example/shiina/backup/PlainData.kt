package com.example.shiina.backup

import com.example.shiina.settings.KeyCipher
import com.example.shiina.settings.KeystoreKeyCipher
import javax.crypto.AEADBadTagException

/**
 * The ledger for the files that older builds stored **in plaintext** on purpose
 * (memory, profile, task memory — see `docs/shiina-parity-todo.md` A43): which paths
 * they are, which keystore alias they use, and the one helper that tells an old
 * unversioned file apart from a fresh one.
 *
 * A43 turned that around: those files are sealed again with the keystore key and
 * are excluded from Android backup, so all this file still does is
 *
 * - [legacyPlain] — recognise a legacy file: decrypts the pre-envelope blob (the
 *   alias is unchanged, so an old ciphertext still opens), and answers null when
 *   the bytes were never ciphertext. The stores read such a file once and rewrite
 *   it through [com.example.shiina.core.secure.SecretEnvelope], which is idempotent
 *   because sealed values carry a version marker and plaintext does not.
 * - [cipher] — the keystore cipher for an alias, for callers that only know the
 *   alias (in-app export). It encrypts for real; nothing here writes plaintext.
 *
 * The paths below are mirrored in `res/xml/backup_rules.xml` and
 * `res/xml/data_extraction_rules.xml`, which keep them out of cloud backup and
 * device transfer.
 */
object PlainData {
    /** Files (relative to `filesDir`) that older builds kept in plaintext → the alias that seals them now. */
    val FILES: Map<String, String> = mapOf(
        "memory/memory.bin" to ALIAS,
        "memory/profile.bin" to ALIAS,
        "task_memory/task_memory.bin" to ALIAS,
    )

    /** Every keystore alias mentioned in [FILES]. */
    val ALIASES: Set<String> = FILES.values.toSet()

    /**
     * D3/M17: prefs values that are sealed with a keystore alias, as
     * prefs-file -> (key, alias) pairs. [BackupPrefs.encryptedKeys] folds these
     * in, so this table and the backup registry cannot drift apart.
     *
     * Empty today, honestly: the remaining sealed stores in this tree (voice
     * credentials in `shiina_voice`, call credentials/personas/records in
     * `shiina_calls`, provider keys and env vars) each seal *fields inside a
     * JSON document*, which is neither of the two registered shapes
     * ([BackupPrefs.Shape.WHOLE] for a value that is one sealed text,
     * [BackupPrefs.Shape.JSON_MAP] for a JSON object of sealed texts). They are
     * therefore excluded from a backup whole rather than carried, and the media
     * service keys — which do use the JSON-map shape — are registered directly
     * in [BackupPrefs.SECRET_KEYS].
     */
    val PREFS: Map<String, Pair<String, String>> = emptyMap()

    /** Keystore cipher for [alias]. The alias must not change: changing it would orphan files sealed with it. */
    fun cipher(alias: String): KeyCipher = KeystoreKeyCipher(alias)

    /**
     * A pre-envelope file: [data] decrypts → it was ciphertext from an older build, so this is
     * its content; it does not decrypt (authentication fails, or it is shorter than an IV) →
     * the bytes were never ciphertext, i.e. the file is plaintext and the caller keeps it as is.
     *
     * A keystore that is temporarily unusable (locked, busy) throws instead of answering "that's
     * plaintext": callers retry later rather than quarantining a perfectly good file.
     */
    fun legacyPlain(data: ByteArray, cipher: KeyCipher): ByteArray? = try {
        cipher.decrypt(data)
    } catch (e: AEADBadTagException) {
        null // auth failed: this was plaintext
    } catch (e: IllegalArgumentException) {
        null // too short to be ciphertext
    } catch (e: java.security.ProviderException) {
        null // provider rejected the buffer shape: not ciphertext
    } catch (e: javax.crypto.ShortBufferException) {
        null // provider rejected the buffer shape: not ciphertext
    }

    private const val ALIAS = "shiina-memory"
}
