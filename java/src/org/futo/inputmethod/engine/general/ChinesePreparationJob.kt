package org.futo.inputmethod.engine.general

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.futo.inputmethod.latin.uix.isDirectBootUnlocked

/** Prepare installed Chinese layouts even if Android hasn't bound the keyboard yet. */
class ChinesePreparationJob : JobService() {
    companion object {
        private const val TAG = "ChinesePreparationJob"
        private const val JOB_ID = 15782789

        @JvmStatic
        fun schedule(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
            // Replace a pending request when setup installs more resources. The job
            // reads the latest settings and never needs network access.
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, ChinesePreparationJob::class.java))
                .setMinimumLatency(0) // Android 7 and 8 require at least one scheduling constraint.
                .build()
            try {
                if(scheduler.schedule(job) != JobScheduler.RESULT_SUCCESS) {
                    Log.w(TAG, "Could not schedule dictionary preparation")
                }
            } catch(e: IllegalStateException) {
                Log.w(TAG, "Job scheduler unavailable, will prepare on use", e)
            }
        }
    }

    private var work: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        if(!isDirectBootUnlocked) return false
        work = CoroutineScope(Dispatchers.Main).launch {
            try {
                ChinesePreparation.preload(applicationContext)
            } finally {
                if(isActive) jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        return true
    }

    override fun onDestroy() {
        work?.cancel()
        super.onDestroy()
    }
}
