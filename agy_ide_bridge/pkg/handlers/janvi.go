package handlers

import (
	"archive/tar"
	"compress/gzip"
	"encoding/json"
	"io"
	"net"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"sync"
	"time"
)

// DoctorCheck is one service/tool health check returned by GET /api/janvi/doctor.
type DoctorCheck struct {
	Name   string `json:"name"`
	OK     bool   `json:"ok"`
	Detail string `json:"detail"`
}

// JanviDoctorHandler probes local services and CLI tools in one fast call.
// Pass ?ssh=1 to include a 2s TCP check against the Altare cloud sandbox.
func (h *Handler) JanviDoctorHandler(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	home := h.janviHomeDir()
	type tcpTarget struct {
		name    string
		addr    string
		timeout time.Duration
	}
	targets := []tcpTarget{
		{"freellmapi", "127.0.0.1:3001", 350 * time.Millisecond},
		{"ollama", "127.0.0.1:11434", 350 * time.Millisecond},
		{"llamacpp", "127.0.0.1:8080", 350 * time.Millisecond},
		{"lmstudio", "127.0.0.1:1234", 350 * time.Millisecond},
	}
	if r.URL.Query().Get("ssh") == "1" {
		targets = append(targets, tcpTarget{"altare_ssh", "sg-sgp10.altare.global:25050", 2 * time.Second})
	}
	tcpResults := make([]DoctorCheck, len(targets))
	var wg sync.WaitGroup
	for i, t := range targets {
		wg.Add(1)
		go func(idx int, tgt tcpTarget) {
			defer wg.Done()
			tcpResults[idx] = tcpCheck(tgt.name, tgt.addr, tgt.timeout)
		}(i, t)
	}
	wg.Wait()

	checks := make([]DoctorCheck, 0, 5+len(tcpResults))
	checks = append(checks, DoctorCheck{Name: "bridge", OK: true, Detail: "online"})
	checks = append(checks, tcpResults...)
	checks = append(checks,
		binCheck("claude", ""),
		binCheck("gh", filepath.Join(home, ".config", "gh", "hosts.yml")),
		binCheck("rclone", filepath.Join(home, ".config", "rclone", "rclone.conf")),
		binCheck("git", ""),
	)

	okCount := 0
	for _, c := range checks {
		if c.OK {
			okCount++
		}
	}
	w.Header().Set("Content-Type", "application/json")
	_ = json.NewEncoder(w).Encode(map[string]any{
		"success":   true,
		"checkedAt": time.Now().UTC().Format(time.RFC3339),
		"okCount":   okCount,
		"total":     len(checks),
		"checks":    checks,
	})
}

// JanviBackupHandler streams a safe tar.gz of user-owned JanviOS data:
// .antigem/memory and .config/janvios (explicitly excludes .ssh and secrets like rclone.conf).
func (h *Handler) JanviBackupHandler(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	home := h.janviHomeDir()
	roots := []string{
		filepath.Join(".antigem", "memory"),
		filepath.Join(".config", "janvios"),
	}

	w.Header().Set("Content-Type", "application/gzip")
	w.Header().Set("Content-Disposition", `attachment; filename="janvios-backup.tar.gz"`)

	gz := gzip.NewWriter(w)
	defer gz.Close()
	tw := tar.NewWriter(gz)
	defer tw.Close()

	for _, relRoot := range roots {
		absRoot := filepath.Join(home, relRoot)
		if info, err := os.Stat(absRoot); err != nil || !info.IsDir() {
			continue
		}
		_ = filepath.Walk(absRoot, func(path string, info os.FileInfo, err error) error {
			if err != nil || info.IsDir() || !info.Mode().IsRegular() {
				return nil
			}
			rel, err := filepath.Rel(home, path)
			if err != nil {
				return nil
			}
			hdr, err := tar.FileInfoHeader(info, "")
			if err != nil {
				return nil
			}
			hdr.Name = filepath.ToSlash(rel)
			if err := tw.WriteHeader(hdr); err != nil {
				return err
			}
			f, err := os.Open(path)
			if err != nil {
				return nil
			}
			defer f.Close()
			_, err = io.Copy(tw, f)
			return err
		})
	}
}

