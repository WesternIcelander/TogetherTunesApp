package io.siggi.togethertunes.shared.jobs

import io.ktor.http.HttpMethod
import io.ktor.http.URLBuilder
import io.ktor.http.encodeURLPathPart
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.model.ItemDetails
import io.siggi.togethertunes.shared.session.AccountSession
import kotlinx.serialization.Serializable

// The encode jobs lists (the web's `jobs.ts` / `jobtext.ts`; ../plan/docs/library-and-ingest.md#encode-jobs-page):
// `GET /api/jobs` (the items in the caller's library) and, for Administration's Jobs, `GET /api/admin/jobs` (every
// job, with logs, Retry and Cancel), with the same rows. The server checks every rule again.

/** Which list (`?state=`). */
object JobListState {
    /** Running, then the queue in the order the workers take it. */
    const val ACTIVE = "active"

    /** The unresolved failures. */
    const val FAILED = "failed"

    /** Finished in the last 24 hours. */
    const val DONE = "done"
}

/** A job row's item. */
@Serializable
data class JobItem(
    val id: String,
    /** `audio` or `video`. */
    val kind: String = "",
    val title: String = "",
    val artist: String? = null,
    /** [io.siggi.togethertunes.shared.api.model.ItemSource]. */
    val source: String = "",
    /** [io.siggi.togethertunes.shared.api.model.ItemStatus]. */
    val status: String = "",
    val error: String? = null,
)

/** One row of the jobs lists (`JobRow`). */
@Serializable
data class JobRow(
    val id: String,
    /** [io.siggi.togethertunes.shared.api.model.JobKind]. */
    val kind: String,
    /** `quick` or `quality`. */
    val tier: String? = null,
    /** [io.siggi.togethertunes.shared.api.model.JobState]. */
    val state: String,
    val progress: Double = 0.0,
    val attempts: Int = 0,
    val createdAt: Long = 0,
    val startedAt: Long? = null,
    val finishedAt: Long? = null,
    /** 1-based place in the whole queue (queued jobs only). */
    val position: Int? = null,
    /** A running job's step now (live), with that step's own progress. */
    val step: String? = null,
    val stepProgress: Double? = null,
    val item: JobItem,
)

/** A page of a jobs list; [paused] only for the active list (low disk space holds the queue back). */
@Serializable
data class JobPage(val items: List<JobRow> = emptyList(), val nextCursor: String? = null, val paused: Boolean = false)

/** The jobs lists' server calls (tests pass fakes). */
interface JobsApi {
    /** `GET <base>?state=…&cursor=…&limit=…`. */
    suspend fun jobs(state: String, cursor: String?, limit: Int): JobPage

    /** `GET /api/items/{id}`: the item, for whether it offers Retry (`you.canRetry`). */
    suspend fun item(id: String): ItemDetails

    /** `POST /api/items/{id}/retry`: fetch a failed item again. */
    suspend fun retryItem(id: String)
}

/** A job with its log's tail (`GET /api/admin/jobs/{id}`; only the log is read). */
@Serializable
data class JobDetail(val id: String = "", val log: String? = null)

/** Administration's Jobs (*admin.jobs*): every job's log, Retry and Cancel, on `/api/admin/jobs`. */
interface AdminJobsApi : JobsApi {
    /** `GET <base>/{id}`: the job with its log. */
    suspend fun job(id: String): JobDetail

    /** `POST <base>/{id}/retry`: a failed job again (a new job of the same kind and tier). */
    suspend fun retryJob(id: String)

    /** `POST <base>/{id}/cancel`: drops a queued job. */
    suspend fun cancelJob(id: String)
}

/**
 * [JobsApi] through an account's API client; [base] is `/api/jobs` (the Encodes screen) or `/api/admin/jobs`
 * ([ADMIN_JOBS], where the [AdminJobsApi] calls work; on `/api/jobs` the server has none).
 */
class SessionJobsApi(private val api: ApiClient, private val base: String = USER_JOBS) : AdminJobsApi {
    constructor(session: AccountSession) : this(session.api)

    override suspend fun jobs(state: String, cursor: String?, limit: Int): JobPage {
        val url = URLBuilder("http://localhost$base")
        url.parameters["state"] = state
        if (cursor != null) url.parameters["cursor"] = cursor
        url.parameters["limit"] = limit.toString()
        return api.request(HttpMethod.Get, url.build().encodedPathAndQuery, JobPage.serializer())
    }

    override suspend fun item(id: String): ItemDetails = api.request(HttpMethod.Get, ITEMS + id.encodeURLPathPart(), ItemDetails.serializer())

    override suspend fun retryItem(id: String) = api.send(HttpMethod.Post, ITEMS + id.encodeURLPathPart() + "/retry")

    override suspend fun job(id: String): JobDetail = api.request(HttpMethod.Get, base + "/" + id.encodeURLPathPart(), JobDetail.serializer())

    override suspend fun retryJob(id: String) = api.send(HttpMethod.Post, base + "/" + id.encodeURLPathPart() + "/retry")

    override suspend fun cancelJob(id: String) = api.send(HttpMethod.Post, base + "/" + id.encodeURLPathPart() + "/cancel")

    companion object {
        /** The Encodes screen's list: the items in the caller's library. */
        const val USER_JOBS = "/api/jobs"

        /** Administration's Jobs: every job. */
        const val ADMIN_JOBS = "/api/admin/jobs"
        private const val ITEMS = "/api/items/"
    }
}
