package main

import (
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"strings"
	"sync/atomic"
	"testing"
)

func TestReadLegacyCacheOffline(t *testing.T) {
	t.Setenv("HOME", t.TempDir())
	t.Setenv("PATH", t.TempDir()) // 缓存命中不依赖词典或模型。
	for _, ending := range []string{"", "\n", "\r\n"} {
		t.Setenv("XDG_CACHE_HOME", t.TempDir())
		key := cacheKey(defaultModel, "zh", "", false, "Apple"+ending)
		if err := cacheWrite(key, "在线释义\n"); err != nil {
			t.Fatal(err)
		}
		for _, engine := range []string{"offline", "auto"} {
			for _, input := range []string{"Apple", "Apple\n", "Apple\r\n"} {
				tr := newTranslator(config{Model: defaultModel})
				var out strings.Builder
				err := tr.run(input, translationOptions{target: "zh", engine: engine}, &out)
				if err != nil || out.String() != "在线释义\n" {
					t.Fatalf("stored suffix=%q input=%q engine=%s: %q %v", ending, input, engine, out.String(), err)
				}
			}
		}
		entries, err := os.ReadDir(cacheDir())
		if err != nil || len(entries) != 2 {
			t.Fatalf("unexpected cache migration: %v %v", entries, err)
		}
	}
}

func TestSharedOnlineCache(t *testing.T) {
	t.Setenv("HOME", t.TempDir())
	t.Setenv("XDG_CACHE_HOME", t.TempDir())
	stubDictionary(t)
	var requests atomic.Int32
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		requests.Add(1)
		io.WriteString(w, `{"choices":[{"message":{"content":"在线释义"}}]}`)
	}))
	defer server.Close()
	tr := newTranslator(config{Model: defaultModel, Key: "test"})
	tr.endpoint, tr.client = server.URL, server.Client()
	// 用划词的选项产生在线译文，再用带换行的管道输入读取。
	var out strings.Builder
	if err := tr.run("Apple", translationOptions{target: "zh", engine: "auto"}, &out); err != nil {
		t.Fatal(err)
	}
	for _, tc := range []struct {
		opt  translationOptions
		want string
	}{
		{translationOptions{engine: "offline"}, "在线释义"},
		{translationOptions{engine: "auto"}, "在线释义"},
		{translationOptions{engine: "offline", noCache: true}, "苹果"},
		{translationOptions{engine: "offline", update: true}, "苹果"},
		{translationOptions{engine: "offline", layout: true}, "苹果"},
		{translationOptions{engine: "offline", custom: "different"}, "苹果"},
		{translationOptions{engine: "offline"}, "在线释义"},
	} {
		tc.opt.target = "zh"
		out.Reset()
		if err := tr.run("Apple\n", tc.opt, &out); err != nil || out.String() != tc.want+"\n" {
			t.Fatalf("options=%+v got=%q err=%v", tc.opt, out.String(), err)
		}
	}
	if requests.Load() != 1 {
		t.Fatalf("online requests: %d", requests.Load())
	}
	entries, err := os.ReadDir(cacheDir())
	if err != nil || len(entries) != 2 {
		t.Fatalf("cache entries: %v %v", entries, err)
	}
}

func TestMixedDocumentNotCached(t *testing.T) {
	t.Setenv("HOME", t.TempDir())
	t.Setenv("XDG_CACHE_HOME", t.TempDir())
	stubDictionary(t)
	var requests atomic.Int32
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if requests.Add(1) == 1 {
			io.WriteString(w, `{"choices":[{"message":{"content":"在线段落"}}]}`)
			return
		}
		http.Error(w, "unavailable", http.StatusPaymentRequired)
	}))
	defer server.Close()
	tr := newTranslator(config{Model: defaultModel, Key: "test"})
	tr.endpoint, tr.client = server.URL, server.Client()
	var out strings.Builder
	text := strings.Repeat("a", chunkLimit) + "\n\nApple"
	err := tr.run(text, translationOptions{target: "zh", engine: "auto"}, &out)
	if err != nil || out.String() != "在线段落\n\n苹果\n" {
		t.Fatalf("got=%q err=%v", out.String(), err)
	}
	if _, err := os.Stat(cacheDir()); !os.IsNotExist(err) {
		t.Fatalf("unexpected cache dir: %v", err)
	}
}
