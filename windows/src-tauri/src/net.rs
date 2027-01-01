//! Picks the address to talk to: the server's address on the local network when it answers as the same
//! server (fast, no internet needed), otherwise the public one.
//!
//! Only this computer and the server have to see each other: files travel phone -> server -> computer, so
//! VLANs / client isolation between phone and computer do not matter as long as both can reach the server.
//! Plain http is only accepted for local-network hosts.

use serde_json::Value;
use std::path::PathBuf;
use std::sync::Mutex;
use std::time::{Duration, Instant};

const CACHE: Duration = Duration::from_secs(20);

#[derive(Clone, Debug, PartialEq)]
pub struct Resolved {
    pub base: String,
    pub is_lan: bool,
}

#[derive(Default)]
struct State {
    origin:String,
    instance: String,
    learned_lan: String,
    cached: Option<(Instant, String, Resolved)>,
    persist: Option<PathBuf>,
}

#[derive(Default)]
pub struct Resolver {
    st: Mutex<State>,
}

/// Private ranges, link-local, loopback and plain host names / .local names.
pub fn is_private_host(host: &str) -> bool {
    let h = host.to_ascii_lowercase();
    if h == "localhost" || h.ends_with(".local") || h.ends_with(".lan") || h.ends_with(".home.arpa") {
        return true;
    }
    if !h.contains('.') && !h.contains(':') {
        return true;
    }
    let p: Vec<&str> = h.split('.').collect();
    if p.len() == 4 {
        let nums: Vec<Option<u8>> = p.iter().map(|x| x.parse::<u8>().ok()).collect();
        if nums.iter().all(|n| n.is_some()) {
            let (a, b) = (nums[0].unwrap(), nums[1].unwrap());
            return a == 10 || a == 127 || (a == 192 && b == 168) || (a == 172 && (16..=31).contains(&b)) || (a == 169 && b == 254);
        }
    }
    false
}

/// https anywhere; plain http only for local-network hosts.
pub fn is_allowed(url: &str) -> bool {
    let url = url.trim();
    let (scheme, rest) = match url.split_once("://") {
        Some(x) => x,
        None => return false,
    };
    if rest.contains(['@','?','#','\\'])||rest.chars().any(|c|c.is_control()||c.is_whitespace()){return false;}
    let authority = rest.split(['/', '?', '#']).next().unwrap_or("");
    let host_port = authority.rsplit('@').next().unwrap_or("");
    let host = if let Some(stripped) = host_port.strip_prefix('[') {
        stripped.split(']').next().unwrap_or("")
    } else {
        host_port.split(':').next().unwrap_or("")
    };
    if host.is_empty() {
        return false;
    }
    match scheme {
        "https" => true,
        "http" => is_private_host(host),
        _ => false,
    }
}

pub fn route_allowed(wan:&str,lan:&str)->bool {
    is_allowed(lan) && (!wan.starts_with("https://") || lan.starts_with("https://"))
}
fn local_ip(ip: std::net::IpAddr) -> bool {
    match ip {
        std::net::IpAddr::V4(v) => v.is_private() || v.is_loopback() || v.is_link_local(),
        std::net::IpAddr::V6(v) => v.is_loopback() || v.is_unique_local() || v.is_unicast_link_local(),
    }
}

#[derive(Debug, serde::Serialize)]
#[serde(rename_all="camelCase")]
pub struct ConnectionRead {
    pub base: String,
    pub is_lan: bool,
    pub code: u16,
    pub body: Value,
}

// Same TLS trust and hostname verification as transfer requests. No redirects.
fn connection_read(base:&str, token:Option<&str>, timeout:Duration) -> Result<ConnectionRead,String> {
    if token.is_some() && !base.starts_with("https://") { return Err("设备凭证必须使用 HTTPS".into()); }
    let path=if token.is_some(){"/api/v1/devices/me"}else{"/api/v1/health"};
    let agent=ureq::AgentBuilder::new().redirects(0).try_proxy_from_env(false).timeout(timeout).build();
    let mut req=agent.get(&format!("{}{}",base.trim_end_matches('/'),path));
    if let Some(t)=token {req=req.set("Authorization",&format!("Bearer {}",t));}
    let resp=match req.call(){Ok(r)=>r,Err(ureq::Error::Status(_,r))=>r,Err(_)=>return Err("暂时无法连接服务器（网络或 TLS 验证失败）".into())};
    let code=resp.status();
    let is_lan=local_ip(resp.remote_addr().ip());
    let body=resp.into_json::<Value>().map_err(|_|"服务器响应无效".to_string())?;
    Ok(ConnectionRead{base:base.to_string(),is_lan,code,body})
}
fn health(base: &str, timeout: Duration) -> Option<ConnectionRead> {
    connection_read(base,None,timeout).ok().filter(|r| (200..300).contains(&r.code)&&r.body["instanceId"].as_str().is_some_and(|id|!id.is_empty()))
}

