package com.ky7ra.cpkeditor.preview

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ky7ra.cpkeditor.xfbin.GlbLoader
import com.ky7ra.cpkeditor.xfbin.ExternalTextures
import com.ky7ra.cpkeditor.xfbin.LoadCancelled
import com.ky7ra.cpkeditor.xfbin.LoadOptions
import com.ky7ra.cpkeditor.xfbin.XfbinDebug
import com.ky7ra.cpkeditor.xfbin.XfbinErrorKind
import com.ky7ra.cpkeditor.xfbin.XfbinIssue
import com.ky7ra.cpkeditor.xfbin.XfbinLoadResult
import com.ky7ra.cpkeditor.xfbin.XfbinLoader
import com.ky7ra.cpkeditor.xfbin.XfbinReport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Where the previewer gets bytes from: the CPK that is open in the editor. */
interface PreviewSource {
    /** Extracted (decompressed) bytes of [path]; throws when missing or larger than [maxBytes]. */
    fun read(path: String, maxBytes: Long): ByteArray

    /** Path of a file called [fileName] (case-insensitive), preferring one near [nearPath]; null when absent. */
    fun findFile(fileName: String, nearPath: String): String?
}

enum class PreviewTab { Model, Texture, Skeleton }

data class PreviewState(
    val visible: Boolean = false,
    val path: String = "",
    val loading: Boolean = false,
    val stage: String = "",
    val fraction: Float = 0f,
    val result: XfbinLoadResult? = null,
    /** False until the renderer has uploaded the model to the GPU. */
    val gpuReady: Boolean = false,
    val settings: ViewSettings = ViewSettings(),
    val hidden: Set<Int> = emptySet(),
    val tab: PreviewTab = PreviewTab.Model,
    val showIssues: Boolean = false,
    /** Bumped to make the view reset its camera. */
    val resetNonce: Int = 0,
    val fitNonce: Int = 0,
    val notice: String? = null,
) {
    val fileName: String get() = path.substringAfterLast('/')
}

class PreviewViewModel(application: Application) : AndroidViewModel(application) {
    private val _state = MutableStateFlow(PreviewState())
    val state: StateFlow<PreviewState> = _state.asStateFlow()
    private var job: Job? = null
    private var lastProgressNanos = 0L

    /** Starts loading [path] from [source] on a background thread. */
    fun start(path: String, source: PreviewSource) {
        job?.cancel()
        _state.value = PreviewState(visible = true, path = path, loading = true, stage = "Parsing XFBIN...", fraction = 0.01f)
        job = viewModelScope.launch(Dispatchers.Default) {
            val name = path.substringAfterLast('/').substringBeforeLast('.')
            val result = try {
                val bytes = source.read(path, MAX_XFBIN_BYTES)
                val options = LoadOptions(
                    maxTextureSize = MAX_TEXTURE,
                    external = ExternalTextures { fileName ->
                        val found = source.findFile(fileName, path) ?: return@ExternalTextures null
                        source.read(found, MAX_TEXTURE_FILE_BYTES)
                    },
                    progress = { stage, fraction -> progress(stage, fraction) },
                    isCancelled = { !isActive },
                )
                if (path.endsWith(".glb", true)) GlbLoader.load(bytes, name)
                else XfbinLoader.load(bytes, name, options)
            } catch (e: LoadCancelled) {
                return@launch
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                failure(name, "could not read '$path' from the CPK: ${e.message ?: e.javaClass.simpleName}")
            } catch (e: OutOfMemoryError) {
                failure(name, "not enough memory to read '$path'")
            }
            _state.update { s ->
                if (!s.visible || s.path != path) s
                else s.copy(loading = false, result = result, stage = "", fraction = 1f, gpuReady = result.model == null)
            }
        }
    }

    private fun failure(name: String, message: String): XfbinLoadResult {
        val report = XfbinReport()
        val fatal = XfbinIssue(XfbinErrorKind.UNSUPPORTED_STRUCTURE, "file", message, fatal = true)
        report.issues.add(fatal)
        return XfbinLoadResult(name, 0, null, null, report, fatal, emptyList())
    }

    private fun progress(stage: String, fraction: Float) {
        val now = System.nanoTime()
        if (now - lastProgressNanos < 40_000_000L) return
        lastProgressNanos = now
        _state.update { if (it.loading) it.copy(stage = stage, fraction = fraction) else it }
    }

    fun close() {
        job?.cancel()
        job = null
        _state.value = PreviewState()
    }

    fun gpuReady() {
        _state.update { if (it.gpuReady) it else it.copy(gpuReady = true) }
    }

    fun setTab(tab: PreviewTab) = _state.update { it.copy(tab = tab) }
    fun setSettings(s: ViewSettings) = _state.update { it.copy(settings = s) }
    fun update(f: (ViewSettings) -> ViewSettings) = _state.update { it.copy(settings = f(it.settings)) }
    fun resetCamera() = _state.update { it.copy(resetNonce = it.resetNonce + 1) }
    fun fitModel() = _state.update { it.copy(fitNonce = it.fitNonce + 1) }
    fun showIssues(show: Boolean) = _state.update { it.copy(showIssues = show) }
    fun consumeNotice() = _state.update { it.copy(notice = null) }

    fun toggleMesh(index: Int) = _state.update {
        it.copy(hidden = if (index in it.hidden) it.hidden - index else it.hidden + index)
    }

    fun showAllMeshes() = _state.update { it.copy(hidden = emptySet()) }

    fun debugText(): String {
        val r = _state.value.result ?: return "No XFBIN has been loaded yet."
        val app = getApplication<Application>()
        val version = try { app.packageManager.getPackageInfo(app.packageName, 0).versionName ?: "?" } catch (e: Exception) { "?" }
        return XfbinDebug.report(r, "CPK Editor $version, Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT}), ${android.os.Build.MODEL}")
    }

    fun copyDebugInfo() {
        val app = getApplication<Application>()
        val cm = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("XFBIN debug info", debugText()))
        _state.update { it.copy(notice = "Debug info disalin ke clipboard") }
    }

    override fun onCleared() {
        job?.cancel()
    }

    companion object {
        const val MAX_XFBIN_BYTES = 160L * 1024 * 1024
        const val MAX_TEXTURE_FILE_BYTES = 48L * 1024 * 1024
        /** Longest side of a preview texture; larger ones use a smaller mip or are box-filtered. */
        const val MAX_TEXTURE = 1024
    }
}
