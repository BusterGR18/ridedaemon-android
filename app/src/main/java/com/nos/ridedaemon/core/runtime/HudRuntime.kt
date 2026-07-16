package com.nos.ridedaemon.core.runtime

import android.content.Context
import com.nos.ridedaemon.core.hud.HudStreamController

/**
 * Process-wide owner for the HUD controller.
 *
 * The foreground service and Compose UI intentionally share this instance so
 * activity recreation, app switching, or screen locking does not destroy the
 * active encoder/session.
 */
object HudRuntime {
    @Volatile
    private var controllerInstance: HudStreamController? = null

    fun controller(context: Context): HudStreamController {
        controllerInstance?.let { return it }
        return synchronized(this) {
            controllerInstance ?: HudStreamController(context.applicationContext).also {
                controllerInstance = it
            }
        }
    }
}
