package main

import (
 "encoding/json"
 "net/http"
 "os"
 "path/filepath"
 "testing"
 "time"
)

func TestUniversalDeviceLinkTargetsOfflineDevice(t *testing.T) {
 s, h := testServer(t)
 sender := decode(t, call(h, http.MethodPost, "/api/v1/devices/pairing", "", []byte(`{"name":"Sender"}`)))
 a := sender["token"].(string)
 target := decode(t, call(h, http.MethodPost, "/api/v1/devices/pairing", "", []byte(`{"name":"Offline target"}`)))
 b, deviceID := target["token"].(string), target["deviceId"].(string)
 if r := call(h, http.MethodPost, "/api/v1/devices/"+deviceID+"/link", a, nil); r.Code != http.StatusOK { t.Fatalf("link: %d %s", r.Code, r.Body.String()) }
 list := decode(t, call(h, http.MethodGet, "/api/v1/devices", a, nil))["items"].([]any)
 found := false
 for _, raw := range list { d := raw.(map[string]any); if d["deviceId"] == deviceID { found = true; if d["online"] != false || d["linked"] != true { t.Fatalf("offline linked device not shown correctly: %v", d) } } }
 if !found { t.Fatal("offline target missing from device directory") }
 payload := []byte("offline queue payload")
 body, _ := json.Marshal(map[string]any{"name":"offline.txt", "size":len(payload), "target":"device", "deviceId":deviceID})
 created := call(h, http.MethodPost, "/api/v1/uploads", a, body)
 if created.Code != http.StatusCreated { t.Fatalf("upload init: %d %s", created.Code, created.Body.String()) }
 id := decode(t, created)["id"].(string)
 if r := call(h, http.MethodPut, "/api/v1/uploads/"+id+"?offset=0", a, payload); r.Code != http.StatusOK { t.Fatalf("upload chunk: %d", r.Code) }
 if r := call(h, http.MethodPost, "/api/v1/uploads/"+id+"/finish", a, []byte(`{"sha256":"`+shaHex(payload)+`"}`)); r.Code != http.StatusCreated { t.Fatalf("finish: %d %s", r.Code, r.Body.String()) }
 if r := call(h, http.MethodDelete, "/api/v1/devices/"+deviceID+"/link", a, nil); r.Code != http.StatusOK { t.Fatalf("unlink: %d", r.Code) }
 if got := decode(t, call(h, http.MethodGet, "/api/v1/transfers", b, nil))["items"].([]any); len(got) != 1 { t.Fatalf("queued item lost after unlink: %v", got) }
 if r := call(h, http.MethodPost, "/api/v1/uploads", a, body); r.Code != http.StatusForbidden { t.Fatalf("send after unlink = %d", r.Code) }
 if r := call(h, http.MethodPost, "/api/v1/devices/"+deviceID+"/link", a, nil); r.Code != http.StatusOK { t.Fatal(r.Code) }
 restarted := &server{dataDir:s.dataDir, cfg:s.cfg}
 if err := restarted.loadState(); err != nil { t.Fatal(err) }
 if !restarted.links[a][b] { t.Fatal("link missing after restart") }
}

func TestUniversalDeviceQueueHasNoFixedExpiryAndRetainsPayloadAfterDelivery(t *testing.T) {
 s, h := testServer(t)
 a, b := pairDevices(t, h)
 deviceID := deviceID(b)
 if r := call(h, http.MethodPost, "/api/v1/devices/"+deviceID+"/link", a, nil); r.Code != http.StatusOK { t.Fatalf("link: %d", r.Code) }
 payload := []byte("durable delivery")
 body, _ := json.Marshal(map[string]any{"name":"durable.txt", "size":len(payload), "target":"device", "deviceId":deviceID})
 created := call(h, http.MethodPost, "/api/v1/uploads", a, body)
 id := decode(t, created)["id"].(string)
 call(h, http.MethodPut, "/api/v1/uploads/"+id+"?offset=0", a, payload)
 call(h, http.MethodPost, "/api/v1/uploads/"+id+"/finish", a, []byte(`{"sha256":"`+shaHex(payload)+`"}`))
 if st := s.cleanupOnce(time.Now().Add(365*24*time.Hour)); st.Expired != 0 { t.Fatalf("permanent queue expired: %+v", st) }
 if _, err := os.Stat(filepath.Join(s.dataDir, id+".bin")); err != nil { t.Fatal("queued payload missing", err) }
 if r := call(h, http.MethodPost, "/api/v1/transfers/"+id+"/complete", b, []byte(`{"sha256":"`+shaHex(payload)+`"}`)); r.Code != http.StatusOK { t.Fatalf("complete: %d %s", r.Code, r.Body.String()) }
 ended := *s.transfers[id].EndedAt
 if _, err := os.Stat(filepath.Join(s.dataDir, id+".bin")); err != nil { t.Fatal("payload removed immediately", err) }
 s.cleanupOnce(ended.Add(23*time.Hour))
 if _, err := os.Stat(filepath.Join(s.dataDir, id+".bin")); err != nil { t.Fatal("payload removed before 24h", err) }
 s.cleanupOnce(ended.Add(24*time.Hour+time.Second))
 if _, err := os.Stat(filepath.Join(s.dataDir, id+".bin")); !os.IsNotExist(err) { t.Fatal("payload not removed after 24h") }
}
