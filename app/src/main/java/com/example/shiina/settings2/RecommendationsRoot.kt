package com.example.shiina.settings2

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.example.shiina.settings.ProviderStore
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage

/**
 * P227 Recommendations destination — settings2 root at `Route.Recommendations`
 * (checklist #47 gave it the real route; #55 simplified it in place).
 *
 * There is no recommendation engine in this repo, so this page invents no
 * suggestions. Its rows are built only from the public [ProviderStore] reads:
 * the persisted main model (`loadMainModel`) and, for each saved provider,
 * how many models it holds (`load`). A provider with models but no
 * main-model choice gets the one honest, actionable line the data supports
 * ("no main model chosen yet"); with no providers at all the page says
 * exactly that. Nothing here ranks, scores, or recommends beyond what is
 * stored on this phone — and this page writes nothing: its rows only open
 * the existing destinations that act on that state (the main-model role
 * picker, the providers list, the add-provider directory).
 */
@Composable
fun RecommendationsRoot(
    onBack: () -> Unit,
    onOpenMainModel: () -> Unit = {},
    onOpenProviders: () -> Unit = {},
    onAddProvider: () -> Unit = {},
) {
    val context = LocalContext.current
    val providers = remember(context) { ProviderStore.load(context) }
    val mainModel = remember(context) { ProviderStore.loadMainModel(context) }

    PlainPage(title = "Recommendations", onBack = onBack) {
        GroupLabel("From your saved providers")
        GroupCard {
            if (providers.isEmpty()) {
                ListRow(
                    "No providers yet",
                    subtitle = "Add a provider in Model settings; suggestions come only from what you save.",
                    first = true, chevron = false,
                )
                ListRow("Add a provider") { onAddProvider() }
            } else if (mainModel == null) {
                val withModels = providers.firstOrNull { it.models.isNotEmpty() }
                ListRow(
                    "No main model chosen yet",
                    subtitle = withModels?.let { "${it.name} has ${it.models.size} saved models to pick from." }
                        ?: "Your saved providers hold no models yet.",
                    first = true, chevron = true,
                ) { onOpenMainModel() }
                providers.forEach { provider ->
                    ListRow(
                        provider.name,
                        subtitle = "${provider.models.size} saved models",
                        chevron = true,
                    ) { onOpenProviders() }
                }
            } else {
                ListRow(
                    "Main model",
                    subtitle = mainModel,
                    first = true, chevron = true,
                ) { onOpenMainModel() }
                providers.forEach { provider ->
                    ListRow(
                        provider.name,
                        subtitle = "${provider.models.size} saved models" +
                            if (mainModel in provider.models) " · holds the main model" else "",
                        chevron = true,
                    ) { onOpenProviders() }
                }
            }
        }
        FooterNote("From your saved providers on this phone. Shiina does not rank or fetch suggestions.")
    }
}
