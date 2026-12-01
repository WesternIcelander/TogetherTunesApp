package io.siggi.togethertunes.shared.upload

import io.siggi.togethertunes.shared.platform.bytesOfData
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSFileManager
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableData
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSURLSessionDataDelegateProtocol
import platform.Foundation.NSURLSessionDataTask
import platform.Foundation.NSURLSessionTask
import platform.Foundation.NSUUID
import platform.Foundation.appendData
import platform.Foundation.create
import platform.Foundation.setHTTPMethod
import platform.Foundation.setValue
import platform.Foundation.writeToFile
import platform.darwin.NSObject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Sends upload chunks on a background `URLSession` (iOS; the same on macOS, where it simply works in the foreground):
 * the system carries a chunk on while the app is suspended and wakes the app when it is through, so the next chunk is
 * sent then, and an upload keeps going in the background. Each chunk is written to a temporary file (background
 * sessions upload from files only) and removed once answered.
 *
 * [identifier] names the session (one per app). When the system wakes the app for the session's events, the app
 * delegate hands its completion handler to [handleEvents]; it is called once the session has delivered them.
 * [background] false uses an ordinary session (tests, where there is no app to wake).
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
class BackgroundUploadTransport(val identifier: String, background: Boolean = true) : UploadTransport {
    private class Pending(
        val onSent: (Long) -> Unit,
        val done: (TransportAnswer?, String?) -> Unit,
        val file: String,
        val data: NSMutableData = NSMutableData(),
    )

    private val pending = HashMap<ULong, Pending>()
    private var eventsDone: (() -> Unit)? = null

    private val delegate = object : NSObject(), NSURLSessionDataDelegateProtocol {
        override fun URLSession(
            session: NSURLSession,
            task: NSURLSessionTask,
            didSendBodyData: Long,
            totalBytesSent: Long,
            totalBytesExpectedToSend: Long,
        ) {
            pending[task.taskIdentifier]?.onSent?.invoke(totalBytesSent)
        }

        override fun URLSession(session: NSURLSession, dataTask: NSURLSessionDataTask, didReceiveData: NSData) {
            pending[dataTask.taskIdentifier]?.data?.appendData(didReceiveData)
        }

        override fun URLSession(session: NSURLSession, task: NSURLSessionTask, didCompleteWithError: NSError?) {
            val p = pending.remove(task.taskIdentifier) ?: return
            NSFileManager.defaultManager.removeItemAtPath(p.file, null)
            val response = task.response as? NSHTTPURLResponse
            if (didCompleteWithError != null || response == null) {
                p.done(null, didCompleteWithError?.localizedDescription ?: "No answer")
                return
            }
            val text = bytesOfData(p.data).decodeToString()
            val retry = response.allHeaderFields["Retry-After"]?.toString()
            p.done(TransportAnswer(response.statusCode.toInt(), text, retry), null)
        }

        override fun URLSessionDidFinishEventsForBackgroundURLSession(session: NSURLSession) {
            val f = eventsDone
            eventsDone = null
            f?.invoke()
        }
    }

    // Callbacks come on the main queue, where the uploads run.
    private val session: NSURLSession = NSURLSession.sessionWithConfiguration(
        if (background) {
            NSURLSessionConfiguration.backgroundSessionConfigurationWithIdentifier(identifier).apply {
                // Not discretionary: the user is waiting for the upload; the system may still pace chunks in the background.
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
        // Chunks of an earlier run of the app (it was ended meanwhile) have nobody waiting for them: the upload resumes
        // from what the server has when the file is picked again.
        session.getAllTasksWithCompletionHandler { tasks ->
            tasks?.forEach { t -> (t as? NSURLSessionTask)?.let { if (pending[it.taskIdentifier] == null) it.cancel() } }
        }
    }

    /** The system woke the app for this session's events: [completion] is called once they are delivered. */
    fun handleEvents(completion: () -> Unit) {
        eventsDone = completion
    }

    override suspend fun send(method: String, url: String, headers: Map<String, String>, body: ByteArray, onSent: (Long) -> Unit): TransportAnswer {
        val file = NSTemporaryDirectory() + "tt-chunk-" + NSUUID().UUIDString + ".bin" // not-ui
        if (!dataOf(body).writeToFile(file, atomically = true)) throw IllegalStateException("The chunk couldn't be written")
        val target = NSURL.URLWithString(url) ?: throw IllegalArgumentException("Bad URL")
        val request = NSMutableURLRequest(target)
        request.setHTTPMethod(method)
        for ((k, v) in headers) request.setValue(v, forHTTPHeaderField = k)
        return suspendCancellableCoroutine { cont ->
            val task = session.uploadTaskWithRequest(request, fromFile = NSURL.fileURLWithPath(file))
            pending[task.taskIdentifier] = Pending(onSent, { answer, error ->
                if (answer != null) cont.resume(answer) else cont.resumeWithException(IllegalStateException(error ?: "No answer"))
            }, file)
            cont.invokeOnCancellation {
                // On the main queue like the delegate, so pending is only touched there.
                NSOperationQueue.mainQueue.addOperationWithBlock {
                    pending.remove(task.taskIdentifier)
                    NSFileManager.defaultManager.removeItemAtPath(file, null)
                }
                task.cancel()
            }
            task.resume()
        }
    }

    private fun dataOf(bytes: ByteArray): NSData {
        if (bytes.isEmpty()) return NSData()
        return bytes.usePinned { NSData.create(bytes = it.addressOf(0), length = bytes.size.toULong()) }
    }
}
