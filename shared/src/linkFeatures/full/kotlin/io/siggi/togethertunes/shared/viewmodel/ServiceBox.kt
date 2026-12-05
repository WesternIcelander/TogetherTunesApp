package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.ExtraApis
import io.siggi.togethertunes.shared.admin.ServiceAdminApi
import io.siggi.togethertunes.shared.admin.ServiceStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// Administration → Settings' online video service box (the web's `youtubeservice.ts`, in generic words), full builds
// only (PLAN.md A12). The store build's [AdminSettingsExtras] (src/linkFeatures/store/) has no box.

/** The online video service box. */
data class ServiceBoxState(
    val status: String = FrameViewModel.LOADING,
    val versions: List<String> = emptyList(),
    val provider: String? = null,
    val lastUpdate: String? = null,
    val lastUpdateWarning: Boolean = false,
    val canUpdate: Boolean = false,
    val canShowLog: Boolean = false,
    val busy: Boolean = false,
    /** What Update now or Test connection said, and whether it is good. */
    val result: String? = null,
    val resultOk: Boolean = true,
    val log: String? = null,
    val error: String? = null,
)

/** Administration → Settings' link feature parts. */
class AdminSettingsExtras internal constructor(settings: AdminSettingsViewModel, apis: ExtraApis) {
    /** The online video service box, or null without its server calls. */
    val service: ServiceBoxViewModel? = apis.serviceAdmin?.let { ServiceBoxViewModel(it, settings) }

    internal suspend fun load() {
        service?.loadService()
    }

    internal fun needsPoll(): Boolean = service?.needsPoll() == true

    internal suspend fun pollOnce() {
        service?.loadService()
    }
}

/** The online video service box: its status, Update now, Show update log and Test connection. */
class ServiceBoxViewModel internal constructor(private val api: ServiceAdminApi, private val settings: AdminSettingsViewModel) {
    private val mutableState = MutableStateFlow(ServiceBoxState())

    /** What the box shows. */
    val state: StateFlow<ServiceBoxState> = mutableState.asStateFlow()

    private var service: ServiceStatus? = null

    private fun update(f: (ServiceBoxState) -> ServiceBoxState) {
        if (!settings.isClosed) mutableState.value = f(mutableState.value)
    }

    internal suspend fun loadService() {
        val s = try {
            api.serviceStatus()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            update { it.copy(status = ServiceBoxRules.SERVICE_TITLE + ": " + settings.errorText(e), canUpdate = false, canShowLog = false) }
            return
        }
        service = s
        val last = ServiceBoxRules.lastUpdateText(s)
        val usable = s.configured && s.reachable
        update {
            it.copy(
                status = ServiceBoxRules.serviceStatusText(s),
                versions = ServiceBoxRules.versionLines(s),
                provider = ServiceBoxRules.providerText(s),
                lastUpdate = last?.first,
                lastUpdateWarning = last?.second == true,
                canUpdate = usable && !ServiceBoxRules.updating(s),
                canShowLog = usable,
            )
        }
        settings.pollNow()
    }

    internal fun needsPoll(): Boolean = service?.let(ServiceBoxRules::updating) == true

    private fun serviceAction(block: suspend () -> Unit) {
        if (settings.isClosed || mutableState.value.busy) return
        update { it.copy(busy = true, error = null) }
        settings.launchExtra {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update { it.copy(error = settings.errorText(e)) }
            } finally {
                update { it.copy(busy = false) }
            }
        }
    }

    /** Update now: the service fetches and tests newer tools; the box polls while it updates. */
    fun updateService() = serviceAction {
        val text = ServiceBoxRules.startedText(api.updateService())
        update { it.copy(result = text, resultOk = true) }
        loadService()
    }

    /** Show update log. */
    fun showServiceLog() = serviceAction {
        val text = ServiceBoxRules.logText(api.serviceLog())
        update { it.copy(log = text) }
    }

    /** Test connection: the URL and token in the form (saved or not), else the stored ones. */
    fun testService() = serviceAction {
        val url = settings.drafts[ServiceBoxRules.SERVICE_URL]?.text?.trim()?.ifEmpty { null }
        val token = settings.drafts[ServiceBoxRules.SERVICE_TOKEN]?.text?.trim()?.ifEmpty { null }
        update { it.copy(result = ServiceBoxRules.TESTING, resultOk = true) }
        val t = try {
            api.testService(url, token)
        } catch (e: Exception) {
            update { it.copy(result = null) }
            throw e
        }
        val (text, ok) = ServiceBoxRules.testText(t)
        update { it.copy(result = text, resultOk = ok) }
    }
}
