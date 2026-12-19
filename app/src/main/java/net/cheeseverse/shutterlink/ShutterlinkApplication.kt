package net.cheeseverse.shutterlink

import android.app.Application
import net.cheeseverse.shutterlink.service.NotificationHelper

class ShutterlinkApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        NotificationHelper.ensureChannels(this)
        container = AppContainer(this)
    }
}
