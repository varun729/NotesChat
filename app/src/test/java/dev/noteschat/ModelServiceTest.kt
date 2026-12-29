package dev.noteschat

import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(application = android.app.Application::class) // Without the controller, which would also tell the service things.
class ModelServiceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val shown get() = shadowOf(context.getSystemService(NotificationManager::class.java)).getNotification(1)
    private fun started() = shadowOf(context as android.app.Application).nextStartedService
    private fun tell(change: (ModelService.State) -> ModelService.State) = ModelService.tell(context, change)
    private val title get() = shown.extras.getString(Notification.EXTRA_TITLE)

    @After fun reset() = tell { ModelService.State() }

    @Test fun `the notification lasts as long as the model is in memory`() {
        while (started() != null) Unit
        tell { ModelService.State(open = true) }
        assertNull(started())
        tell { it.copy(loading = true) }
        assertNotNull(started())
        val service = Robolectric.buildService(ModelService::class.java).create().startCommand(0, 1)
        assertEquals("Loading the model", title)
        tell { it.copy(loading = false, ready = true) }
        assertEquals("Ready for your next note", title)
        assertNull(shown.actions)
        tell { it.copy(working = true) }
        assertEquals("Working on your message", title)
        tell { it.copy(working = false) }
        tell { it.copy(open = false) }
        assertEquals("Free the memory", shown.actions.single().title)
        assertNull(started())
        tell { it.copy(ready = false) }
        assertTrue(shadowOf(service.get() as Service).isStoppedBySelf)
        // Opened again before Android has ended the old one.
        tell { ModelService.State(loading = true, open = true) }
        assertNotNull(started())
    }

    @Test fun `an end that comes first still shows the notification, as Android demands`() {
        while (started() != null) Unit
        tell { ModelService.State(working = true, open = true) }
        assertNotNull(started())
        tell { it.copy(working = false) }
        val service = Robolectric.buildService(ModelService::class.java).create().startCommand(0, 1)
        assertNotNull(shadowOf(service.get() as Service).lastForegroundNotification)
        assertTrue(shadowOf(service.get() as Service).isStoppedBySelf)
    }
}
