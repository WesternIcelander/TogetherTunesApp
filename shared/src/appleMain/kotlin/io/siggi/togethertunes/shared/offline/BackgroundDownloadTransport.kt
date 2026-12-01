package io.siggi.togethertunes.shared.offline

import io.siggi.togethertunes.shared.api.MediaResponse
import io.siggi.togethertunes.shared.api.MediaTransport
import io.siggi.togethertunes.shared.platform.bytesOfData
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.Foundation.NSError
import platform.Foundation.NSFileHandle
import platform.Foundation.NSFileManager
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionDownloadDelegateProtocol
import platform.Foundation.NSURLSessionDownloadTask
import platform.Foundation.NSURLSessionTask
import platform.Foundation.NSUUID
import platform.Foundation.closeFile
import platform.Foundation.fileHandleForReadingAtPath
import platform.Foundation.readDataOfLength
import platform.Foundation.setHTTPMethod
import platform.Foundation.setValue
import platform.darwin.NSObject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Fetches offline downloads on a background `URLSession` (iOS; PLAN.md A10 "Shared download manager"): the system
 * carries a request on while the app is suspended and wakes the app when it is through, so the download manager
 * writes it into the partial file and asks for the next piece. A download task hands its bytes over only once the
 * request is through (as a file, read and then deleted), so the manager asks for at most
 * [ServerMediaDownloadSource.BACKGROUND_REQUEST_LIMIT] at a time.
 *
 * [identifier] names the session (one per app). When the system wakes the app for the session's events, the app
 * delegate hands its completion handler to [handleEvents]. [background] false uses an ordinary session (tests).
 * Requests of an earlier run of the app are cancelled: the download goes on from its block map when the app runs.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
class BackgroundDownloadTransport(val identifier: String, background: Boolean = true) : MediaTransport {
    private class Answer(val response: NSHTTPURLResponse, val file: String)

    private val pending = HashMap<ULong, (Answer?, String?) -> Unit>()
    private val finished = HashMap<ULong, String>()
    private var eventsDone: (() -> Unit)? = null

    private val delegate = object : NSObject(), NSURLSessionDownloadDelegateProtocol {
        override fun URLSession(session: NSURLSession, downloadTask: NSURLSessionDownloadTask, didFinishDownloadingToURL: NSURL) {
            // The system deletes its file when this returns: moved to a name of our own first.
            val from = didFinishDownloadingToURL.path ?: return
            val to = NSTemporaryDirectory() + "tt-media-" + NSUUID().UUIDString + ".bin" // not-ui
            if (NSFileManager.defaultManager.moveItemAtPath(from, to, null)) finished[downloadTask.taskIdentifier] = to
        }

        override fun URLSession(session: NSURLSession, task: NSURLSessionTask, didCompleteWithError: NSError?) {
            val file = finished.remove(task.taskIdentifier)
            val done = pending.remove(task.taskIdentifier)
            val response = task.response as? NSHTTPURLResponse
            if (done == null || didCompleteWithError != null || response == null || file == null) {
                file?.let { NSFileManager.defaultManager.removeItemAtPath(it, null) }
                done?.invoke(null, didCompleteWithError?.localizedDescription ?: "No answer")
                return
            }
            done(Answer(response, file), null)
        }

        override fun URLSessionDidFinishEventsForBackgroundURLSession(session: NSURLSession) {
            val f = eventsDone
            eventsDone = null
            f?.invoke()
        }
    }

    // Callbacks come on the main queue.
    private val session: NSURLSession = NSURLSession.sessionWithConfiguration(
        if (background) {
            NSURLSessionConfiguration.backgroundSessionConfigurationWithIdentifier(identifier).apply {
                setDiscretionary(false)
                setSessionSendsLaunchEvents(true)
            }
        } else {
            NSURLSessionConfiguration.defaultSessionConfiguration
        },
        delegate,
        NSOperationQueue.mainQueue,
    )

    init {
        session.getAllTasksWithCompletionHandler { tasks ->
            tasks?.forEach { t -> (t as? NSURLSessionTask)?.let { if (pending[it.taskIdentifier] == null) it.cancel() } }
        }
    }

    /** The system woke the app for this session's events: [completion] is called once they are delivered. */
    fun handleEvents(completion: () -> Unit) {
        eventsDone = completion
    }

    override suspend fun <R> get(url: String, headers: Map<String, String>, handle: suspend (MediaResponse) -> R): R {
        val target = NSURL.URLWithString(url) ?: throw IllegalArgumentException("Bad URL")
        val request = NSMutableURLRequest(target)
        request.setHTTPMethod("GET")
        for ((k, v) in headers) request.setValue(v, forHTTPHeaderField = k)
        val answer = suspendCancellableCoroutine { cont ->
            val task = session.downloadTaskWithRequest(request)
            pending[task.taskIdentifier] = { answer, error ->
                if (answer != null) cont.resume(answer) { _, _, _ -> NSFileManager.defaultManager.removeItemAtPath(answer.file, null) }
                else cont.resumeWithException(IllegalStateException(error ?: "No answer"))
            }
            cont.invokeOnCancellation {
                NSOperationQueue.mainQueue.addOperationWithBlock {
                    pending.remove(task.taskIdentifier)
                    finished.remove(task.taskIdentifier)?.let { NSFileManager.defaultManager.removeItemAtPath(it, null) }
                }
                task.cancel()
            }
            task.resume()
        }
        val file = NSFileHandle.fileHandleForReadingAtPath(answer.file)
        try {
            if (file == null) throw IllegalStateException("The download couldn't be read")
            return handle(object : MediaResponse {
                override val status: Int = answer.response.statusCode.toInt()

                override fun header(name: String): String? = answer.response.valueForHTTPHeaderField(name)

                override suspend fun read(buffer: ByteArray, offset: Int, count: Int): Int {
                    if (count == 0) return 0
                    val data = file.readDataOfLength(count.toULong())
                    val bytes = bytesOfData(data)
                    if (bytes.isEmpty()) return -1
                    bytes.copyInto(buffer, offset)
                    return bytes.size
                }
            })
        } finally {
            file?.closeFile()
            NSFileManager.defaultManager.removeItemAtPath(answer.file, null)
        }
    }
}
