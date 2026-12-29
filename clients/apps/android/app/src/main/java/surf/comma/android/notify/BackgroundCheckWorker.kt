package surf.comma.android.notify

import android.content.Context
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import surf.comma.android.R
import surf.comma.android.auth.AuthGraph
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit

/**
 * Runs [BackgroundCheck] about every 15 minutes (the shortest period the system gives), also after the process is
 * gone. The system may run it later than that while the device is idle.
 */
class BackgroundCheckWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val app = applicationContext
        // The app on screen shows these itself.
        if (ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return Result.success()
        val notifier = ReplyNotifier(app).also { it.createChannels() }
        if (!notifier.canPost()) return Result.success()
        val auth = AuthGraph.get(app)
        val core = AuthGraph.core(app) ?: return Result.success()
        auth.start()
        val scope = withTimeoutOrNull(SESSION_WAIT_MILLIS) { auth.conversationScope.filterNotNull().first() }
            ?: return Result.success()
        BackgroundCheck(core, notifier, SharedCheckMemory(app), { count ->
            app.getString(R.string.app_name) to
                app.resources.getQuantityString(R.plurals.notify_new_replies, count, count)
        }).run(scope)
        return Result.success()
    }

    companion object {
        private const val NAME = "background-check"
        private const val SESSION_WAIT_MILLIS = 20_000L

        /** Keeps the check scheduled while [wanted]: signed in, with notifications on. */
        fun schedule(context: Context, wanted: Boolean) {
            val work = WorkManager.getInstance(context)
            if (!wanted) {
                work.cancelUniqueWork(NAME)
                return
            }
            val request = PeriodicWorkRequestBuilder<BackgroundCheckWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            work.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
