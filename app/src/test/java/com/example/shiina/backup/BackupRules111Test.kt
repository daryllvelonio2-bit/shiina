package com.example.shiina.backup

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * IMP-111 — source-scan guard (pure JVM, no Android): system backup is off
 * (`allowBackup="false"`), and both rule files exclude every secret store
 * named by the item — OAuth tokens, the device PIN store, API-key stores,
 * env/websearch files — plus the keystore-bound stores added by audit
 * (sealed MCP/relay/companion tokens, channel tokens, sealed memory).
 *
 * Working directory is the app module (`src/main/...`), like
 * NetworkSecurity112Test. Comments are stripped so explanatory text naming
 * removed attributes cannot false-positive.
 */
class BackupRules111Test {

    private val manifest = File("src/main/AndroidManifest.xml")
    private val backupRules = File("src/main/res/xml/backup_rules.xml")
    private val extractionRules = File("src/main/res/xml/data_extraction_rules.xml")

    private fun codeText(f: File): String {
        val out = StringBuilder()
        var inComment = false
        for (line in f.readLines()) {
            var text = line
            if (inComment) {
                val end = text.indexOf("-->")
                if (end < 0) continue
                text = text.substring(end + 3)
                inComment = false
            }
            val start = text.indexOf("<!--")
            if (start >= 0) {
                val end = text.indexOf("-->", start + 4)
                if (end < 0) {
                    out.appendLine(text.substring(0, start))
                    inComment = true
                } else {
                    out.appendLine(text.substring(0, start) + text.substring(end + 3))
                }
            } else {
                out.appendLine(text)
            }
        }
        return out.toString()
    }

    /** IMP-111 item stores: prefs names, file paths, and parent directories. */
    private val secretPrefs = listOf(
        "shiina_accounts.xml",          // OAuth account tokens
        "shiina_phone_ops_prefs.xml",   // device/lock-screen PIN
        "shiina_remote_unlock_prefs.xml",
        "shiina_media_keys.xml",
        "shiina_voice.xml",
        "shiina_providers.xml",
        "shiina_settings_prefs.xml",
        "shiina_mcp.xml",
        "shiina_memory.xml",            // sealed memory items
        "shiina_calls.xml",             // sealed call credentials
        "builtin_helper.xml",           // one-time helper passwords
    )

    private val secretFiles = listOf(
        "settings",                     // whole dir: env.json + websearch.json
        "settings/env.json",
        "settings/websearch.json",
        "mcp",                          // servers/relay/companion/token-clients/remote-oauth
        "mcp/servers.json",
        "mcp/relay.json",
        "mcp/companion.json",
        "mcp/token-clients.json",
        "mcp/remote-oauth.bin",
        "channels",                     // channels.json + *-state.json tokens
        "channels/channels.json",
        "projects/shiina-projects.json",
    )

    @Test
    fun sourcesAreFound() {
        assertTrue("app main sources not found (working directory should be app/)", manifest.isFile)
        assertTrue(backupRules.isFile)
        assertTrue(extractionRules.isFile)
    }

    @Test
    fun manifestDisablesSystemBackup() {
        val text = codeText(manifest)
        assertTrue("allowBackup must be false (IMP-111)", text.contains("android:allowBackup=\"false\""))
        assertFalse("allowBackup=true leaks secret stores to cloud backup", text.contains("android:allowBackup=\"true\""))
        // Rule files stay referenced and valid; allowBackup=false is the gate.
        assertTrue(text.contains("android:fullBackupContent=\"@xml/backup_rules\""))
        assertTrue(text.contains("android:dataExtractionRules=\"@xml/data_extraction_rules\""))
    }

    @Test
    fun backupRulesExcludeEverySecretStore() {
        val text = codeText(backupRules)
        secretPrefs.forEach { name ->
            assertTrue("backup_rules must exclude sharedpref/$name", text.contains("domain=\"sharedpref\" path=\"$name\""))
        }
        secretFiles.forEach { path ->
            assertTrue("backup_rules must exclude file/$path", text.contains("domain=\"file\" path=\"$path\""))
        }
    }

    @Test
    fun extractionRulesExcludeEverySecretStoreInBothBlocks() {
        val text = codeText(extractionRules)
        assertTrue(text.contains("<cloud-backup>"))
        assertTrue(text.contains("<device-transfer>"))
        val cloud = text.substringAfter("<cloud-backup>").substringBefore("</cloud-backup>")
        val transfer = text.substringAfter("<device-transfer>").substringBefore("</device-transfer>")
        secretPrefs.forEach { name ->
            assertTrue("cloud-backup must exclude sharedpref/$name", cloud.contains("domain=\"sharedpref\" path=\"$name\""))
            assertTrue("device-transfer must exclude sharedpref/$name", transfer.contains("domain=\"sharedpref\" path=\"$name\""))
        }
        secretFiles.forEach { path ->
            assertTrue("cloud-backup must exclude file/$path", cloud.contains("domain=\"file\" path=\"$path\""))
            assertTrue("device-transfer must exclude file/$path", transfer.contains("domain=\"file\" path=\"$path\""))
        }
    }
}
