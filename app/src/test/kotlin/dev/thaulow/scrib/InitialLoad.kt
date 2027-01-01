package dev.thaulow.scrib

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.job
import kotlinx.coroutines.test.TestDispatcher

@OptIn(ExperimentalCoroutinesApi::class)
internal fun MainViewModel.awaitInitialLoad(mainDispatcher: TestDispatcher) {
  // The load is the last coroutine the view model starts, and reads the files on a real IO thread.
  val load =
    viewModelScope.coroutineContext.job.children
      .last()
  val deadline = System.nanoTime() + 5_000_000_000
  while (!load.isCompleted) {
    check(System.nanoTime() < deadline) { "Initial load did not finish" }
    mainDispatcher.scheduler.runCurrent()
    Thread.sleep(1)
  }
}
