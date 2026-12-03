package com.goblinengine.android

import com.goblinengine.Storage
import org.junit.Assert.assertEquals
import org.junit.Test

class CoreDependencyTest {
    @Test fun coreIsAccessibleFromAndroidModule() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", Storage.sha256(byteArrayOf()))
    }
}
