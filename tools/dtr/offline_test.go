package main

import (
	"context"
	"errors"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"
)

func stubDictionary(t *testing.T) {
	t.Helper()
	dir := t.TempDir()
	script := `#!/bin/sh
for arg; do
    case "$arg" in
        apple) printf '%s\n' '[{"word":"apple","definition":"\n苹果\n"}]' ;;
        CPU) printf '%s\n' '[{"word":"CPU","definition":"中央处理器"}]' ;;
        "good morning") printf '%s\n' '[{"word":"good morning","definition":"早上好"}]' ;;
        *) printf '%s\n' '[]' ;;
    esac
done
`
	if err := os.WriteFile(filepath.Join(dir, "sdcv"), []byte(script), 0755); err != nil {
		t.Fatal(err)
	}
	t.Setenv("PATH", dir)
}

func TestOfflineLookup(t *testing.T) {
	stubDictionary(t)
	for in, want := range map[string]string{"“Apple!”": "苹果", "cpu": "中央处理器", "GOOD   MORNING,": "早上好"} {
		got, err := offline(context.Background(), in, "zh", "")
		if err != nil || got != want {
			t.Errorf("%q => %q %v", in, got, err)
		}
	}
	for _, in := range []string{"nosuchword", "app*"} {
		if got, err := offline(context.Background(), in, "zh", ""); err == nil || got != "" {
			t.Errorf("miss %q => %q %v", in, got, err)
		}
	}
}

func TestOfflineSentence(t *testing.T) {
	stubDictionary(t)
	t.Setenv("HOME", t.TempDir())
	root := homePath(".local", "share", "tr-sel", "offline")
	if err := os.MkdirAll(filepath.Join(root, "venv", "bin"), 0755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(root, "offline.py"), nil, 0644); err != nil {
		t.Fatal(err)
	}
	script := `#!/bin/sh
[ "$1" = -I ] && [ -f "$2" ] || exit 1
text=$(/bin/cat)
printf '译文 %s\n' "$text"
`
	if err := os.WriteFile(filepath.Join(root, "venv", "bin", "python"), []byte(script), 0755); err != nil {
		t.Fatal(err)
	}
	for _, in := range []string{"It works.", "The computer is not connected to the network.", "One.\n\nTwo."} {
		got, err := offline(context.Background(), in, "zh", "")
		if err != nil || got != "译文 "+in {
			t.Errorf("%q => %q %v", in, got, err)
		}
	}
	if _, err := offline(context.Background(), "你好", "en", ""); err == nil {
		t.Error("unexpected reverse translation")
	}
}

func TestAutoDisconnected(t *testing.T) {
	stubDictionary(t)
	tr := newTranslator(config{Key: "test"})
	var calls atomic.Int32
	tr.client.Transport.(*http.Transport).DialContext = func(context.Context, string, string) (net.Conn, error) {
		calls.Add(1)
		return nil, &net.OpError{Op: "dial", Net: "tcp", Err: errors.New("unreachable")}
	}
	got, local, err := translateParts(context.Background(), tr, []string{"Apple", "Good morning!"}, "zh", "", false, "auto", 1, nil)
	if err != nil || !local || strings.Join(got, ",") != "苹果,早上好" || calls.Load() != 1 {
		t.Errorf("got=%v local=%v err=%v dial count=%d", got, local, err, calls.Load())
	}
}

// 无密钥时模拟在线失败，确保本地译文不会创建缓存或覆盖旧的在线译文。
func TestOfflineCachePreserved(t *testing.T) {
	stubDictionary(t)
	dir := t.TempDir()
	t.Setenv("HOME", dir)
	t.Setenv("XDG_CACHE_HOME", filepath.Join(dir, "cache"))
	input := filepath.Join(dir, "input.txt")
	if err := os.WriteFile(input, []byte("Apple!"), 0600); err != nil {
		t.Fatal(err)
	}
	key := cacheKey(defaultModel, "zh", "", false, "Apple!")
	if err := runDTR([]string{input}); err != nil {
		t.Fatal(err)
	}
	if _, _, ok := cacheRead(key); ok {
		t.Fatal("offline fallback created a cache entry")
	}
	const prior = "之前的在线译文\n"
	if err := cacheWrite(key, prior); err != nil {
		t.Fatal(err)
	}
	for _, args := range [][]string{{"-u", input}, {"--engine", "offline", input}} {
		if err := runDTR(args); err != nil {
			t.Fatal(err)
		}
		if got, _, ok := cacheRead(key); !ok || got != prior {
			t.Fatalf("%v changed cached translation to %q", args, got)
		}
	}
	// 禁用词典后，默认模式仍应从缓存成功返回。
	t.Setenv("PATH", t.TempDir())
	if err := runDTR([]string{input}); err != nil {
		t.Fatalf("cached result unavailable offline: %v", err)
	}
}
