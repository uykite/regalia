package app.regalia

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import androidx.media3.session.MediaSessionService
import androidx.test.core.app.ApplicationProvider
import app.regalia.playback.PlayerService
import org.junit.rules.ExternalResource
import org.junit.runner.Description
import org.junit.runners.model.Statement
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController

@Target(AnnotationTarget.FUNCTION)
annotation class LiveNetwork

/** Robolectric's default bindService supplies a null ComponentName and Binder.
 * Register the actual MediaSessionService binder before launching the activity. */
class BindPlayer : ExternalResource() {
    private lateinit var service: ServiceController<PlayerService>
    val playerService: PlayerService get() = service.get()
    private var online = false
    override fun apply(base: Statement, description: Description): Statement {
        online = description.getAnnotation(LiveNetwork::class.java) != null &&
            java.lang.Boolean.getBoolean("regalia.online")
        return super.apply(base,description)
    }
    override fun before() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val network=application.getSystemService(android.net.ConnectivityManager::class.java)
        if(online) {
            // Robolectric's default network lacks NET_CAPABILITY_INTERNET. HTTP still uses the real host.
            val caps=org.robolectric.shadows.ShadowNetworkCapabilities.newInstance()
            shadowOf(caps).addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
            shadowOf(network).setNetworkCapabilities(requireNotNull(network.activeNetwork),caps)
        } else shadowOf(network).setActiveNetworkInfo(null)
        // The preferencesDataStore delegate is process-scoped and can outlive the previous test Activity.
        kotlinx.coroutines.runBlocking { app.regalia.data.Settings(application).appearance(app.regalia.data.initialLook) }
        service = Robolectric.buildService(PlayerService::class.java).create()
        val component = ComponentName(application,PlayerService::class.java)
        val intent = Intent(MediaSessionService.SERVICE_INTERFACE).setComponent(component)
        shadowOf(application).setComponentNameAndServiceForBindService(component,service.get().onBind(intent))
    }
    override fun after() { service.destroy() }
}
