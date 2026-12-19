package net.cheeseverse.shutterlink

import android.app.Application
import net.cheeseverse.shutterlink.service.NotificationHelper

class ShutterlinkApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        NotificationHelper.ensureChannels(this)
        // A fresh process has no active import job, so any old import notification is stale.
        NotificationHelper.cancelImportNotification(this)
        container = AppContainer(this)
        // Start enqueueing only after `container` is assigned: the worker's companion reads it via the app.
        container.start()
    }
}
