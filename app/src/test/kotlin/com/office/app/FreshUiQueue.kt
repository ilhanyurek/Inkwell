package com.office.app

import androidx.compose.ui.platform.AndroidUiDispatcher
import org.robolectric.pluginapi.TestEnvironmentLifecyclePlugin
import kotlin.coroutines.ContinuationInterceptor

/**
 * Robolectric empties the main thread's queue between two tests, and Compose's own queue on top of it then waits forever for
 * the message that was thrown away: in all later tests of the same process, state written between two frames was never
 * applied and the screen never came to rest. This finishes what is left in Compose's queue before each test.
 * (Named in META-INF/services, so it needs no mention in the tests.)
 */
class FreshUiQueue : TestEnvironmentLifecyclePlugin {
    override fun onSetupApplicationState() {
        val type = AndroidUiDispatcher::class.java
        // The first test of a process makes the queue itself, once there is a main thread to work on.
        val made = type.getDeclaredField("Main\$delegate").apply { isAccessible = true }.get(null) as Lazy<*>
        if (!made.isInitialized()) return
        val queue = AndroidUiDispatcher.Main[ContinuationInterceptor]!!
        val waiting = type.getDeclaredField("toRunTrampolined").apply { isAccessible = true }.get(queue) as Collection<*>
        val run = type.getDeclaredMethod("performTrampolineDispatch").apply { isAccessible = true }
        do runCatching { run.invoke(queue) } while (waiting.isNotEmpty())
        type.getDeclaredField("scheduledTrampolineDispatch").apply { isAccessible = true }.setBoolean(queue, false)
        type.getDeclaredField("scheduledFrameDispatch").apply { isAccessible = true }.setBoolean(queue, false)
    }
}
