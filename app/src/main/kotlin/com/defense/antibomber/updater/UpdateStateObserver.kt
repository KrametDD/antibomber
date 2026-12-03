package com.defense.antibomber.updater

import android.app.Activity
import android.app.Application
import android.os.Bundle
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference

class UpdateStateObserver(
    activity: Activity,
    private val stateFlow: StateFlow<UpdateState>,
    private val onState: (Activity, UpdateState) -> Unit,
    private val onDetached: () -> Unit = {},
    mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
) {
    private val application: Application? = activity.application
    private val activityRef = WeakReference(activity)
    private val scope = CoroutineScope(SupervisorJob() + mainDispatcher)
    private var collectJob: Job? = null
    private var detached = false

    private val lifecycleCallbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

        override fun onActivityDestroyed(destroyedActivity: Activity) {
            val target = activityRef.get()
            if (target == null || destroyedActivity === target) {
                detach()
            }
        }
    }

    fun isAttachedTo(activity: Activity): Boolean {
        return !detached && activityRef.get() === activity && !activity.isDestroyed
    }

    fun start() {
        val target = activityRef.get()
        if (detached || !isActivityAlive(target)) {
            detach()
            return
        }
        if (collectJob != null) return

        application?.registerActivityLifecycleCallbacks(lifecycleCallbacks)
        collectJob = scope.launch {
            stateFlow.collect { state ->
                val current = activityRef.get()
                if (!isActivityAlive(current) || current == null) {
                    detach()
                    return@collect
                }
                onState(current, state)
            }
        }
    }

    fun detach() {
        if (detached) return
        detached = true
        application?.unregisterActivityLifecycleCallbacks(lifecycleCallbacks)
        collectJob?.cancel()
        collectJob = null
        scope.cancel()
        onDetached()
    }

    private fun isActivityAlive(activity: Activity?): Boolean {
        return activity != null && !activity.isFinishing && !activity.isDestroyed
    }

    fun interface StateListener {
        fun onState(activity: Activity, state: UpdateState)
    }

    companion object {
        @JvmStatic
        fun observe(
            activity: Activity,
            manager: UpdateManager,
            listener: StateListener,
            onDetached: Runnable,
        ): UpdateStateObserver {
            return UpdateStateObserver(
                activity = activity,
                stateFlow = manager.state,
                onState = { ui, state -> listener.onState(ui, state) },
                onDetached = { onDetached.run() },
            ).also { it.start() }
        }
    }
}
