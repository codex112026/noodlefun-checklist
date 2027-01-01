package main

import (
	"net/http"
	"strconv"

	qrcode "github.com/skip2/go-qrcode"
)

// registerQRRoutes lets a signed-in device ask the server to draw a QR code, so the phone does not need a
// QR library of its own. The data is only echoed into the picture; nothing is stored.
func (s *server) registerQRRoutes(m *http.ServeMux) {
	m.HandleFunc("GET /api/v1/qr", func(w http.ResponseWriter, r *http.Request) {
		if _, ok := s.authedToken(w, r); !ok {
			return
		}
		data := r.URL.Query().Get("data")
		if data == "" || len(data) > 512 {
			jsonOut(w, 400, map[string]string{"error": "data required (max 512 bytes)"})
			return
		}
		size := 512
		if v, err := strconv.Atoi(r.URL.Query().Get("size")); err == nil && v >= 128 && v <= 1024 {
			size = v
		}
		png, err := qrcode.Encode(data, qrcode.Medium, size)
		if err != nil {
			jsonOut(w, 500, map[string]string{"error": "could not draw QR code"})
			return
		}
		w.Header().Set("Content-Type", "image/png")
		w.Header().Set("Cache-Control", "no-store")
		_, _ = w.Write(png)
	})
}
