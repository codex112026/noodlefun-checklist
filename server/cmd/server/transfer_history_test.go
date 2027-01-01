package main

import (
 "encoding/json"
 "net/http"
 "os"
 "path/filepath"
 "testing"
 "time"
)

func TestTransferHistoryAndPickupReissueAfterDelivery(t *testing.T) {
 s,h:=testServer(t)
 sender,recipient:=pairDevices(t,h)
 deviceID:=deviceID(recipient)
 if r:=call(h,http.MethodPost,"/api/v1/devices/"+deviceID+"/link",sender,nil); r.Code!=http.StatusOK { t.Fatalf("link: %d %s",r.Code,r.Body.String()) }
 payload:=[]byte("history and repickup")
 body,_:=json.Marshal(map[string]any{"name":"history.txt","size":len(payload),"target":"device","deviceId":deviceID,"pickup":true})
 created:=call(h,http.MethodPost,"/api/v1/uploads",sender,body)
 if created.Code!=http.StatusCreated { t.Fatalf("init: %d %s",created.Code,created.Body.String()) }
 id:=decode(t,created)["id"].(string)
 if r:=call(h,http.MethodPut,"/api/v1/uploads/"+id+"?offset=0",sender,payload); r.Code!=http.StatusOK { t.Fatalf("chunk: %d",r.Code) }
 if r:=call(h,http.MethodPost,"/api/v1/uploads/"+id+"/finish",sender,[]byte(`{"sha256":"`+shaHex(payload)+`"}`)); r.Code!=http.StatusCreated { t.Fatalf("finish: %d %s",r.Code,r.Body.String()) }
 if r:=call(h,http.MethodPost,"/api/v1/transfers/"+id+"/complete",recipient,[]byte(`{"sha256":"`+shaHex(payload)+`"}`)); r.Code!=http.StatusOK { t.Fatalf("complete: %d %s",r.Code,r.Body.String()) }

 sent:=decode(t,call(h,http.MethodGet,"/api/v1/transfers/sent",sender,nil))["items"].([]any)
 received:=decode(t,call(h,http.MethodGet,"/api/v1/transfers/received",recipient,nil))["items"].([]any)
 if len(sent)!=1 || len(received)!=1 { t.Fatalf("history missing: sent=%d received=%d",len(sent),len(received)) }
 if sent[0].(map[string]any)["payloadAvailable"]!=true { t.Fatalf("delivered payload not listed as available: %v",sent[0]) }

 repicked:=call(h,http.MethodPost,"/api/v1/transfers/"+id+"/pickup",sender,nil)
 if repicked.Code!=http.StatusOK { t.Fatalf("reissue: %d %s",repicked.Code,repicked.Body.String()) }
 view:=decode(t,repicked)
 code,token:=view["pickupCode"].(string),view["pickupToken"].(string)
 if code=="" || token=="" { t.Fatalf("pickup credentials missing: %v",view) }
 if r:=call(h,http.MethodGet,"/q/"+token,"",nil); r.Code!=http.StatusOK { t.Fatalf("QR pickup page: %d",r.Code) }
 if r:=call(h,http.MethodGet,"/q/"+token+"/download","",nil); r.Code!=http.StatusOK { t.Fatalf("QR download: %d",r.Code) }
 if _,err:=os.Stat(filepath.Join(s.dataDir,id+".bin")); err!=nil { t.Fatalf("payload unexpectedly removed: %v",err) }

 ended:=*s.transfers[id].EndedAt
 s.cleanupOnce(ended.Add(24*time.Hour+time.Second))
 if _,err:=os.Stat(filepath.Join(s.dataDir,id+".bin")); !os.IsNotExist(err) { t.Fatalf("payload not removed after retention: %v",err) }
 if r:=call(h,http.MethodPost,"/api/v1/transfers/"+id+"/pickup",sender,nil); r.Code!=http.StatusGone { t.Fatalf("reissue after retention = %d, want 410",r.Code) }
}
