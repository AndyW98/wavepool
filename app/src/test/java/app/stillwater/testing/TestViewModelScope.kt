package app.stillwater.testing

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.UnconfinedTestDispatcher

/**
 * A viewModelScope for tests that runs work at once on the calling thread, as `Dispatchers.setMain(
 * UnconfinedTestDispatcher())` did, without touching Dispatchers.Main. Pass it to a view model's `scope`
 * instead of calling setMain/resetMain: Room's threads keep resuming a cleared view model's collectors, and
 * one that reads Dispatchers.Main during resetMain fails the test (#113).
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun testViewModelScope(): CoroutineScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher())
