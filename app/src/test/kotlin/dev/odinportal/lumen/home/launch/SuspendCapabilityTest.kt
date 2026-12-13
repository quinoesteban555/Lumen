package dev.odinportal.lumen.home.launch

import dev.odinportal.lumen.core.library.GameSource
import dev.odinportal.lumen.privileged.PackageRunState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SuspendCapabilityTest {
    private val oneProcess = PackageRunState(hasTask = true, hasAppProcess = true, hasChildProcess = false)
    private val nativeChildren = PackageRunState(hasTask = true, hasAppProcess = true, hasChildProcess = true)

    @Test fun singleProcessSourcesSuspend() {
        for (source in listOf(GameSource.ANDROID_NATIVE, GameSource.EMULATION, GameSource.DROIDDECK)) {
            assertTrue("$source", SuspendCapability.canSuspend(source))
            assertTrue("$source seen single-process", SuspendCapability.canSuspend(source, oneProcess))
        }
    }

    @Test fun streamNeverSuspends() {
        assertEquals(Suspendable.No(NoSuspendReason.STREAM), SuspendCapability.of(GameSource.MOONLIGHT))
        assertFalse(SuspendCapability.canSuspend(GameSource.MOONLIGHT, oneProcess))
    }

    @Test fun gameNativeNeverSuspends() {
        assertEquals(Suspendable.No(NoSuspendReason.NATIVE_CHILDREN), SuspendCapability.of(GameSource.GAMENATIVE))
    }

    @Test fun gameNativeSuspendsWhenNativeChildrenCanBeFrozen() {
        // the PServer root cgroup freezer stops the Wine/Box64 subtree too (ADR-0021)
        assertEquals(Suspendable.Yes, SuspendCapability.of(GameSource.GAMENATIVE, nativeChildFreeze = true))
        assertTrue(SuspendCapability.canSuspend(GameSource.GAMENATIVE, nativeChildFreeze = true))
        // a seen native child no longer blocks an emulation/native game either
        assertTrue(SuspendCapability.canSuspend(GameSource.EMULATION, nativeChildren, nativeChildFreeze = true))
        // a stream is still never suspendable, root or not
        assertFalse(SuspendCapability.canSuspend(GameSource.MOONLIGHT, nativeChildFreeze = true))
    }

    @Test fun seenNativeChildrenBlocksSuspend() {
        // an Android/emulation game that turns out to run native children (seen by a look) can't be truly frozen
        assertEquals(
            Suspendable.No(NoSuspendReason.NATIVE_CHILDREN),
            SuspendCapability.of(GameSource.ANDROID_NATIVE, nativeChildren),
        )
        assertFalse(SuspendCapability.canSuspend(GameSource.EMULATION, nativeChildren))
    }
}
