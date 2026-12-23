package com.pg_axis.ytcnv.models

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.pg_axis.ytcnv.PopupType
import com.pg_axis.ytcnv.settings.SettingsSave
import com.pg_axis.ytcnv.utils.DownloadNotificationService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

object DownloadQueue {

    enum class Phase { IDLE, RETRIEVING, DOWNLOADING }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    var videoQueue by mutableStateOf<List<Video>>(emptyList())
        private set

    var activeVideo by mutableStateOf<Video?>(null)
        private set

    var phase by mutableStateOf(Phase.IDLE)
        private set

    private val runnableHead: Video?
        get() = videoQueue.firstOrNull()?.takeUnless { it.isPaused }

    private var queueRunning = false
    private var activeJob: Job? = null
    private var interruptedForQueueChange = false

    private var keepAliveHolders = 0
    private lateinit var store: QueueStore

    fun restore(context: Context, callbacks: VideoCallbacks) {
        if (::store.isInitialized) return
        val appContext = context.applicationContext
        // Clean up only files from previous sessions, never a long-paused live transfer.
        val sessionStart = System.currentTimeMillis()
        scope.launch(Dispatchers.IO) { Video.cleanupOrphanedTempFiles(appContext, sessionStart) }
        store = QueueStore(appContext)
        videoQueue = store.read().mapIndexed { index, saved ->
            Video(saved.id, appContext, QueueCallbacks(callbacks)).apply {
                with(saved.plan) {
                    configure(target, isNative, qualityIndex, preferredAudioBitrate, title, author)
                }
                progressLost = saved.hadProgress
                // Ask before restarting an interrupted download, even if it was
                // still preparing and had no bytes to lose.
                isPaused = saved.paused || index == 0
            }
        }
        if (videoQueue.isNotEmpty()) store.write(videoQueue)
    }

    /** Call when a title/author dialog opens (app is in the foreground). Pair with [releaseKeepAlive]. */
    fun acquireKeepAlive(context: Context, notificationId: Int) {
        val first = keepAliveHolders++ == 0
        if (!first || queueRunning) return
        val appContext = context.applicationContext
        DownloadNotificationService.setProgressType(false)
        ContextCompat.startForegroundService(
            appContext,
            DownloadNotificationService.startIntent(appContext, notificationId)
        )
    }

    /** Call when the dialog closes, AFTER enqueue() if the user confirmed. */
    fun releaseKeepAlive(context: Context) {
        if (keepAliveHolders > 0) keepAliveHolders--
        if (keepAliveHolders == 0 && !queueRunning) {
            val appContext = context.applicationContext
            appContext.stopService(Intent(appContext, DownloadNotificationService::class.java))
        }
    }

    fun enqueue(context: Context, video: Video, callbacks: VideoCallbacks) {
        // The share sheet can be the first entry point after a restart.
        restore(context, callbacks)
        video.attachCallbacks(QueueCallbacks(callbacks))
        videoQueue = videoQueue + video
        processQueue(context.applicationContext)
    }

    // A paused head blocks the queue. If the head changes, wait for the old
    // worker to close its streams before starting the new one.
    private fun processQueue(appContext: Context) {
        store.write(videoQueue)
        val head = runnableHead
        if (queueRunning) {
            if (activeVideo !== head && activeVideo?.isSaving == false) {
                interruptedForQueueChange = true
                activeJob?.cancel()
            }
            return
        }
        if (head == null) return
        queueRunning = true
        val settings = SettingsSave.getInstance(appContext)
        settings.isDownloadRunning = true

        scope.launch {
            try {
                while (true) {
                    val next = runnableHead ?: break
                    interruptedForQueueChange = false
                    activeVideo = next

                    val job = launch { next.download { store.write(videoQueue) } }
                    activeJob = job
                    job.join()
                    activeJob = null

                    // A canceled item still in the queue was paused or displaced.
                    // Keep its ranges even if it moved back during cancellation.
                    if (!interruptedForQueueChange || next.isDownloaded || next !in videoQueue) {
                        dequeue(next)
                        store.write(videoQueue)
                        scope.launch(Dispatchers.IO) { next.discardFiles() }
                    }
                    phase = Phase.IDLE
                }
            } finally {
                activeJob = null
                activeVideo = null
                phase = Phase.IDLE
                queueRunning = false
                settings.isDownloadRunning = false
                if (keepAliveHolders == 0) {
                    appContext.stopService(Intent(appContext, DownloadNotificationService::class.java))
                }
            }
        }
    }

    fun move(context: Context, fromUid: Long, toUid: Long) {
        val list = videoQueue.toMutableList()
        val from = list.indexOfFirst { it.uid == fromUid }
        val to = list.indexOfFirst { it.uid == toUid }
        if (from < 0 || to < 0 || from == to) return
        list.add(to, list.removeAt(from))
        videoQueue = list
        processQueue(context.applicationContext)
    }

    fun togglePause(context: Context, video: Video) {
        if (video !in videoQueue || video.isSaving) return
        video.isPaused = !video.isPaused
        processQueue(context.applicationContext)
    }

    private fun dequeue(video: Video) {
        videoQueue = videoQueue.filter { it !== video }
    }

    fun remove(context: Context, video: Video) {
        if (video !in videoQueue || video.isSaving) return
        dequeue(video)
        if (video !== activeVideo) {
            scope.launch(Dispatchers.IO) { video.discardFiles() }
        }
        processQueue(context.applicationContext)
    }

    fun cancelActive(context: Context) {
        activeVideo?.let { remove(context, it) }
    }

    private class QueueCallbacks(private val delegate: VideoCallbacks) : VideoCallbacks {
        override fun onLoadStarted() = delegate.onLoadStarted()
        override fun onLoadFinished() = delegate.onLoadFinished()

        override fun onDownloadStarted() {
            phase = Phase.RETRIEVING
            delegate.onDownloadStarted()
        }

        override fun onDownloadInProgress() {
            phase = Phase.DOWNLOADING
            delegate.onDownloadInProgress()
        }

        override fun onDownloadFinished(savedUri: Uri?, isAudio: Boolean) = delegate.onDownloadFinished(savedUri, isAudio)
        override fun onFailed() = delegate.onFailed()
        override fun onCanceled() = delegate.onCanceled()
        override fun showPopup(title: String, message: String, type: PopupType) = delegate.showPopup(title, message, type)

        override fun offerKeepPartialDownload(sizeBytes: Long, streamLabel: String, onChoice: (Boolean) -> Unit) =
            delegate.offerKeepPartialDownload(sizeBytes, streamLabel, onChoice)

        override fun offerDownloadWithoutMargin(availableBytes: Long, requiredBytesWithoutMargin: Long, onChoice: (Boolean) -> Unit) =
            delegate.offerDownloadWithoutMargin(availableBytes, requiredBytesWithoutMargin, onChoice)

        override fun stopService() {}
    }
}