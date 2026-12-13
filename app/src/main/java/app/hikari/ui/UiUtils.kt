package app.hikari.ui

import androidx.compose.material3.SnackbarHostState
import app.hikari.util.readableMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

fun CoroutineScope.launchCatching(snackbar: SnackbarHostState, block: suspend CoroutineScope.() -> Unit): Job = launch {
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        snackbar.showSnackbar(e.readableMessage())
    }
}
