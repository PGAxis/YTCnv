package com.pg_axis.ytcnv.models

import android.content.Context
import androidx.annotation.Keep
import com.pg_axis.ytcnv.utils.StringUtils.isValidId
import dev.pgaxis.axs.AxsFile

@Keep
internal data class SavedDownload(
    val id: String,
    val plan: DownloadPlan,
    val paused: Boolean,
    val hadProgress: Boolean
)

internal class QueueStore(context: Context) {
    @Keep
    data class QueueData(var items: List<SavedDownload> = emptyList())

    private val axsFile = AxsFile(context.filesDir.resolve("download_queue.axs").path).apply { open() }
    private val boundQueue = axsFile.bind(QueueData())

    fun read(): List<SavedDownload> = boundQueue.get().items.filter { isValidId(it.id) }

    fun write(queue: List<Video>) {
        val entries = queue.mapNotNull { video ->
            val plan = video.plan ?: return@mapNotNull null
            SavedDownload(video.id, plan, video.isPaused, video.progressLost || video.hasPartialData)
        }
        boundQueue.setValue(QueueData::items, entries)
    }
}
