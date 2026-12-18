package app.stillwater.ui

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * The scope a view model gets by default: the same as lifecycle's own viewModelScope, which the view model
 * cancels when it is cleared.
 *
 * View models that collect Room flows take their scope as a parameter so that tests can pass one that doesn't
 * run on Dispatchers.Main (#113). Room resumes those collectors from its own executor threads, even after the
 * view model is cleared, and a resume that reads Dispatchers.Main while a test calls `Dispatchers.resetMain()`
 * makes resetMain throw "Dispatchers.Main is used concurrently with setting it".
 */
internal fun mainViewModelScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
