package main

import (
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
)

// Preserve the monotonic version bound independently of executable caches.
// A floor is never a download candidate, even if it originally came from a live entry.
func readBounds(dir string) (updateIndex, error) {
	var idx updateIndex
	b, e := os.ReadFile(filepath.Join(dir, "updates", "index.json"))
	if os.IsNotExist(e) {
		return idx, nil
	}
	if e != nil || json.Unmarshal(b, &idx) != nil || (idx.Android == nil && idx.Windows == nil && idx.AndroidFloor == nil && idx.WindowsFloor == nil && idx.Tag == "") && !strings.Contains(string(b), `"syncedAt"`) {
		return idx, badArchive
	}
	if a := idx.Android; a != nil {
		if _, e := mergeIndex(updateIndex{AndroidFloor: idx.AndroidFloor}, updateIndex{Android: a}); e != nil {
			return idx, e
		}
		idx.AndroidFloor = a
	}
	if w := idx.Windows; w != nil {
		if _, e := mergeIndex(updateIndex{WindowsFloor: idx.WindowsFloor}, updateIndex{Windows: w}); e != nil {
			return idx, e
		}
		idx.WindowsFloor = w
	}
	return idx, nil
}
func writeBounds(dir string, idx updateIndex) error {
	path := filepath.Join(dir, "updates")
	if e := os.MkdirAll(path, 0700); e != nil {
		return e
	}
	b, e := json.Marshal(idx)
	if e != nil {
		return e
	}
	return atomicFile(filepath.Join(path, "index.json"), b)
}
func saveSnapshotFloors(from, to string) error {
	prev, e := readBounds(from)
	if e != nil {
		return e
	}
	return writeBounds(to, updateIndex{AndroidFloor: prev.AndroidFloor, WindowsFloor: prev.WindowsFloor})
}
func preserveUpdateFloors(from, to string) error {
	prev, e := readBounds(from)
	if e != nil {
		return e
	}
	idx, e := readBounds(to)
	if e != nil {
		return e
	}
	changed := false
	if a := prev.AndroidFloor; a != nil {
		b := idx.AndroidFloor
		if b == nil || a.VersionCode > b.VersionCode {
			idx.Android = nil
			idx.AndroidFloor = a
			changed = true
		} else if a.VersionCode == b.VersionCode && (a.SHA256 != b.SHA256 || a.VersionName != b.VersionName) {
			return errRollback
		}
	}
	if w := prev.WindowsFloor; w != nil {
		v := idx.WindowsFloor
		if v == nil || versionNewer(w.Version, v.Version) {
			idx.Windows = nil
			idx.WindowsFloor = w
			changed = true
		} else if !versionNewer(v.Version, w.Version) && (w.SHA256 != v.SHA256 || w.Version != v.Version) {
			return errRollback
		}
	}
	if !changed {
		return nil
	}
	return writeBounds(to, idx)
}
