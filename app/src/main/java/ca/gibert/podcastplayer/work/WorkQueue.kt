package ca.gibert.podcastplayer.work

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Starts "runner" workers: one WorkManager job that works through a queue kept in the database,
 * instead of one job per item. One job per item made every item start at once and then wait on an
 * in-process lock, holding the app's job slots and background job time while doing nothing, until
 * the system stopped them; the items then sat waiting.
 */
object WorkQueue {
    private val lock = Mutex()

    /**
     * Makes sure a runner named [name] looks at its queue after now. A runner already waiting to
     * start is replaced (so it picks up the constraints in [request]); one that is running gets a
     * follow-up run after it, in case it has already looked at the queue for the last time.
     */
    suspend fun kick(context: Context, name: String, request: () -> OneTimeWorkRequest) = lock.withLock {
        val workManager = WorkManager.getInstance(context)
        val infos = workManager.getWorkInfosForUniqueWorkFlow(name).first()
        val running = infos.any { it.state == WorkInfo.State.RUNNING }
        val waiting = infos.any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }
        when {
            running && waiting -> Unit
            running -> workManager.enqueueUniqueWork(name, ExistingWorkPolicy.APPEND_OR_REPLACE, request())
            else -> workManager.enqueueUniqueWork(name, ExistingWorkPolicy.REPLACE, request())
        }
    }
}
