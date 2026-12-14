package fileorganizer.app.ui.screens

import fileorganizer.app.utils.AdHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

// Keep identity equality: two operations can have exactly the same translated message.
internal class OperationResult(
    val message: String,
    val succeeded: Boolean = false,
    val acknowledged: Boolean = false
)

internal class OperationResultState(
    private val onSuccess: suspend () -> Unit = AdHelper::recordSuccess
) {
    private val current = MutableStateFlow<OperationResult?>(null)
    val outcome = current.asStateFlow()

    suspend fun publish(result: OperationResult) {
        if (result.succeeded && !result.acknowledged) onSuccess()
        current.value = result
    }

    suspend fun success(message: String) = publish(OperationResult(message, succeeded = true))

    fun failure(message: String) {
        current.value = OperationResult(message)
    }

    fun clear() {
        current.value = null
    }

    fun dismiss(result: OperationResult) {
        current.compareAndSet(result, null)
    }

    // Only the first confirmation of this result can offer an ad.
    // Preserve the saved-file shortcut until the user starts a new task.
    fun confirm(result: OperationResult): Boolean {
        if (!result.succeeded) {
            dismiss(result)
            return false
        }
        if (result.acknowledged) return false
        val acknowledged = OperationResult(result.message, succeeded = true, acknowledged = true)
        return current.compareAndSet(result, acknowledged)
    }
}
