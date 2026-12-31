package at.noodlefun.checklist.documents

import org.junit.Assert.*
import org.junit.Test

class DocumentWorkTest {
    @Test fun independentKeysAndTargetSelection() {
        assertNotEquals(documentWorkName("old"), documentWorkName("new"))
        assertEquals(documentWorkName("new"), documentWorkName("new"))
        assertFalse(matchesDocument("new","old"))
        assertTrue(matchesDocument("new","new"))
        assertTrue(matchesDocument("","old"))
    }
}
