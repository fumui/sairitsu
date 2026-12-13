package my.fumui.sairitsu.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking

/**
 * The view models a test made. Call [close] before `Dispatchers.resetMain()`: a request still in flight would come back
 * to a main dispatcher that is gone, and the exception fails whichever test runs next.
 */
class TestViewModels {
    private val viewModels = mutableListOf<ViewModel>()

    fun <T : ViewModel> add(viewModel: T): T = viewModel.also { viewModels += it }

    fun close() = runBlocking { viewModels.forEach { it.viewModelScope.coroutineContext.job.cancelAndJoin() } }
}
