package handlers

import (
	"archive/tar"
	"bytes"
	"compress/gzip"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"

	"gemini-server/pkg/config"
)

func janviTestHandler(t *testing.T, home string) *Handler {
	t.Helper()
	return NewHandler(&config.Config{HomeDir: home}, nil)
}

func makeTarGz(t *testing.T, files map[string]string) []byte {
	t.Helper()
	var buf bytes.Buffer
	gz := gzip.NewWriter(&buf)
	tw := tar.NewWriter(gz)
	for name, content := range files {
		hdr := &tar.Header{
			Name:     name,
			Mode:     0o600,
			Size:     int64(len(content)),
			Typeflag: tar.TypeReg,
		}
		if err := tw.WriteHeader(hdr); err != nil {
			t.Fatal(err)
		}
		if _, err := tw.Write([]byte(content)); err != nil {
			t.Fatal(err)
		}
	}
	if err := tw.Close(); err != nil {
		t.Fatal(err)
	}
	if err := gz.Close(); err != nil {
		t.Fatal(err)
	}
	return buf.Bytes()
}

func TestJanviDoctorHandler(t *testing.T) {
	h := janviTestHandler(t, t.TempDir())
	req := httptest.NewRequest(http.MethodGet, "/api/janvi/doctor", nil)
	rec := httptest.NewRecorder()
	h.JanviDoctorHandler(rec, req)

	if rec.Code != http.StatusOK {
		t.Fatalf("got status %d, want 200: %s", rec.Code, rec.Body.String())
	}
	var got struct {
		Success bool          `json:"success"`
		Checks  []DoctorCheck `json:"checks"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &got); err != nil {
		t.Fatalf("invalid json: %v", err)
	}
	if !got.Success {
		t.Fatal("expected success=true")
	}
	names := map[string]bool{}
	for _, c := range got.Checks {
		names[c.Name] = true
	}
	for _, want := range []string{"bridge", "claude", "gh", "rclone", "git"} {
		if !names[want] {
			t.Errorf("missing check %q in doctor output", want)
		}
	}
}

func TestJanviRestorePathTraversalAndAllowlist(t *testing.T) {
	home := t.TempDir()
	h := janviTestHandler(t, home)
	archive := makeTarGz(t, map[string]string{
		".antigem/memory/note.md":       "hello memory",
		".config/janvios/settings.json": `{"ok":true}`,
		"../evil.txt":                   "should skip",
		"/etc/passwd":                   "should skip",
		".ssh/id_ed25519":               "should skip",
	})

	req := httptest.NewRequest(http.MethodPost, "/api/janvi/backup/restore", bytes.NewReader(archive))
	rec := httptest.NewRecorder()
	h.JanviRestoreHandler(rec, req)

	if rec.Code != http.StatusOK {
		t.Fatalf("got status %d, want 200: %s", rec.Code, rec.Body.String())
	}
	var got struct {
		Success       bool `json:"success"`
		RestoredFiles int  `json:"restoredFiles"`
		SkippedFiles  int  `json:"skippedFiles"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &got); err != nil {
		t.Fatal(err)
	}
	if !got.Success || got.RestoredFiles != 2 || got.SkippedFiles != 3 {
		t.Fatalf("got %+v, want success=true restored=2 skipped=3", got)
	}
	if b, err := os.ReadFile(filepath.Join(home, ".antigem", "memory", "note.md")); err != nil || string(b) != "hello memory" {
		t.Fatalf("restored note.md mismatch: %q, err=%v", string(b), err)
	}
	if _, err := os.Stat(filepath.Join(home, ".ssh", "id_ed25519")); !os.IsNotExist(err) {
		t.Fatal(".ssh file must not be restored")
	}
}

func TestJanviBackupAndRestoreRoundTrip(t *testing.T) {
	srcHome := t.TempDir()
	memDir := filepath.Join(srcHome, ".antigem", "memory")
	if err := os.MkdirAll(memDir, 0o700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(memDir, "test.md"), []byte("roundtrip"), 0o600); err != nil {
		t.Fatal(err)
	}

	srcHandler := janviTestHandler(t, srcHome)
	bReq := httptest.NewRequest(http.MethodGet, "/api/janvi/backup", nil)
	bRec := httptest.NewRecorder()
	srcHandler.JanviBackupHandler(bRec, bReq)
	if bRec.Code != http.StatusOK {
		t.Fatalf("backup failed: %d", bRec.Code)
	}

	dstHome := t.TempDir()
	dstHandler := janviTestHandler(t, dstHome)
	rReq := httptest.NewRequest(http.MethodPost, "/api/janvi/backup/restore", bytes.NewReader(bRec.Body.Bytes()))
	rRec := httptest.NewRecorder()
	dstHandler.JanviRestoreHandler(rRec, rReq)
	if rRec.Code != http.StatusOK {
		t.Fatalf("restore failed: %d: %s", rRec.Code, rRec.Body.String())
	}

	got, err := os.ReadFile(filepath.Join(dstHome, ".antigem", "memory", "test.md"))
	if err != nil || string(got) != "roundtrip" {
		t.Fatalf("roundtrip mismatch: %q, err=%v", string(got), err)
	}
}
