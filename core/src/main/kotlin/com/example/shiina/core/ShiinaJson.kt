package com.example.shiina.core

import kotlinx.serialization.json.Json

/**
 * Process-wide shared kotlinx [Json] instances (IMP-016/017).
 *
 * Every `Json { ... }` allocation used to be private to its defining class or
 * object, so the same configuration was rebuilt dozens of times. These are the
 * shared counterparts, grouped by effective configuration: migrate a site only
 * when its config matches exactly — behavior (known-keys handling, default/null
 * emission, leniency, pretty printing) is preserved by construction.
 *
 * kotlinx `Json` is thread-safe and immutable after construction, so sharing
 * one instance across callers (including :app, which depends on :core) is safe.
 * Tenant-specific configs (class discriminators, coerce-input-values, custom
 * pretty indent, strict unknown-key rejection) stay local by design.
 */
object ShiinaJson {
    /** `Json { ignoreUnknownKeys = true }` — the default for model/MCP/remote responses. */
    val lenientKeys: Json = Json { ignoreUnknownKeys = true }

    /** `Json { ignoreUnknownKeys = true; encodeDefaults = true }` — stored files that must round-trip defaults. */
    val lenientKeysEncodeDefaults: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    /** `Json { ignoreUnknownKeys = true; encodeDefaults = false }` — compact payloads that omit defaults. */
    val lenientKeysNoDefaults: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    /** `Json { ignoreUnknownKeys = true; explicitNulls = false }` — payloads that omit null fields entirely. */
    val lenientKeysNoNulls: Json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    /** `Json { explicitNulls = false }` — strict keys, null fields omitted. */
    val noNulls: Json = Json { explicitNulls = false }

    /** `Json { encodeDefaults = true }` — strict keys, defaults always emitted. */
    val encodeDefaults: Json = Json { encodeDefaults = true }

    /** `Json { encodeDefaults = false }` — strict keys, defaults omitted. */
    val noDefaults: Json = Json { encodeDefaults = false }

    /** `Json { prettyPrint = true }` — human-readable documents, strict keys. */
    val pretty: Json = Json { prettyPrint = true }
}
