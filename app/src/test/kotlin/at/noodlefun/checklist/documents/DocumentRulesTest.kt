package at.noodlefun.checklist.documents

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class DocumentRulesTest {
    @Test fun invoiceDatesAndPriority(){
        val today=LocalDate.of(2026,6,30)
        fun date(labels:String)=recognizeDocument("Rechnung II Nr. RE1234\n$labels",emptyList(),today).date
        for(value in listOf("03.02.2026","03.02.26","2026-02-03"))
            assertEquals("2026-02-03",date("Datum: $value"))
        assertEquals("2026-02-03",date("Datum: 04.02.26\nRechnungsdatum:\n03.02.2026"))
        assertEquals("2026-02-03",date("Belegdatum 03.02.26\nDatum 04.02.26"))
        assertEquals("",date("Rechnungsdatum: 03.02.26\nBelegdatum: 05.02.26"))
        assertEquals("",date("Datum: 03.02.26\nDatum: 05.02.26"))
        assertEquals("2026-02-03",date("Datum: 03.02.26\nDatum: 2026-02-03"))
        for(label in listOf("Lieferdatum","Leistungsdatum","Bestelldatum","Fälligkeit","Zahlbar bis"))
            assertEquals("",date("$label: 03.02.2026"))
        for(value in listOf("31.02.2026","2026-07-01","29.06.2024"))
            assertEquals("",date("Rechnungsdatum: $value"))
        assertEquals("2024-06-30",date("Datum: 30.06.24"))
    }

    @Test fun onlyLabelledReferencesOnInvoices(){
        val labels="Lieferschein Beleg-Nr.:\nLI123\nLieferschein Nr. LI456\nLieferschein: LI123\nLI789 vom 01.01.26"
        val rn=recognizeDocument("Rechnung Nr. RE123\n$labels\nLieferschein Nr. RE123",emptyList())
        assertEquals(listOf("LI123","LI456"),rn.refs)
        val ls=recognizeDocument("Lieferschein Nr. LI123\nDatum: 01.01.26",emptyList())
        assertTrue(ls.refs.isEmpty())
        assertEquals("",ls.date)
    }


    @Test fun invoiceWithDeliveryReference() {
        val text = "Beispiel Handel GmbH\nFirma Noodle Fun\nIhre Kd.Nr: 789\nRechnung II Nr. RE123456\nLieferschein Beleg-Nr.:\nLI654321"
        assertEquals(DocumentInfo("Beispiel Handel GmbH","RN","RE123456",refs=listOf("LI654321")), recognizeDocument(text, emptyList()))
        assertEquals("RE123456", recognizeDocument(text.replace("II Nr. ", "II\nNr.\n"), emptyList()).number)
        assertEquals("", recognizeDocument(text + "\nRechnung II Nr. RE987654", emptyList()).number)
        assertEquals("", recognizeDocument("Rechnungsadresse\nKunde Handel GmbH", emptyList()).supplier)
    }
    @Test fun numberedInvoiceWinsOverReferencedDelivery() {
        val text = "Muster Handel KG\nRechnung II Nr.\nAB12345\nLieferschein-Nr. ZX98765"
        assertEquals(DocumentInfo("Muster Handel KG","RN","AB12345",refs=listOf("ZX98765")), recognizeDocument(text, emptyList()))
        assertEquals("", recognizeDocument("Rechnung Nr.\nLieferschein-Nr. ZX98765", emptyList()).number)
    }

    @Test fun testDraftNamespaceNeverUploads(){
        val real="a".repeat(64)
        assertEquals(real,scanOwner(real,false))
        assertNotEquals(real,scanOwner(real,true))
        assertTrue(mayUploadScan(real,true))
        assertFalse(mayUploadScan(scanOwner(real,true),true))
        assertFalse(mayUploadScan(scanOwner("",true),true))
        assertFalse(mayUploadScan(real,false))
        assertFalse(mayUploadScan("",true))
    }
    @Test fun explicitRecoveryRetainsDestinationAndIsolation(){
        val dest="https://drop.example.com|checklist"
        assertTrue(mayRecoverDocument(true,"quarantine","A","A",dest,dest))
        assertTrue(mayRecoverDocument(true,"pending","A","B",dest,dest))
        assertTrue(mayRecoverDocument(true,"quarantine","A","A","",dest))
        assertFalse(mayRecoverDocument(true,"pending","A","B","",dest))
        assertFalse(mayRecoverDocument(true,"quarantine","A","B",dest,"https://other.example.com|checklist"))
        assertFalse(mayRecoverDocument(true,"quarantine","test-A","B",dest,dest))
        assertFalse(mayRecoverDocument(true,"uploaded","A","B",dest,dest))
        assertFalse(mayRecoverDocument(false,"quarantine","A","B",dest,dest))
    }
    @Test fun tokenPrefixAcceptedWithoutRewriting(){
        val raw="a".repeat(64)
        assertTrue(validHomeDropToken(raw));assertTrue(validHomeDropToken("hd_"+raw))
        assertFalse(validHomeDropToken("hd_"+raw.drop(1)));assertFalse(validHomeDropToken(" "+raw));assertFalse(validHomeDropToken("hd_"+"z".repeat(64)))
    }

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
        assertEquals(DocumentInfo("METRO","RN","RN-123"),recognizeDocument("METRO\nRechnung Nr. RN-123",h))
        assertEquals(DocumentInfo("METRO","RN","1234"),recognizeDocument("METRO\nRechnung-Nr: 1234",h))
        assertEquals(DocumentInfo("METRO","LS","1245"),recognizeDocument("METRO\nLieferschein: 1245",h))
        assertEquals("",recognizeDocument("METRO\nLieferschein\nBestellnummer 101",h).number)
        assertEquals("",recognizeDocument("METRO\nRechnung\nLieferschein",h).type)
        assertEquals("",recognizeDocument("unbekannt",h).supplier)
    }
}
