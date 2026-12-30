package at.noodlefun.checklist.documents

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class DocumentRulesTest {
    @Test fun namingAndSafeLength(){
        val d=LocalDate.of(2026,12,30)
        assertEquals("26-12-30_METRO_LS-123456.pdf",Naming().filename(d,DocumentInfo("METRO","LS","123456")))
        assertEquals("26-12-30_Wedl_RN-987654.pdf",Naming().filename(d,DocumentInfo("Wedl","RN","987654")))
        val safe=Naming().filename(d,DocumentInfo("供应商".repeat(60),"RN","测试".repeat(100)))
        assertTrue(safe.toByteArray().size<=200)
        assertFalse(Naming().filename(d,DocumentInfo("A/B","LS","../1")).contains('/'))
    }
    @Test fun germanOcrAvoidsCustomerNumber(){
        val h=listOf("METRO","Wedl")
        assertEquals(DocumentInfo("METRO","LS","123456"),recognizeDocument("METRO\nKunden-Nr. 9876\nLieferschein-Nr. 123456",h))
        assertEquals(DocumentInfo("Wedl","RN","ABC-42"),recognizeDocument("Wedl\nRechnungsnummer: ABC-42",h))
        assertEquals("",recognizeDocument("METRO\nLieferschein\nBestellnummer 101",h).number)
        assertEquals("",recognizeDocument("METRO\nRechnung\nLieferschein",h).type)
        assertEquals("",recognizeDocument("unbekannt",h).supplier)
    }
}
