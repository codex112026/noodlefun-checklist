package main

import (
	"net"
	"net/http"
	"os"
	"strings"
)

// All registry operations below require mu. IDs identify devices, not credentials.
func (s *server) resolveLocked(id string) string {
	if id == "" {
		return ""
	}
	var found string
	for token := range s.tokens {
		if s.stableDeviceIDLocked(token) == id {
			if found != "" {
				return ""
			}
			found = token
		}
	}
	return found
}
func (s *server) activeLocked(t string) bool {
	_, ok := s.tokens[t]
	return t != "" && ok && !s.devices[t].PendingApproval
}
func (s *server) newTokenLocked() string {
	for {
		t := randomHex(32)
		used := false
		for k := range s.tokens {
			if k == t || s.stableDeviceIDLocked(k) == deviceID(t) {
				used = true
				break
			}
		}
		if !used {
			return t
		}
	}
}
func (s *server) conflictsLocked(self, name string) bool {
	for k, v := range s.tokens {
		if k != self && !s.devices[k].PendingApproval && strings.EqualFold(strings.TrimSpace(v), strings.TrimSpace(name)) {
			return true
		}
	}
	return false
}
func nameConflict(w http.ResponseWriter) {
	jsonOut(w, 409, map[string]string{"error": "device name already exists", "code": "device_name_conflict", "message": "设备名称重复"})
}

// Only a configured ingress may assert TLS or client IP. It must overwrite incoming headers.
func trustedProxy(r *http.Request) bool {
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		return false
	}
	ip := net.ParseIP(host)
	if ip == nil {
		return false
	}
	for _, cidr := range strings.Split(os.Getenv("HOMEDROP_TRUSTED_PROXIES"), ",") {
		_, network, e := net.ParseCIDR(strings.TrimSpace(cidr))
		if e == nil && network.Contains(ip) {
			return true
		}
	}
	return false
}

// HTTP is available only to direct private-network peers. Trusted ingress
// may assert HTTPS, but may not forward public cleartext requests.
// A firewall is still required: NAT can hide the original source address.
func transportAllowed(r *http.Request) bool {
	if secureRequest(r) {
		return true
	}
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		return false
	}
	local := func(ip net.IP) bool {
		return ip != nil && (ip.IsPrivate() || ip.IsLoopback() || ip.IsLinkLocalUnicast())
	}
	if !local(net.ParseIP(host)) {
		return false
	}
	if trustedProxy(r) {
		if forwarded := strings.TrimSpace(r.Header.Get("X-Forwarded-Proto")); forwarded != "" {
			if !strings.EqualFold(forwarded, "http") {
				return false
			}
			ip := net.ParseIP(clientIP(r))
			return local(ip) && clientIP(r) != host
		}
		// Direct LAN and Docker NAT may share the gateway. Never trust proxy
		// headers without an explicit protocol assertion.
		if r.Header.Get("CF-Connecting-IP") != "" || r.Header.Get("X-Forwarded-For") != "" {
			return false
		}
	}
	return true
}

func lanTransport(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if !secureRequest(r) && (r.URL.Path == "/admin" || strings.HasPrefix(r.URL.Path, "/admin/")) {
			w.Header().Set("Cache-Control", "no-store")
			http.Error(w, "管理后台必须通过 HTTPS 访问 / Admin requires HTTPS", http.StatusForbidden)
			return
		}
		// Browser pickup and public health remain available on private HTTP.
		// No protected device or application operation may be served in cleartext.
		if !secureRequest(r) && strings.HasPrefix(r.URL.Path, "/api/") &&
			!(r.Method == http.MethodGet && r.URL.Path == "/api/v1/health" && r.Header.Get("Authorization") == "") {
			w.Header().Set("Cache-Control", "no-store")
			http.Error(w, "Device and application APIs require HTTPS", http.StatusForbidden)
			return
		}
		if !transportAllowed(r) {
			w.Header().Set("Cache-Control", "no-store")
			http.Error(w, "HTTPS required outside trusted LAN", http.StatusForbidden)
			return
		}
		// Do not merge every visitor into a single proxy-IP rate bucket.
		path := r.URL.Path
		limited := (path == "/admin/login" && r.Method == http.MethodPost) ||
			path == "/admin/devices/recover" || path == "/api/v1/devices/register" ||
			(path == "/pickup" && r.Method == http.MethodPost) ||
			strings.HasPrefix(path, "/p/") || strings.HasPrefix(path, "/q/")
		if limited && r.TLS == nil && trustedProxy(r) && r.Header.Get("X-Forwarded-Proto") != "" {
			if _, ok := forwardedClientIP(r); !ok {
				w.Header().Set("Cache-Control", "no-store")
				http.Error(w, "Trusted ingress client address unavailable; configure HOMEDROP_CLIENT_IP_HEADER", http.StatusServiceUnavailable)
				return
			}
		}
		next.ServeHTTP(w, r)
	})
}