impl Resolver {
    pub fn new() -> Resolver {
        Resolver::default()
    }

    /// Remember what was learned across restarts (the server instance id and its advertised local address).
    pub fn set_persist_path(&self, path: PathBuf) {
        let mut g = self.st.lock().unwrap();
        if let Ok(text) = std::fs::read_to_string(&path) {
            if let Ok(v) = serde_json::from_str::<Value>(&text) {
                g.origin=v.get("origin").and_then(Value::as_str).unwrap_or("").into();
                g.instance = v.get("instanceId").and_then(|x| x.as_str()).unwrap_or("").to_string();
                g.learned_lan = v.get("lanUrl").and_then(|x| x.as_str()).unwrap_or("").to_string();
            }
        }
        g.persist = Some(path);
    }

    fn save(g: &State) {
        if let Some(p) = &g.persist {
            let v = serde_json::json!({ "origin":g.origin,"instanceId": g.instance, "lanUrl": g.learned_lan });
            let _ = std::fs::write(p, v.to_string());
        }
    }

    pub fn invalidate(&self) {
        self.st.lock().unwrap().cached = None;
    }

    /// Blocking (a couple of short probes at most). `manual_lan` overrides the address the server advertises.
    pub fn resolve(&self, wan: &str, manual_lan: &str) -> Resolved {
        let wan = wan.trim().trim_end_matches('/').to_string();
        let manual = manual_lan.trim().trim_end_matches('/').to_string();
        let key = format!("{}|{}", wan, manual);
        {
            let mut g = self.st.lock().unwrap();
            if g.origin!=wan{
                g.origin=wan.clone();g.instance.clear();g.learned_lan.clear();g.cached=None;
            }
            if let Some((at, k, r)) = &g.cached {
                if *k == key && at.elapsed() < CACHE {
                    return r.clone();
                }
            }
        }
        let plain = Resolved { base: wan.clone(), is_lan: false };

        // Learn who the server is (once) from the public address.
        let need_learn = {let g=self.st.lock().unwrap();g.instance.is_empty()||(!route_allowed(&wan,&manual)&&g.learned_lan.is_empty())};
        if need_learn && !wan.is_empty() {
            if let Some(h) = health(&wan, Duration::from_secs(4)) {
                let mut g = self.st.lock().unwrap();
                if g.origin!=wan{return plain;}
                let observed=h.body.get("instanceId").and_then(|x|x.as_str()).unwrap_or("");
                if observed.is_empty()||(!g.instance.is_empty()&&g.instance!=observed){return plain;}
                g.instance=observed.to_string();
                let advertised = h.body.get("lanUrl").and_then(|x| x.as_str()).unwrap_or("").trim().trim_end_matches('/').to_string();
                if !advertised.is_empty() && route_allowed(&wan,&advertised) {
                    g.learned_lan = advertised;
                }
                Self::save(&g);
            }
        }
        let (instance, learned) = {
            let g = self.st.lock().unwrap();
            if g.origin!=wan{return plain;}
            (g.instance.clone(), g.learned_lan.clone())
        };
        let lan = if route_allowed(&wan,&manual) { manual } else { learned };

        let mut result = plain;
        if !lan.is_empty() && !instance.is_empty() && route_allowed(&wan,&lan) {
            if let Some(h) = health(&lan, Duration::from_millis(1200)) {
                // Only trust the local address if it answers as the very same server.
                if h.is_lan && h.body.get("instanceId").and_then(|x| x.as_str()) == Some(instance.as_str()) {
                    result = Resolved { base: lan, is_lan: true };
                }
            }
        }
        let mut g=self.st.lock().unwrap();
        if g.origin==wan { g.cached=Some((Instant::now(),key,result.clone())); }
        result
    }
    /// Short-lived fallback after a real read failed at the LAN endpoint (not a failed mutation).
    pub fn fallback(&self, wan:&str, manual:&str, failed:&str)->Resolved {
        let wan=wan.trim().trim_end_matches('/');
        let key=format!("{}|{}",wan,manual.trim().trim_end_matches('/'));
        let result=Resolved{base:wan.into(),is_lan:false};
        let mut g=self.st.lock().unwrap();
        if failed!=wan && g.origin==wan {
            g.cached=Some((Instant::now(),key,result.clone()));
        }
        result
    }

