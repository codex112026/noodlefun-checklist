package com.lotus.homedrop

import java.time.*
import org.junit.Assert.*
import org.junit.Test

class MobileUiTest {
    private val zone = ZoneId.of("Europe/Vienna")
    private val today = LocalDate.of(2026, 12, 27)
    private val sent = Instant.parse("2026-12-27T18:50:00Z").toEpochMilli()
    private val confirmed = sent + 7 * 60000L

    @Test
    fun twoTimestampsAndUnknown() {
        assertEquals("26年12月27号19点50", historyTime(sent, zone))
        assertEquals("26年12月27号19点57", historyTime(confirmed, zone))
        assertEquals("暂无时间记录", historyTime(0L))
        val local =
            ReceivedItem("abc", "a.pdf", 2, "Peer", "done", 2, null, null, confirmed, sentAt = sent)
        val rows =
            historyRows(emptyList(), listOf(local, local.copy(status = "error")), emptyList())
        assertEquals(confirmed, rows.first().ack)
        assertTrue(rows.first().confirmed)
        assertEquals(0L, rows.last().ack)
        assertFalse(rows.last().confirmed)
    }

    @Test
    fun combineDirectionSpaceTypeSearchAndCalendar() {
        val base = HistoryRow("Invoice.PDF", 2, Space.CHECK, "Checklist", "已保存并确认", sent, confirmed)
        val last =
            base.copy(sentAt = today.minusDays(6).atStartOfDay(zone).toInstant().toEpochMilli())
        val all =
            listOf(
                base,
                last,
                last.copy(sentAt = last.sentAt - 1),
                base.copy(space = Space.NORMAL),
                base.copy(name = "foo.jpeg"),
                base.copy(state = "失败"),
            )
        val f = HistoryFilter(Space.CHECK.ordinal + 1, 2, ".pdf", "文档", "已保存并确认", "最近7天")
        assertEquals(listOf(base, last), f.select(all, today, zone))
        assertEquals(listOf(last, base), f.copy(asc = true).select(all, today, zone))
        assertEquals(listOf(base), f.copy(date = "今天").select(all, today, zone))
        assertTrue(f.copy(direction = 1).select(all, today, zone).isEmpty())
        assertEquals(all.size, HistoryFilter().select(all, today, zone).size)
    }

    @Test
    fun receiverNeverClaimsRealtimeFromPreference() {
        assertEquals("已关闭", receiverLabel(true, true, false, true))
        assertEquals("等待服务器连接", receiverLabel(false, false, true, true))
        assertEquals("即时接收运行中", receiverLabel(false, true, true, true))
        assertEquals("省电模式", receiverLabel(false, true, false, true))
        assertEquals("后台检查未就绪", receiverLabel(false, true, false, false))
    }

    @Test
    fun presenceAndScheduleDoNotEquateRegistrationWithOnline(){
        assertEquals("standby",HeartbeatClient.mode(false,false,true))
        assertEquals("offline",HeartbeatClient.mode(false,false,false))
        assertEquals("online",HeartbeatClient.mode(true,false,false))
        assertEquals("online",HeartbeatClient.mode(false,true,true))
        assertEquals(900_000L,PollJobService.PERIOD_MS)
        assertEquals(1_800_000L,ReceiveService.WINDOW_MS)
    }
}
