package app.stillwater.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.stillwater.ai.models.ModelSpec
import app.stillwater.ai.optimize.Optimizer
import app.stillwater.ai.optimize.OptimizerPlan
import app.stillwater.ai.optimize.OptimizerState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** The confirmation before a run. */
internal sealed interface PlanState {
    data object None : PlanState
    data object Loading : PlanState
    data class Ready(val plan: OptimizerPlan) : PlanState
    data object Failed : PlanState
}

internal sealed interface UndoState {
    data object None : UndoState
    data object Working : UndoState

    /** These must be downloaded again first; the person decides. */
    data class NeedsDownload(val missing: List<ModelSpec>) : UndoState
    data object Done : UndoState
    data object Failed : UndoState
}

/** Keeps the confirmation and an undo in progress while the device is turned or the person looks elsewhere in the app. */
internal class OptimizerViewModel(private val optimizer: Optimizer) : ViewModel() {
    val state: StateFlow<OptimizerState> = optimizer.state

    private val _plan = MutableStateFlow<PlanState>(PlanState.None)
    val plan: StateFlow<PlanState> = _plan.asStateFlow()

    private val _undo = MutableStateFlow<UndoState>(UndoState.None)
    val undo: StateFlow<UndoState> = _undo.asStateFlow()
    private var undoJob: Job? = null

    fun prepare() {
        if (_plan.value == PlanState.Loading) return
        _undo.value = UndoState.None
        _plan.value = PlanState.Loading
        viewModelScope.launch {
            _plan.value = try {
                PlanState.Ready(optimizer.plan())
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                PlanState.Failed
            }
        }
    }

    fun closePlan() { _plan.value = PlanState.None }

    fun start(accepted: Set<String>) {
        _plan.value = PlanState.None
        optimizer.start(accepted)
    }

    fun stop() = optimizer.stop()

    fun dismiss() = optimizer.dismiss()

    fun undo(downloadMissing: Boolean = false) {
        if (_undo.value == UndoState.Working) return
        _undo.value = UndoState.Working
        undoJob = viewModelScope.launch {
            _undo.value = try {
                val missing = optimizer.undo(downloadMissing)
                when {
                    missing.isEmpty() -> {
                        // "All set" no longer describes the setup.
                        if (optimizer.state.value is OptimizerState.Finished) optimizer.dismiss()
                        UndoState.Done
                    }
                    downloadMissing -> UndoState.Failed
                    else -> UndoState.NeedsDownload(missing)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                UndoState.Failed
            }
        }
    }

    /** Stops an undo that's downloading, or declines the download. */
    fun cancelUndo() {
        undoJob?.cancel()
        _undo.value = UndoState.None
    }
}