    pub fn verify(&self, wan:&str, manual:&str, token:Option<&str>)->Result<ConnectionRead,String>{
        if !is_allowed(wan){return Err("服务器地址无效".into());}
        let wan=wan.trim().trim_end_matches('/');
        let chosen=self.resolve(wan,manual);
        let read=|b:&str|connection_read(b,token,Duration::from_secs(8));
        match read(&chosen.base){
            Ok(r) if r.code<500 || chosen.base==wan =>Ok(r),
            first => {
                if chosen.base==wan {self.invalidate();return first;}
                let canonical=self.fallback(wan,manual,&chosen.base);
                read(&canonical.base)
            }
        }
    }

}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn url_policy() {
        for ok in [
            "https://drop.lotus-vienna.com", "http://192.168.1.10:8789", "http://10.0.0.5:8789", "http://172.16.3.4",
            "http://172.31.255.1", "http://homedrop.local:8789", "http://nas:8789", "http://localhost:8788", "http://127.0.0.1:1",
        ] {
            assert!(is_allowed(ok), "should allow {}", ok);
        }
        for bad in [
            "http://drop.lotus-vienna.com", "http://8.8.8.8:8789", "http://172.32.0.1", "http://172.15.0.1", "http://192.169.1.1",
            "ftp://192.168.1.1", "not a url", "http://example.com:8789", "http://", "https://", "http://192.168.1.1.evil.com",
        ] {
            assert!(!is_allowed(bad), "should deny {}", bad);
        }
    }

    #[test]
    fn encrypted_origin_cannot_downgrade_and_local_must_match() {
        assert!(!route_allowed("https://example.com","http://127.0.0.1:8788"));
        assert!(route_allowed("https://example.com","https://homedrop.local"));
        assert!(route_allowed("http://127.0.0.1","http://192.168.1.1"));
    }
    #[test]
    fn same_instance_local_route_fallback_and_recover(){
        use std::{io::{Read,Write},net::TcpListener,sync::{Arc,atomic::{AtomicBool,Ordering}},thread};
        fn endpoint(id:&'static str,alive:Arc<AtomicBool>)->String{
            let l=TcpListener::bind("127.0.0.1:0").unwrap();
            let url=format!("http://{}",l.local_addr().unwrap());
            thread::spawn(move||{for stream in l.incoming(){let Ok(mut s)=stream else{break;};
                if !alive.load(Ordering::SeqCst){continue;}
                let mut buf=[0;4096];let _=s.read(&mut buf);
                let body=format!(r#"{{"instanceId":"{id}"}}"#);
                let _=write!(s,"HTTP/1.1 200 OK\r\nContent-Length: {}\r\nContent-Type: application/json\r\nConnection: close\r\n\r\n{}",body.len(),body);
            }});
            url
        }
        let alive=Arc::new(AtomicBool::new(true));
        let canonical=endpoint("same",Arc::new(AtomicBool::new(true)));
        let good=endpoint("same",alive.clone());
        let wrong=endpoint("other",Arc::new(AtomicBool::new(true)));
        let r=Resolver::new();
        assert_eq!(r.resolve(&canonical,&wrong).base,canonical);
        assert_eq!(r.resolve(&canonical,&good).base,good);
        let observed=r.verify(&canonical,&good,None).unwrap();
        assert_eq!(observed.base,good);
        assert!(observed.is_lan); // real loopback socket
        alive.store(false,Ordering::SeqCst);
        // Keep a cached LAN selection to simulate network loss after a successful probe.
        let fallback=r.verify(&canonical,&good,None).unwrap();
        assert_eq!(fallback.base,canonical);
        assert!(fallback.is_lan); // fallback is also loopback in this fixture
        assert!(r.verify("http://127.0.0.1:9","",None).is_err());
        assert!(r.verify(&canonical,&good,Some("isolated-test-token")).is_err());
        assert!(!local_ip("1.1.1.1".parse().unwrap()));
        assert!(local_ip("192.168.100.1".parse().unwrap()));
        alive.store(true,Ordering::SeqCst);r.invalidate();
        assert_eq!(r.resolve(&canonical,&good).base,good);
    }

    #[test]
    fn https_origin_never_contacts_http_hint() {
        use std::{net::TcpListener,io::ErrorKind};
        let listener=TcpListener::bind("127.0.0.1:0").unwrap();
        listener.set_nonblocking(true).unwrap();
        let hint=format!("http://{}",listener.local_addr().unwrap());
        let r=Resolver::new();
        assert!(is_allowed(&hint));
        assert!(r.verify("https://127.0.0.1:9",&hint,Some("isolated-test-token")).is_err());
        assert_eq!(listener.accept().unwrap_err().kind(),ErrorKind::WouldBlock);
    }

    #[test]
    fn unreachable_lan_falls_back_to_public() {
        let r = Resolver::new();
        // Nothing listens on these ports; with no known instance the public address is used.
        let out = r.resolve("http://127.0.0.1:9", "http://127.0.0.1:10");
        assert_eq!(out, Resolved { base: "http://127.0.0.1:9".into(), is_lan: false });
    }
}