// JanviRestoreHandler safely restores a janvios-backup.tar.gz under the app home directory.
// Only files under .antigem/memory/ and .config/janvios/ are accepted (path-traversal safe).
func (h *Handler) JanviRestoreHandler(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	home := h.janviHomeDir()
	r.Body = http.MaxBytesReader(w, r.Body, 32<<20) // 32 MiB ceiling
	gz, err := gzip.NewReader(r.Body)
	if err != nil {
		writeJanviJSON(w, http.StatusBadRequest, map[string]any{"success": false, "error": "invalid gzip archive"})
		return
	}
	defer gz.Close()

	const maxRestoreFileBytes = 4 << 20
	absHome, err := filepath.Abs(home)
	if err != nil {
		writeJanviJSON(w, http.StatusInternalServerError, map[string]any{"success": false, "error": "invalid home directory"})
		return
	}
	homePrefix := absHome + string(os.PathSeparator)

	tr := tar.NewReader(gz)
	restored := 0
	skipped := 0
	for {
		hdr, err := tr.Next()
		if err == io.EOF {
			break
		}
		if err != nil {
			writeJanviJSON(w, http.StatusBadRequest, map[string]any{"success": false, "error": "corrupt tar archive"})
			return
		}
		if hdr.Typeflag != tar.TypeReg {
			continue
		}
		clean := filepath.ToSlash(filepath.Clean(hdr.Name))
		if strings.HasPrefix(clean, "/") || strings.HasPrefix(clean, "..") || strings.Contains(clean, "/../") {
			skipped++
			continue
		}
		if !strings.HasPrefix(clean, ".antigem/memory/") && !strings.HasPrefix(clean, ".config/janvios/") {
			skipped++
			continue
		}
		if hdr.Size < 0 || hdr.Size > maxRestoreFileBytes {
			skipped++
			continue
		}
		dest, err := filepath.Abs(filepath.Join(absHome, filepath.FromSlash(clean)))
		if err != nil || !strings.HasPrefix(dest, homePrefix) {
			skipped++
			continue
		}
		if err := os.MkdirAll(filepath.Dir(dest), 0o700); err != nil {
			skipped++
			continue
		}
		out, err := os.OpenFile(dest, os.O_CREATE|os.O_TRUNC|os.O_WRONLY, 0o600)
		if err != nil {
			skipped++
			continue
		}
		n, copyErr := io.Copy(out, io.LimitReader(tr, maxRestoreFileBytes+1))
		closeErr := out.Close()
		if copyErr != nil || closeErr != nil || n > maxRestoreFileBytes {
			_ = os.Remove(dest)
			skipped++
			continue
		}
		restored++
	}

	writeJanviJSON(w, http.StatusOK, map[string]any{"success": true, "restoredFiles": restored, "skippedFiles": skipped})
}

func (h *Handler) janviHomeDir() string {
	if h.Cfg != nil && h.Cfg.HomeDir != "" {
		return h.Cfg.HomeDir
	}
	home, _ := os.UserHomeDir()
	return home
}

func tcpCheck(name, addr string, timeout time.Duration) DoctorCheck {
	start := time.Now()
	conn, err := net.DialTimeout("tcp", addr, timeout)
	if err != nil {
		return DoctorCheck{Name: name, OK: false, Detail: addr + " offline"}
	}
	_ = conn.Close()
	return DoctorCheck{Name: name, OK: true, Detail: addr + " (" + time.Since(start).Round(time.Millisecond).String() + ")"}
}

func binCheck(name, configPath string) DoctorCheck {
	path, err := exec.LookPath(name)
	if err != nil {
		return DoctorCheck{Name: name, OK: false, Detail: "not installed"}
	}
	if configPath != "" {
		if _, err := os.Stat(configPath); err != nil {
			return DoctorCheck{Name: name, OK: true, Detail: path + " (unconfigured)"}
		}
		return DoctorCheck{Name: name, OK: true, Detail: path + " (configured)"}
	}
	return DoctorCheck{Name: name, OK: true, Detail: path}
}

func writeJanviJSON(w http.ResponseWriter, status int, payload any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(payload)
}
