package main

import (
	"fmt"
	"net/url"
	"strings"
	"testing"
	"time"
)

func TestDashboardQueryFullHistory(t *testing.T) {
	s, h := testServer(t)
	for i := 0; i < 250; i++ {
		id := fmt.Sprintf("%032x", i)
		s.transfers[id] = transfer{fileMeta: fileMeta{ID: id, Name: fmt.Sprintf("file%d.PDF", i), CreatedAt: time.Date(2026, 1, 1, 0, i, 0, 0, time.Local)}, Status: "pending", RecipientName: "Mobile"}
	}
	q := url.Values{"q": {"file0"}, "kind": {"PDF"}, "deviceq": {"mobi"}, "from": {"2026-01-01"}, "to": {"2026-01-01"}, "status": {"待接收"}, "source": {"HomeDrop"}}
	if d := s.dashboard("", "", q); d.Total != 1 || d.Rows[0].Name != "file0.PDF" {
		t.Fatal(d.Total)
	}
	q.Set("q", "")
	q.Set("page", "20")
	if d := s.dashboard("", "", q); d.Page != 13 || len(d.Rows) != 10 {
		t.Fatal("pagination")
	}
	s.cfg.AdminPassword = "test-password"
	s.tokens["anonymous"] = "<script>alert(1)</script>"
	res := call(h, "GET", "/admin", "", nil, "Cookie", adminCookie+"="+s.newSessionValue())
	if strings.Contains(res.Body.String(), "<script>alert(1)") || !strings.Contains(res.Body.String(), "console.js") {
		t.Fatal("unsafe or incomplete")
	}
}
