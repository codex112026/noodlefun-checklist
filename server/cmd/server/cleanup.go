package main

import (
	"errors"
	"fmt"
	"log"
	"maps"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"time"
)

type cleanupStats struct {
	Expired        int
	RecordsDropped int
	UploadsDropped int
	OrphanFiles    int
}

func (s *server) removePayload(id string) {
	if !validID(id) {
		return
	}
	if err := os.Remove(filepath.Join(s.dataDir, id+".bin")); err != nil && !os.IsNotExist(err) {
		log.Printf("remove payload %s: %v", id, err)
	}
}

// expiryOf is when a pending transfer stops being deliverable. Records created before
// expiry tracking existed fall back to CreatedAt + TTL.
func (s *server) transferExpired(t transfer, now time.Time) bool {
	if t.Kind == "universal-device" {
		return false
	}
	return now.After(s.expiryOf(t))
}

func (s *server) retainsDevicePayload(t transfer, now time.Time) bool {
	return t.Kind == "universal-device" && t.Status == "completed" && t.EndedAt != nil && now.Before(t.EndedAt.Add(24*time.Hour))
}

func (s *server) expiryOf(t transfer) time.Time {
	if !t.ExpiresAt.IsZero() {
		return t.ExpiresAt
	}
	return t.CreatedAt.Add(s.conf().PendingTTL)
}

func (s *server) cleanupLoop() {
	s.cleanupOnce(time.Now())
	t := time.NewTicker(10 * time.Minute)
	for range t.C {
		s.cleanupOnce(time.Now())
	}
}

type cleanupPlan struct {
	Expire, Drop, Uploads, Files []string
	Bytes                        int64
	Revision                     string
}

func (s *server) planLocked(now time.Time) cleanupPlan {
	var c cleanupPlan
	cand := map[string]bool{}
	for id, t := range s.transfers {
		if !validID(id) {
			continue
		}
		if t.Status == "orphaned" || (t.Status == "pending" && strings.HasPrefix(t.RecipientToken, "retired-")) {
			continue // protected until explicit administrator action
		}
		if t.Status == "pending" {
			if !s.transferExpired(t, now) {
				continue
			}
			c.Expire = append(c.Expire, id)
		} else {
			if s.retainsDevicePayload(t, now) {
				continue
			}
			end := t.CreatedAt
			if t.EndedAt != nil {
				end = *t.EndedAt
			}
			if now.Sub(end) > s.conf().RecordRetention {
				c.Drop = append(c.Drop, id)
			}
		}
		cand[id+".bin"] = true
	}
	for id, u := range s.uploads {
		if now.Sub(u.UpdatedAt) > 24*time.Hour && validID(id) {
			c.Uploads = append(c.Uploads, id)
			cand[id+".upload"] = true
		}
	}
	entries, _ := os.ReadDir(s.dataDir)
	for _, f := range entries {
		name := f.Name()
		ext := filepath.Ext(name)
		id := strings.TrimSuffix(name, ext)
		if !validID(id) || (ext != ".bin" && ext != ".upload" && ext != ".part") {
			continue
		}
		st, e := f.Info()
		if e != nil || !st.Mode().IsRegular() {
			continue
		}
		if !cand[name] {
			if _, ok := s.uploads[id]; ok {
				continue
			}
			if _, ok := s.transfers[id]; ok || now.Sub(st.ModTime()) < time.Hour {
				continue
			}
		}
		c.Files = append(c.Files, name)
		c.Bytes += st.Size()
	}
	sort.Strings(c.Drop)
	sort.Strings(c.Expire)
	sort.Strings(c.Uploads)
	c.Revision = s.sign(fmt.Sprint(c))
	return c
}
func (s *server) cleanup(now time.Time, revision string) (cleanupStats, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	var st cleanupStats
	c := s.planLocked(now)
	if revision != "" && !sameSecret(c.Revision, revision) {
		return st, errors.New("清理计划已变化，请重新预览")
	}
	for _, id := range c.Uploads {
		m := s.uploadLock(id)
		if !m.TryLock() {
			return st, errors.New("上传正在进行，请稍后再试")
		}
		defer m.Unlock()
	}
	if len(c.Expire)+len(c.Drop)+len(c.Uploads) > 0 {
		old, uploads := s.transfers, s.uploads
		s.transfers = maps.Clone(old)
		s.uploads = maps.Clone(uploads)
		for _, id := range c.Expire {
			t := old[id]
			t.Status = "expired"
			if t.Kind == "web" && t.VerifiedDownloadAt != nil {
				t.Status = "completed"
			}
			end := now.UTC()
			t.EndedAt = &end
			s.transfers[id] = t
			st.Expired++
		}
		for _, id := range c.Drop {
			delete(s.transfers, id)
			st.RecordsDropped++
		}
		for _, id := range c.Uploads {
			delete(s.uploads, id)
			st.UploadsDropped++
		}
		if s.persistLocked() != nil {
			s.transfers = old
			s.uploads = uploads
			return cleanupStats{}, errors.New("保存失败，未删除文件")
		}
	}
	if s.durabilityRisk {
		return st, errors.New("目录同步失败，暂停清理")
	}
	for _, n := range c.Files {
		if e := os.Remove(filepath.Join(s.dataDir, n)); e != nil && !os.IsNotExist(e) {
			return st, errors.New("部分文件清理失败，将重试")
		}
		st.OrphanFiles++
	}
	return st, nil
}
func (s *server) cleanupOnce(now time.Time) cleanupStats {
	s.requestGate.RLock()
	defer s.requestGate.RUnlock()
	s.cleanupDelivered(now)
	s.cleanupAdminRevocations(now)
	st, e := s.cleanup(now, "")
	if e != nil {
		s.audit("WARN", e.Error())
	} else if st != (cleanupStats{}) {
		s.audit("INFO", "完成例行清理")
	}
	return st
}
