package main

import (
 "testing"
 "time"
)

func TestPresenceWindowRecentAndStale(t *testing.T) {
 now := time.Now()
 s := &server{seen: map[string]time.Time{"recent":now.Add(-30*time.Second),"stale":now.Add(-60*time.Second)}}
 if online,_:=s.online("recent"); !online { t.Fatal("recent heartbeat should be online") }
 if online,_:=s.online("stale"); online { t.Fatal("minute-old heartbeat should be offline") }
 if online,_:=s.online("missing"); online { t.Fatal("unknown device should be offline") }
 s.touch("stale")
 if online,_:=s.online("stale"); !online { t.Fatal("new activity should restore online status") }
}
