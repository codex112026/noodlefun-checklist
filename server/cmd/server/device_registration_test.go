package main

import (
 "encoding/json"
 "net/http"
 "testing"
)

func TestDirectDeviceRegistrationWithoutPairingCode(t *testing.T) {
 s,h:=testServer(t)
 register:=func(name,platform string) map[string]any {
  body,_:=json.Marshal(map[string]string{"name":name,"platform":platform})
  r:=call(h,http.MethodPost,"/api/v1/devices/register","",body)
  if r.Code!=http.StatusCreated { t.Fatalf("register %s: %d %s",name,r.Code,r.Body.String()) }
  return decode(t,r)
 }
 a:=register("POCO F6","android")
 token:=a["token"].(string); id:=a["deviceId"].(string)
 if a["registered"]!=true || token=="" || id=="" { t.Fatalf("invalid registration response: %v",a) }
 if _,ok:=a["code"];ok { t.Fatalf("direct registration returned pairing code: %v",a) }
 if s.tokens[token]!="POCO F6" || s.devices[token].ID!=id { t.Fatal("device identity missing from Server registry") }
 if r:=call(h,http.MethodGet,"/api/v1/devices/me",token,nil); r.Code!=http.StatusOK { t.Fatalf("identity: %d %s",r.Code,r.Body.String()) }
 other:=register("Windows PC","windows")
 otherID:=other["deviceId"].(string)
 if r:=call(h,http.MethodPost,"/api/v1/devices/"+otherID+"/link",token,nil); r.Code!=http.StatusOK { t.Fatalf("link direct-registered device: %d %s",r.Code,r.Body.String()) }
 list:=decode(t,call(h,http.MethodGet,"/api/v1/devices",token,nil))["items"].([]any)
 found:=false
 for _,raw:=range list { d:=raw.(map[string]any); if d["deviceId"]==otherID { found=true; if d["linked"]!=true { t.Fatalf("link state not reflected: %v",d) } } }
 if !found { t.Fatal("newly registered device missing from global directory") }
}

func TestDeviceNameUniqueness(t *testing.T) {
 _, h := testServer(t)
 a := call(h, http.MethodPost, "/api/v1/devices/register", "", []byte(`{"name":"Lotus PC","platform":"windows"}`))
 if a.Code != http.StatusCreated { t.Fatalf("register: %d %s", a.Code, a.Body.String()) }
 token := decode(t,a)["token"].(string)
 for _, endpoint := range []string{"/api/v1/devices/register", "/api/v1/devices/pairing"} {
  r := call(h,http.MethodPost,endpoint,"",[]byte(`{"name":" lotus pc ","platform":"android"}`))
  if r.Code != http.StatusConflict { t.Fatalf("duplicate %s: %d %s",endpoint,r.Code,r.Body.String()) }
 }
 b := call(h,http.MethodPost,"/api/v1/devices/register","",[]byte(`{"name":"Phone","platform":"android"}`))
 if b.Code != http.StatusCreated { t.Fatalf("register second: %d",b.Code) }
 other := decode(t,b)["token"].(string)
 r := call(h,http.MethodPatch,"/api/v1/devices/me",other,[]byte(`{"name":"LOTUS PC"}`))
 if r.Code != http.StatusConflict { t.Fatalf("duplicate rename: %d %s",r.Code,r.Body.String()) }
 r = call(h,http.MethodPatch,"/api/v1/devices/me",token,[]byte(`{"name":"Lotus PC"}`))
 if r.Code != http.StatusOK { t.Fatalf("self rename: %d %s",r.Code,r.Body.String()) }
}
