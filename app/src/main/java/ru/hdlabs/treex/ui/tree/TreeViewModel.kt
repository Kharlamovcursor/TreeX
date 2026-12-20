package ru.hdlabs.treex.ui.tree

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import ru.hdlabs.treex.data.TreeRepository
import ru.hdlabs.treex.data.settings.SettingsRepository
import ru.hdlabs.treex.domain.graph.SaveBlockedException
import ru.hdlabs.treex.domain.layout.TreeLayoutMode
import java.io.File

class TreeViewModel(
    private val treeRepository: TreeRepository,
    private val settingsRepository: SettingsRepository,
) : ViewModel() {

    private val _state = MutableStateFlow<TreeUiState>(TreeUiState.Loading)
    val state: StateFlow<TreeUiState> = _state.asStateFlow()

    private val _layoutMode = MutableStateFlow(TreeLayoutMode.VERTICAL)
    val layoutMode: StateFlow<TreeLayoutMode> = _layoutMode.asStateFlow()

    init {
        viewModelScope.launch {
            // F1 (план 1.0.61): до первой отрисовки чиним повреждённые связи (одноразовая
            // миграция; без неё битые данные блокируют любые записи и «странно» выглядят).
            runCatching { treeRepository.repairKinship() }
            treeRepository.observe().collect { loadInternal(preserveTransform = true) }
        }
        viewModelScope.launch {
            settingsRepository.settings
                .map { it.treeLayoutMode }
                .distinctUntilChanged()
                .collect { mode ->
                    if (mode != _layoutMode.value) {
                        _layoutMode.value = mode
                        loadInternal(preserveTransform = true)
                    }
                }
        }
    }

    /** Переключает способ отрисовки и сохраняет выбор в настройках. */
    fun setLayoutMode(mode: TreeLayoutMode) {
        if (mode == _layoutMode.value) return
        viewModelScope.launch {
            settingsRepository.update { it.copy(treeLayoutMode = mode) }
        }
    }

    fun reload() {
        viewModelScope.launch { loadInternal(preserveTransform = false) }
    }

    /** Writes current [state] to app-private storage (debug builds). */
    fun dumpDiagnostics(context: Context): File =
        TreeDiagnosticsDump.dumpDiagnostics(context, _state.value)

    private suspend fun loadInternal(preserveTransform: Boolean) {
        val prevTransform = (_state.value as? TreeUiState.Ready)?.transform
        if (!preserveTransform) {
            _state.value = TreeUiState.Loading
        }
        try {
            // F4 (план 1.0.61): якорь раскладки — выбранная карточка, иначе «моя карточка»,
            // иначе первый созданный человек (владелец древа).
            // Предки якоря уходят вверх, потомки — вниз (супруги остаются на одной линии).
            val settings = settingsRepository.settings.first()
            val anchor = (_state.value as? TreeUiState.Ready)?.selectedPersonId?.takeIf { it.isNotBlank() }
                ?: settings.homePersonId.takeIf { it.isNotBlank() }
                ?: firstNonVacantPersonId()
            val ready = TreeReadyBuilder.build(treeRepository.buildGraphSnapshot(), _layoutMode.value, anchor)
            _state.value = ready.copy(
                transform = if (preserveTransform && prevTransform != null) prevTransform else ready.transform,
            )
        } catch (e: SaveBlockedException) {
            _state.value = TreeUiState.Error(
                message = e.issues.joinToString { it.toString() },
                recoverable = true,
            )
        } catch (e: Exception) {
            _state.value = TreeUiState.Error(message = e.message ?: "Не удалось построить древо")
        }
    }

    fun onPersonClick(id: String) {
        updateReady {
            it.copy(
                selectedPersonId = id,
                sheet = BottomSheetState.PersonDetails(id),
            )
        }
        // 1.0.62: тап по карточке делает её якорем и перестраивает дерево
        // (Gramps Graph View; план 1.0.61, п. 5): предки выбранного — выше, потомки — ниже.
        viewModelScope.launch { relayoutForAnchor() }
    }

    /** Перестраивает раскладку от выбранного якоря, сохраняя шторку, трансформацию и выбор. */
    private suspend fun relayoutForAnchor() {
        val cur = _state.value as? TreeUiState.Ready ?: return
        val anchor = cur.selectedPersonId ?: return
        try {
            val ready = TreeReadyBuilder.build(treeRepository.buildGraphSnapshot(), _layoutMode.value, anchor)
            _state.update { state ->
                if (state is TreeUiState.Ready) {
                    state.copy(
                        layout = ready.layout,
                        graph = ready.graph,
                        openLinks = ready.openLinks,
                        error = ready.error,
                    )
                } else {
                    state
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            // Данные с ошибкой — оставляем текущую картинку, не роняем экран.
        }
    }

    private suspend fun firstNonVacantPersonId(): String? =
        treeRepository.observe().first().people
            .filter { !it.vacant && (it.lastName.isNotBlank() || it.firstName.isNotBlank() || it.middleName.isNotBlank()) }
            .minByOrNull { it.createdAtMillis }
            ?.id

    fun onSlotClick(slot: OpenLinkSlotState) {
        updateReady {
            it.copy(
                sheet = BottomSheetState.AddRelative(slot.anchorPersonId, slot.kind),
            )
        }
    }

    fun dismissSheet() {
        updateReady { it.copy(sheet = null) }
    }

    fun onTransform(
        scale: Float,
        offsetX: Float,
        offsetY: Float,
        viewW: Float,
        viewH: Float,
        paddingPx: Float = 48f,
        layoutUnitToPx: Float = 1f,
    ) {
        updateReady { ready ->
            val t = Gestures.clampTransform(
                CanvasTransform(scale, offsetX, offsetY),
                ready.layout.bounds,
                viewW,
                viewH,
                paddingPx,
                layoutUnitToPx,
            )
            ready.copy(transform = t)
        }
    }

    /** Keeps pan/zoom valid after rotation or window inset change (transform scale preserved). */
    fun clampTransformToViewport(viewW: Float, viewH: Float, paddingPx: Float, layoutUnitToPx: Float) {
        updateReady { ready ->
            ready.copy(
                transform = Gestures.clampTransform(
                    ready.transform,
                    ready.layout.bounds,
                    viewW,
                    viewH,
                    paddingPx,
                    layoutUnitToPx,
                ),
            )
        }
    }

    fun fitToScreen(viewW: Float, viewH: Float, paddingPx: Float = 48f, layoutUnitToPx: Float = 1f) {
        updateReady { ready ->
            ready.copy(
                transform = Gestures.fitToScreen(
                    ready.layout.bounds,
                    viewW,
                    viewH,
                    paddingPx,
                    layoutUnitToPx,
                ),
            )
        }
    }

    fun requestAddRelative(anchorPersonId: String, kind: RelativeKind) {
        updateReady {
            it.copy(sheet = BottomSheetState.AddRelative(anchorPersonId, kind))
        }
    }

    private inline fun updateReady(block: (TreeUiState.Ready) -> TreeUiState.Ready) {
        val cur = _state.value
        if (cur is TreeUiState.Ready) {
            _state.update { block(cur) }
        }
    }
}
