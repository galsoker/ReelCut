package il.reelcut.app.platform

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

sealed interface ExportStatus {
    data object Idle : ExportStatus
    data class Running(val projectId: String, val stage: String, val progress: Float) : ExportStatus
    /** [location]: content:// Uri on Android, file path on desktop. */
    data class Done(val projectId: String, val location: String, val displayPath: String) : ExportStatus
    data class Failed(val projectId: String, val message: String) : ExportStatus
}

object ExportState {
    private val _status = MutableStateFlow<ExportStatus>(ExportStatus.Idle)
    val status: StateFlow<ExportStatus> = _status
    fun set(s: ExportStatus) { _status.value = s }
    fun reset() { _status.value = ExportStatus.Idle }
}
