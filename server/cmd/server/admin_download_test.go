package main

import (
	"bytes"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func adminDownloadRequest(h http.Handler, id, session string) *httptest.ResponseRecorder {
	req := httptest.NewRequest(http.MethodGet, "/admin/transfers/"+id+"/download", nil)
	if session != "" {
		req.AddCookie(&http.Cookie{Name: adminCookie, Value: session})
	}
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	return rec
}

func TestAdminCanDownloadPendingAndRetainedPayloads(t *testing.T) {
	s, h := testServer(t)
	s.cfg.AdminUser = "admin"
	s.cfg.AdminPassword = "test-admin-password"
	session := s.newSessionValue()
	pendingID := "0123456789abcdef0123456789abcdef"
	retainedID := "1123456789abcdef0123456789abcdef"
	expiredID := "2123456789abcdef0123456789abcdef"
	pendingBytes := []byte("pending server payload")
	retainedBytes := []byte("delivered retained payload")
	for id, payload := range map[string][]byte{pendingID: pendingBytes, retainedID: retainedBytes, expiredID: []byte("expired")} {
		if err := os.WriteFile(filepath.Join(s.dataDir, id+".bin"), payload, 0600); err != nil {
			t.Fatal(err)
		}
	}
	ended := time.Now().Add(-time.Hour)
	oldEnded := time.Now().Add(-25 * time.Hour)
	s.transfers[pendingID] = transfer{fileMeta: fileMeta{ID: pendingID, Name: "pending.txt", Size: int64(len(pendingBytes))}, Status: "pending"}
	s.transfers[retainedID] = transfer{fileMeta: fileMeta{ID: retainedID, Name: "delivered.txt", Size: int64(len(retainedBytes))}, Kind: "universal-device", Status: "completed", EndedAt: &ended}
	s.transfers[expiredID] = transfer{fileMeta: fileMeta{ID: expiredID, Name: "expired.txt"}, Kind: "universal-device", Status: "completed", EndedAt: &oldEnded}

	if got := adminDownloadRequest(h, pendingID, ""); got.Code != http.StatusSeeOther {
		t.Fatalf("unauthenticated download status = %d, want redirect", got.Code)
	}
	for _, tc := range []struct {
		id string
		want []byte
		name string
	}{{pendingID, pendingBytes, "pending.txt"}, {retainedID, retainedBytes, "delivered.txt"}} {
		got := adminDownloadRequest(h, tc.id, session)
		if got.Code != http.StatusOK || !bytes.Equal(got.Body.Bytes(), tc.want) {
			t.Fatalf("download %s: status=%d body=%q", tc.id, got.Code, got.Body.Bytes())
		}
		if !strings.Contains(got.Header().Get("Content-Disposition"), tc.name) {
			t.Fatalf("download filename header missing %q: %q", tc.name, got.Header().Get("Content-Disposition"))
		}
	}
	if got := adminDownloadRequest(h, expiredID, session); got.Code != http.StatusNotFound {
		t.Fatalf("expired payload download status = %d, want 404", got.Code)
	}
	if got := adminDownloadRequest(h, "invalid", session); got.Code != http.StatusNotFound {
		t.Fatalf("invalid ID download status = %d, want 404", got.Code)
	}
}
