package com.example.shiina.settings

/**
 * The free (in-sandbox) provider's visuals, in one place.
 *
 * The provider is named "Free" everywhere and its models are tagged
 * "From sandbox" in every picker. No other name appears in visuals; the
 * wire identifiers (kind, base URL, headers) stay untouched underneath.
 *
 * A provider saved before the rename may still carry the old display name;
 * [displayName] maps it (and the plain name) to "Free", and [tag] maps a
 * free provider's tag to "From sandbox". Detection is by factory kind, so
 * a renamed copy still reads as free.
 */
object FreeProvider {

    /** True when [provider] is the free (in-sandbox) provider, by kind or by stored name/URL. */
    fun isFree(provider: StoredProvider): Boolean =
        ProviderModelFactory.kindOf(provider) == ProviderModelFactory.KIND_ZEN_FREE

    /** True when [info] (the settings UI row) is the free provider. */
    fun isFree(info: ProviderInfo): Boolean =
        ProviderModelFactory.kindOf(StoredProvider(info.name, info.baseUrl, "", info.models, info.kind)) ==
            ProviderModelFactory.KIND_ZEN_FREE

    /** The name to show for a saved provider row: "Free" for the free provider. */
    fun displayName(name: String): String =
        if (name.equals(ProviderModelFactory.FREE_PROVIDER_NAME, ignoreCase = true) ||
            name.contains("opencode", ignoreCase = true)
        ) {
            ProviderModelFactory.FREE_PROVIDER_NAME
        } else {
            name
        }

    /** Picker tag for one provider row: "From sandbox" for free, "From <name>" otherwise. */
    fun tag(provider: StoredProvider): String =
        if (isFree(provider)) ProviderModelFactory.FREE_TAG
        else "From ${displayName(provider.name)}"

    /** Picker tag for a settings [ProviderInfo] row. */
    fun tag(info: ProviderInfo): String =
        if (isFree(info)) ProviderModelFactory.FREE_TAG
        else "From ${displayName(info.name)}"
}
