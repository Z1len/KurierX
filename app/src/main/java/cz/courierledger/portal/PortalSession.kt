package cz.courierledger.portal

import android.content.Context
import android.content.Intent
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal typealias Readings = Map<String, PortalReview.Reading>

internal data class PortalState(
    val owner: String = "",
    val running: Boolean = false,
    val frames: Int = 0,
    val draft: Readings = emptyMap(),
    val checked: Set<String> = emptySet(),
    val message: String = ""
)

/** Single main-thread writer. Raw frames, recognized text and projection grants are never retained here. */
internal object PortalSession {
    private val current = MutableStateFlow(PortalState())
    val state = current.asStateFlow()
    private val open = MutableStateFlow(false)
    val navigation = open.asStateFlow()
    // A grant belongs to one session. A late service callback must not affect
    // a different account or the next capture, even if the owner is the same.
    private var sequence = 0L
    var activeId: Long? = null
        private set

    fun route(intent: Intent?) {
        if (Build.VERSION.SDK_INT >= 34 && intent?.getBooleanExtra("open_portal_ocr", false) == true) {
            intent.removeExtra("open_portal_ocr")
            open.value = true
        }
    }
    fun show() { if (Build.VERSION.SDK_INT >= 34) open.value = true }
    fun routed() { open.value = false }

    fun bind(context: Context, owner: String) {
        if (current.value.owner == owner) return
        activeId = null
        if (current.value.running) PortalCaptureService.stop(context)
        current.value = PortalState(owner)
    }

    fun starting(owner: String): Long? {
        if (owner.isBlank() || owner != current.value.owner || current.value.running) return null
        activeId = ++sequence
        current.value = PortalState(owner, running = true, message = "Открываем окно…")
        return activeId
    }
    fun started(id: Long) {
        if (id != activeId) return
        current.value = current.value.copy(running = true, message = "Просматривайте разделы портала")
    }
    fun observed(id: Long, fields: Map<String, String>, capturedAt: Long) {
        val prior = current.value
        if (id != activeId || !prior.running || prior.owner.isEmpty()) return
        val draft = PortalReview.observe(prior.draft, fields, capturedAt)
        current.value = prior.copy(frames = prior.frames + 1, draft = draft)
    }
    fun ended(id: Long, message: String) {
        if (id != activeId) return
        activeId = null
        val s = current.value
        current.value = s.copy(running = false, message = message,
            checked = s.draft.filterValues { !it.changed }.keys.toSet())
    }
    fun toggle(owner: String, field: String) {
        val s = current.value
        if (s.owner != owner || s.running || field !in s.draft) return
        current.value = s.copy(checked = if (field in s.checked) s.checked - field else s.checked + field)
    }
    fun reset(owner: String) {
        if (owner == current.value.owner && !current.value.running) current.value = PortalState(owner)
    }
}
