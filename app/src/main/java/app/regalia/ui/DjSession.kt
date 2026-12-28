package app.regalia.ui

import app.regalia.domain.DjSetBlock

data class DjUiState(
    val loading: Boolean = false,
    val switching: Boolean = false,
    val replenishing: Boolean = false,
    val error: Int? = null,
    val currentSet: DjSetBlock? = null,
    val upcomingSet: DjSetBlock? = null,
    val setHistory: List<DjSetBlock> = emptyList(),
    val activeRequest: String? = null,
    val autoMixEnabled: Boolean = true
)
