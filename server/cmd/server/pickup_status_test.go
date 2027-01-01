package main

import (
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"testing"
	"time"
)

type cutPickup struct{ *httptest.ResponseRecorder }

func (w cutPickup) Write(p []byte) (int, error) { return 0, io.ErrClosedPipe }

func TestPickupDashboardEvidence(t *testing.T) {
	s, h := testServer(t)
	a, _ := pairDevices(t, h)
	v := uploadFile(t, h, a, "pickup.txt", []byte("abcdef"), "web", false)
	id := v["id"].(string)
	path := "/p/" + v["pickupCode"].(string) + "/download"
	verify := func(s *server, status string) {
		d := s.dashboard("", "", url.Values{"status": {status}})
		if d.Total != 1 || d.Rows[0].StatusZh != status || d.Rows[0].ID != id || d.Pending != 0 || d.Completed != 0 ||
			(status == "待取件" && d.AwaitingPickup != 1) || (status == "已取件" && d.Collected != 1) || (status == "已过期" && d.Expired != 1) {
			t.Fatalf("dashboard mismatch %s", status)
		}
	}
	call(h, "HEAD", path, "", nil)
	call(h, "GET", path, "", nil, "Range", "bytes=0-2")
	call(h, "GET", path, "", nil, "Range", "bytes=3-5")
	h.ServeHTTP(cutPickup{httptest.NewRecorder()}, httptest.NewRequest(http.MethodGet, path, nil))
	verify(s, "待取件")
	if call(h, "GET", path, "", nil, "Range", "bytes=0-").Code != 206 {
		t.Fatal("range")
	}
	verify(s, "已取件")
	before := s.transfers[id]
	call(h, "GET", path, "", nil)
	if x := s.transfers[id]; x.VerifiedDownloadAt != before.VerifiedDownloadAt || x.ExpiresAt != before.ExpiresAt {
		t.Fatal("repeated download")
	}
	r := &server{dataDir: s.dataDir, cfg: s.cfg}
	if err := r.loadState(); err != nil {
		t.Fatal(err)
	}
	verify(r, "已取件")
	before.PickupUntil = time.Now().Add(-time.Minute)
	r.transfers[id] = before
	verify(r, "已过期")
}
