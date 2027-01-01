package main

import (
	"errors"
	"log"
	"os"
	"strconv"
	"strings"
	"time"
)

// config holds the operator-tunable limits. Zero values mean "use the default",
// except MaxStorage where zero means "unlimited" (tests rely on that).
type config struct {
	PendingTTL          time.Duration // how long an undelivered file is kept
	RecordRetention     time.Duration // how long finished/expired records stay visible to the sender
	MaxStorage          int64         // bytes; 0 = unlimited
	PickupAfterDownload time.Duration // web pickups are removed this long after the first download
	ChunkSize           int64         // size of one resumable-upload chunk
	PickupTTL           time.Duration // how long a 4-digit code / QR works
	LANURL              string        // advertised to clients so they can prefer the local network
	GitHubRepo          string
	GitHubToken         string
	GitHubAPI           string
	AdminUser           string
	AdminPassword       string
}

const (
	defaultPendingTTL          = 14 * 24 * time.Hour
	defaultRecordRetention     = 30 * 24 * time.Hour
	defaultPickupAfterDownload = 24 * time.Hour
	defaultChunkSize           = 8 << 20
	defaultMaxStorageGB        = 20
	minAdminPasswordLength     = 8
)

var errStorageFull = errors.New("storage limit reached")

func envInt(name string, def int64) int64 {
	v := strings.TrimSpace(os.Getenv(name))
	if v == "" {
		return def
	}
	n, err := strconv.ParseInt(v, 10, 64)
	if err != nil || n < 0 {
		log.Printf("ignoring invalid %s=%q", name, v)
		return def
	}
	return n
}

func loadConfig() config {
	c := config{
		PendingTTL:          time.Duration(envInt("HOMEDROP_PENDING_TTL_DAYS", int64(defaultPendingTTL/(24*time.Hour)))) * 24 * time.Hour,
		RecordRetention:     time.Duration(envInt("HOMEDROP_RECORD_RETENTION_DAYS", int64(defaultRecordRetention/(24*time.Hour)))) * 24 * time.Hour,
		MaxStorage:          envInt("HOMEDROP_MAX_STORAGE_GB", defaultMaxStorageGB) << 30,
		PickupAfterDownload: time.Duration(envInt("HOMEDROP_PICKUP_AFTER_DOWNLOAD_HOURS", 24)) * time.Hour,
		ChunkSize:           envInt("HOMEDROP_CHUNK_SIZE_MB", 8) << 20,
		PickupTTL:           time.Duration(envInt("HOMEDROP_PICKUP_TTL_HOURS", 24)) * time.Hour,
		LANURL:              strings.TrimRight(strings.TrimSpace(os.Getenv("HOMEDROP_LAN_URL")), "/"),
		GitHubRepo:          strings.TrimSpace(os.Getenv("HOMEDROP_GITHUB_REPO")),
		GitHubToken:         strings.TrimSpace(os.Getenv("HOMEDROP_GITHUB_TOKEN")),
		GitHubAPI:           strings.TrimRight(strings.TrimSpace(os.Getenv("HOMEDROP_GITHUB_API")), "/"),
		AdminUser:           strings.TrimSpace(os.Getenv("HOMEDROP_ADMIN_USER")),
		AdminPassword:       os.Getenv("HOMEDROP_ADMIN_PASSWORD"),
	}
	if c.AdminUser == "" {
		c.AdminUser = "admin"
	}
	return c
}

// conf returns the effective configuration with defaults filled in.
func (s *server) conf() config {
	c := s.cfg
	if c.PendingTTL <= 0 {
		c.PendingTTL = defaultPendingTTL
	}
	if c.RecordRetention <= 0 {
		c.RecordRetention = defaultRecordRetention
	}
	if c.PickupAfterDownload <= 0 {
		c.PickupAfterDownload = defaultPickupAfterDownload
	}
	if c.ChunkSize <= 0 {
		c.ChunkSize = defaultChunkSize
	}
	if c.PickupTTL <= 0 {
		c.PickupTTL = 24 * time.Hour
	}
	if c.GitHubRepo == "" {
		c.GitHubRepo = "lotusVienna/lotus-homedrop"
	}
	if c.GitHubAPI == "" {
		c.GitHubAPI = "https://api.github.com"
	}
	if c.AdminUser == "" {
		c.AdminUser = "admin"
	}
	return c
}

// usedBytesLocked is the space reserved by undelivered files and unfinished uploads.
// Caller must hold s.mu (read or write).
func (s *server) usedBytesLocked() int64 {
	var used int64
	for _, t := range s.transfers {
		if t.Status == "pending" || s.retainsDevicePayload(t, time.Now()) {
			used += t.Size
		}
	}
	for _, u := range s.uploads {
		used += u.Size
	}
	for _, j := range s.dispatch.Jobs {
		if j.State != "delivered" || (appForRole(j.Role) != "" && !j.PayloadRemoved) {
			used += j.Size
		}
	}
	return used
}

// checkCapacityLocked reports errStorageFull if `extra` more bytes would exceed the limit.
func (s *server) checkCapacityLocked(extra int64) error {
	limit := s.conf().MaxStorage
	if limit <= 0 {
		return nil
	}
	if extra < 0 || extra > limit || s.stagingBytes > limit-extra || s.usedBytesLocked() > limit-extra-s.stagingBytes {
		return errStorageFull
	}
	return nil
}

func storageFullBody(s *server) map[string]any {
	s.mu.RLock()
	used := s.usedBytesLocked()
	s.mu.RUnlock()
	return map[string]any{
		"error": "服务器存储空间已满，请等对方收取文件或联系管理员清理后再试",
		"code":  "storage_full",
		"limit": s.conf().MaxStorage,
		"used":  used,
	}
}
