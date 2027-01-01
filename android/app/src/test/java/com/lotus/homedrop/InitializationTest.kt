package com.lotus.homedrop

import org.junit.Assert.*
import org.junit.Test

class InitializationTest {
    @Test fun eitherOrderAndApproval() {
        var id = IdentityState.UNREGISTERED
        var dir = DirectoryState.UNSET
        assertFalse(initializationReady(id, dir))
        dir = DirectoryState.READY
        assertFalse(initializationReady(id, dir))
        id = IdentityState.PENDING
        assertFalse(initializationReady(id, dir))
        id = IdentityState.AUTHORIZED
        assertTrue(initializationReady(id, dir))
        dir = DirectoryState.UNSET
        assertFalse(initializationReady(id, dir))
        dir = DirectoryState.READY
        assertTrue(initializationReady(id, dir))
    }
    @Test fun directoryUnavailableAndRepaired() {
        assertEquals(DirectoryState.CHECKING, DirectoryState.of(false,"content://tree",true))
        assertEquals(DirectoryState.UNSET, DirectoryState.of(true,"",false))
        assertEquals(DirectoryState.UNAVAILABLE, DirectoryState.of(true,"content://tree",false))
        assertFalse(initializationReady(IdentityState.AUTHORIZED,DirectoryState.UNAVAILABLE))
        assertTrue(initializationReady(IdentityState.AUTHORIZED,DirectoryState.of(true,"content://tree",true)))
    }
    @Test fun ambiguousDenialAndNoConnectionNeverProveIdentity() {
        assertEquals(IdentityState.NOT_APPROVED,IdentityState.denied(IdentityProof.PENDING))
        assertEquals(IdentityState.REVOKED,IdentityState.denied(IdentityProof.AUTHORIZED))
        assertEquals(IdentityState.DENIED,IdentityState.denied(IdentityProof.UNKNOWN))
        IdentityState.entries.filter{it!=IdentityState.AUTHORIZED}.forEach{
            assertFalse(initializationReady(it,DirectoryState.READY))
        }
        assertEquals("暂时无法连接服务器",IdentityState.UNREACHABLE.label)
    }
    @Test fun startupDoesNotTreatChecksOrNetworkErrorsAsSetup() {
        for (dir in DirectoryState.entries) {
            assertEquals(StartupPage.CHECKING, startupPage(IdentityState.CHECKING, dir, false))
            assertEquals(StartupPage.CONNECTION, startupPage(IdentityState.UNREACHABLE, dir, false))
        }
        for (id in listOf(IdentityState.UNREGISTERED, IdentityState.PENDING, IdentityState.REVOKED,
            IdentityState.NOT_APPROVED, IdentityState.DENIED, IdentityState.MISMATCH)) {
            assertEquals(StartupPage.SETUP, startupPage(id, DirectoryState.READY, false))
        }
        val auth = IdentityState.AUTHORIZED
        assertEquals(StartupPage.CHECKING, startupPage(auth, DirectoryState.CHECKING, false))
        assertEquals(StartupPage.SETUP, startupPage(auth, DirectoryState.UNAVAILABLE, false))
        assertEquals(StartupPage.SETUP, startupPage(auth, DirectoryState.UNSET, false))
        assertEquals(StartupPage.CONNECTION, startupPage(auth, DirectoryState.READY, false))
        assertEquals(StartupPage.READY, startupPage(auth, DirectoryState.READY, true))
    }
}
