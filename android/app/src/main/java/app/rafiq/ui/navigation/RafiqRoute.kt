package app.rafiq.ui.navigation

import kotlinx.serialization.Serializable

sealed interface RafiqRoute {
    @Serializable
    data class Pairing(val canNavigateBack: Boolean = false) : RafiqRoute

    @Serializable
    data object Tasks : RafiqRoute

    @Serializable
    data class TaskDetail(val taskId: String) : RafiqRoute

    @Serializable
    data class TaskDiff(val taskId: String) : RafiqRoute

    @Serializable
    data class TaskFile(val taskId: String, val path: String) : RafiqRoute

    @Serializable
    data object Approvals : RafiqRoute

    @Serializable
    data object Chat : RafiqRoute

    @Serializable
    data object Settings : RafiqRoute

    @Serializable
    data object AiProviderSettings : RafiqRoute

    @Serializable
    data object About : RafiqRoute

    @Serializable
    data object FakeScenarios : RafiqRoute

    @Serializable
    data object Diagnostics : RafiqRoute
}
