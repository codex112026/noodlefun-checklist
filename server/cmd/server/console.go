package main

import (
	_ "embed"
	"html/template"
	"net/url"
	"path/filepath"
	"strings"
	"time"
)

//go:embed console.html
var consoleHTML string

//go:embed console.js
var consoleJS []byte
var adminTpl = template.Must(template.New("admin").Parse(consoleHTML))

func fileType(n string) string {
	ext := strings.ToUpper(strings.TrimPrefix(filepath.Ext(n), "."))
	switch ext {
	case "JPEG":
		return "JPG"
	case "PDF", "JPG", "PNG", "ZIP":
		return ext
	}
	return "其他"
}
func sourceOf(t transfer) string {
	if appForRole(t.Kind) != "" {
		return t.SenderName
	}
	return "HomeDrop"
}
func validDates(q url.Values) bool {
	for _, k := range []string{"from", "to"} {
		if q.Get(k) != "" {
			if _, e := time.Parse(time.DateOnly, q.Get(k)); e != nil {
				return false
			}
		}
	}
	return q.Get("to") == "" || q.Get("from") <= q.Get("to")
}
func matchesQuery(t transfer, q url.Values) bool {
	if q == nil {
		return true
	}
	day := t.CreatedAt.Local().Format(time.DateOnly)
	eq := func(key, v string) bool { return q.Get(key) == "" || q.Get(key) == v }
	has := func(key, v string) bool {
		return strings.Contains(strings.ToLower(v), strings.ToLower(strings.TrimSpace(q.Get(key))))
	}
	return has("q", t.Name+" "+t.ID) && has("deviceq", t.SenderName+" "+t.RecipientName) && eq("status", statusZh[t.Status]) && eq("kind", fileType(t.Name)) && eq("source", sourceOf(t)) && day >= q.Get("from") && (q.Get("to") == "" || day <= q.Get("to"))
}

//go:embed recovery.html
var recoveryHTML string
var recoveryResultTpl = template.Must(template.New("recovery-result").Parse(recoveryHTML))
