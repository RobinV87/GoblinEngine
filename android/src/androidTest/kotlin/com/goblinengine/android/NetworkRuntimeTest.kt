package com.goblinengine.android

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import android.content.Context
import com.goblinengine.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NetworkRuntimeTest {
    @Test fun adapterRejectsUntrustedDestination() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val network = GoblinNetwork(context, mapOf("books" to AndroidProvider(HttpPolicy(setOf("example.com")), ProviderSchedule(0))), "GoblinTest/1")
        val result = network.lookup(listOf(ProviderRequest("books", "http://example.com/unsafe")), allowStale = false) { _, _, _ ->
            Decoded.Found("unexpected")
        }
        assertTrue(result is LookupResult.Unavailable)
        assertEquals(ProviderIssue.TRANSPORT, (result as LookupResult.Unavailable).attempts.single().issue)
        assertNotNull(network.connectivity())
    }
}
