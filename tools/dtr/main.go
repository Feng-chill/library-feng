package main

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"io"
	"math/rand"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"time"
	"unicode"
	"unicode/utf8"
)

const (
	defaultModel = "deepseek-flash"
	apiURL       = "https://api.deepseek.com/chat/completions"
	chunkLimit   = 1200
	cacheVersion = "go-v1"
)

var (
	ansiRE      = regexp.MustCompile(`\x1b\[[0-9;]*[A-Za-z]`)
	backspaceRE = regexp.MustCompile(`.\x08`)
	paraRE      = regexp.MustCompile(`\n[\t ]*\n+`)
)

type config struct {
	Engine, Key, Model, DictDir string
}

func homePath(parts ...string) string {
	base, _ := os.UserHomeDir()
	return filepath.Join(append([]string{base}, parts...)...)
}

func loadConfig() (config, error) {
	c := config{Engine: "auto", Model: defaultModel}
	f, err := os.Open(homePath(".config", "tr-sel", "config"))
	if errors.Is(err, os.ErrNotExist) {
		return c, nil
	}
	if err != nil {
		return c, err
	}
	defer f.Close()
	data, err := io.ReadAll(f)
	if err != nil {
		return c, err
	}
	for _, line := range strings.Split(string(data), "\n") {
		line = strings.TrimSpace(line)
		if line == "" || strings.HasPrefix(line, "#") {
			continue
		}
		key, value, ok := strings.Cut(line, "=")
		if !ok {
			continue
		}
		value = strings.Trim(strings.TrimSpace(value), `"'`)
		switch strings.TrimSpace(key) {
		case "ENGINE":
			c.Engine = strings.ToLower(value)
		case "DEEPSEEK_API_KEY":
			c.Key = value
		case "DEEPSEEK_MODEL":
			c.Model = value
		case "DICT_DIR":
			c.DictDir = value
		}
	}
	if c.Model == "" {
		c.Model = defaultModel
	}
	if strings.HasPrefix(c.DictDir, "~/") {
		c.DictDir = homePath(c.DictDir[2:])
	}
	return c, nil
}

type translator struct {
	conf       config
	client     *http.Client
	endpoint   string
	onThrottle func()
}

func newTranslator(c config) *translator {
	transport := http.DefaultTransport.(*http.Transport).Clone()
	transport.Proxy = nil // DeepSeek 国内端点直连，沿用现有行为。
	return &translator{conf: c, client: &http.Client{Transport: transport, Timeout: 60 * time.Second}, endpoint: apiURL}
}

func prompt(target, custom string, layout bool) string {
	lang := "Simplified Chinese"
	if target == "en" {
		lang = "English"
	}
	var p string
	if layout {
		p = fmt.Sprintf("You are a professional translation engine. Translate the user's text into %s.\n"+
			"Rules:\n"+
			"- Preserve the complete meaning and the same number of paragraphs. Do not add, remove, merge or summarize any information.\n"+
			"- You may improve the layout and readability (indentation, spacing, list formatting) for the target reader, as long as nothing is added or removed.\n"+
			"- Avoid extremely long lines: keep the original paragraph structure where possible, and wrap long paragraphs into lines of reasonable width (roughly 80-100 characters).\n"+
			"- Keep technical tokens unchanged: command names, option flags (e.g. -a, --all), code, file paths, URLs, ALL_CAPS placeholders, environment variables.\n"+
			"- Translate section headings (NAME, SYNOPSIS, DESCRIPTION, OPTIONS, ...) into the target language.\n"+
			"- Output only the translation. No explanations, no notes, no quotes.\n"+
			"- Use natural, concise technical wording.", lang)
	} else {
		p = fmt.Sprintf("You are a translation engine. Translate the user's text into %s. "+
			"Output only the translation itself: no explanations, no quotes, "+
			"no language labels, do not repeat the source.", lang)
	}
	if custom != "" {
		p += "\nAdditional instructions from the user: " + custom
	}
	return p
}

type apiResponse struct {
	Choices []struct {
		Message struct {
			Content string `json:"content"`
		} `json:"message"`
	} `json:"choices"`
	Error struct {
		Message string `json:"message"`
	} `json:"error"`
}

type httpError struct {
	Status     int
	Message    string
	RetryAfter time.Duration
}

func (e *httpError) Error() string { return fmt.Sprintf("DeepSeek HTTP %d: %s", e.Status, e.Message) }

func (t *translator) request(ctx context.Context, input, target, custom string, layout bool) (string, error) {
	if t.conf.Key == "" {
		return "", errors.New("未配置 DEEPSEEK_API_KEY")
	}
	temperature := 1.3
	if layout {
		temperature = 1.0
	}
	body, _ := json.Marshal(map[string]any{
		"model":       t.conf.Model,
		"messages":    []map[string]string{{"role": "system", "content": prompt(target, custom, layout)}, {"role": "user", "content": input}},
		"thinking":    map[string]string{"type": "disabled"},
		"temperature": temperature,
		"stream":      false,
	})
	var last error
	for attempt := 0; attempt < 3; attempt++ {
		if attempt > 0 {
			delay := time.Duration(1<<uint(attempt-1))*time.Second + time.Duration(rand.Intn(400))*time.Millisecond
			var he *httpError
			if errors.As(last, &he) && he.RetryAfter > delay && he.RetryAfter <= 10*time.Second {
				delay = he.RetryAfter
			}
			timer := time.NewTimer(delay)
			select {
			case <-ctx.Done():
				timer.Stop()
				return "", ctx.Err()
			case <-timer.C:
			}
		}
		req, err := http.NewRequestWithContext(ctx, http.MethodPost, t.endpoint, bytes.NewReader(body))
		if err != nil {
			return "", err
		}
		req.Header.Set("Authorization", "Bearer "+t.conf.Key)
		req.Header.Set("Content-Type", "application/json")
		res, err := t.client.Do(req)
		if err != nil {
			last = err
			if ctx.Err() != nil {
				return "", ctx.Err()
			}
			continue
		}
		data, readErr := io.ReadAll(io.LimitReader(res.Body, 2<<20))
		res.Body.Close()
		if readErr != nil {
			last = readErr
			continue
		}
		if res.StatusCode < 200 || res.StatusCode >= 300 {
			var parsed apiResponse
			_ = json.Unmarshal(data, &parsed)
			message := parsed.Error.Message
			if message == "" {
				message = http.StatusText(res.StatusCode)
			}
			he := &httpError{Status: res.StatusCode, Message: message}
			if sec, err := strconv.Atoi(res.Header.Get("Retry-After")); err == nil {
				he.RetryAfter = time.Duration(sec) * time.Second
			}
			last = he
			if (res.StatusCode == 429 || res.StatusCode == 503) && t.onThrottle != nil {
				t.onThrottle()
			}
			if res.StatusCode != 408 && res.StatusCode != 429 && res.StatusCode < 500 {
				return "", he
			}
			continue
		}
		var parsed apiResponse
		if err := json.Unmarshal(data, &parsed); err != nil {
			return "", fmt.Errorf("无效的 API 响应: %w", err)
		}
		if parsed.Error.Message != "" {
			return "", errors.New(parsed.Error.Message)
		}
		if len(parsed.Choices) == 0 || strings.TrimSpace(parsed.Choices[0].Message.Content) == "" {
			return "", errors.New("API 返回了空译文")
		}
		return strings.TrimSpace(parsed.Choices[0].Message.Content), nil
	}
	return "", last
}

func offline(ctx context.Context, input, target, dictDir string) (string, error) {
	if target != "zh" || strings.Contains(input, "\n") || len(strings.Fields(input)) > 4 || utf8.RuneCountInString(input) > 80 {
		return "", errors.New("离线词典仅支持英译中的单词或短语")
	}
	args := []string{"-n", "-e"}
	if dictDir != "" {
		args = append(args, "--data-dir", dictDir)
	}
	args = append(args, strings.TrimSpace(input))
	cmdCtx, cancel := context.WithTimeout(ctx, 15*time.Second)
	defer cancel()
	output, err := exec.CommandContext(cmdCtx, "sdcv", args...).CombinedOutput()
	if err != nil || len(bytes.TrimSpace(output)) == 0 {
		args = append(args[:1], args[2:]...)
		output, err = exec.CommandContext(cmdCtx, "sdcv", args...).CombinedOutput()
	}
	if err != nil {
		return "", fmt.Errorf("离线词典调用失败: %w", err)
	}
	out := strings.TrimSpace(string(output))
	if out == "" || strings.Contains(out, "没有发现和") || strings.Contains(out, "Nothing found similar") || strings.Contains(out, "No similar") {
		return "", errors.New("离线词典未收录")
	}
	var lines []string
	for _, line := range strings.Split(out, "\n") {
		if !strings.HasPrefix(line, "Found ") && !strings.HasPrefix(line, "-->") && !strings.HasPrefix(line, "save to cache ") {
			lines = append(lines, line)
		}
	}
	return strings.TrimSpace(strings.Join(lines, "\n")), nil
}

func (t *translator) translate(ctx context.Context, input, target, custom string, layout bool, engine string) (result, source string, err error) {
	if engine == "offline" {
		result, err = offline(ctx, input, target, t.conf.DictDir)
		return result, "offline", err
	}
	result, err = t.request(ctx, input, target, custom, layout)
	if err == nil {
		return result, "deepseek", nil
	}
	if engine == "deepseek" {
		return "", "", err
	}
	apiErr := err
	result, err = offline(ctx, input, target, t.conf.DictDir)
	if err == nil {
		return result, "offline", nil
	}
	return "", "", fmt.Errorf("%v；离线回退失败: %w", apiErr, err)
}

func cleanMan(s string) string {
	for backspaceRE.MatchString(s) {
		s = backspaceRE.ReplaceAllString(s, "")
	}
	return ansiRE.ReplaceAllString(s, "")
}

func targetLanguage(s string) string {
	var han, latin int
	for _, r := range s {
		if unicode.Is(unicode.Han, r) {
			han++
		} else if unicode.Is(unicode.Latin, r) {
			latin++
		}
	}
	if han > latin {
		return "en"
	}
	return "zh"
}

func splitLong(s string, limit int) []string {
	var out []string
	for utf8.RuneCountInString(s) > limit {
		r := []rune(s)
		cut := limit
		for i := limit; i > limit/2; i-- {
			if unicode.IsSpace(r[i-1]) {
				cut = i
				break
			}
		}
		out = append(out, strings.TrimSpace(string(r[:cut])))
		s = strings.TrimSpace(string(r[cut:]))
	}
	if s != "" {
		out = append(out, s)
	}
	return out
}

func chunks(s string, limit int) []string {
	var result []string
	var buf string
	flush := func() {
		if buf != "" {
			result = append(result, buf)
			buf = ""
		}
	}
	for _, para := range paraRE.Split(strings.TrimSpace(s), -1) {
		para = strings.TrimSpace(para)
		if para == "" {
			continue
		}
		for _, piece := range splitLong(para, limit) {
			if buf == "" {
				buf = piece
				continue
			}
			if utf8.RuneCountInString(buf)+2+utf8.RuneCountInString(piece) <= limit {
				buf += "\n\n" + piece
			} else {
				flush()
				buf = piece
			}
		}
	}
	flush()
	return result
}

// 短文本串行；长文本从 2 路开始，自适应调节，最多 5 路。
func workerCount(total, requested int) int {
	if total < 1 {
		return 0
	}
	workers := 1
	if requested > 0 {
		workers = requested
	} else if total > 10 {
		workers = 2
	}
	if workers > total {
		workers = total
	}
	return workers
}

type partResult struct {
	index  int
	value  string
	source string
	err    error
}

func translateParts(ctx context.Context, tr *translator, parts []string, target, custom string, layout bool, engine string, requested int, progress func(int, int)) ([]string, bool, error) {
	if len(parts) == 0 {
		return nil, false, nil
	}
	workCtx, cancel := context.WithCancel(ctx)
	defer cancel()
	results := make(chan partResult, len(parts))
	limit := workerCount(len(parts), requested)
	adaptive := requested == 0 && len(parts) > 10
	maxLimit := limit
	if adaptive {
		maxLimit = min(5, len(parts))
	}
	throttles := make(chan struct{}, 1)
	if adaptive {
		tr.onThrottle = func() {
			select {
			case throttles <- struct{}{}:
			default:
			}
		}
		defer func() { tr.onThrottle = nil }()
	}
	translated := make([]string, len(parts))
	next, active, completed := 0, 0, 0
	successWindow := 0
	var cooldownUntil, lastThrottle time.Time
	var offlineUsed, failed bool
	var firstErr error
	parentDone := ctx.Done()
	for active > 0 || (!failed && next < len(parts)) {
		if !failed && !time.Now().Before(cooldownUntil) {
			for next < len(parts) && active < limit {
				index := next
				next++
				active++
				go func() {
					value, source, err := tr.translate(workCtx, parts[index], target, custom, layout, engine)
					results <- partResult{index: index, value: value, source: source, err: err}
				}()
			}
		}
		if failed {
			result := <-results
			active--
			if result.err != nil && (firstErr == nil || errors.Is(firstErr, context.Canceled) && !errors.Is(result.err, context.Canceled)) {
				firstErr = fmt.Errorf("第 %d/%d 块失败: %w", result.index+1, len(parts), result.err)
			}
			continue
		}
		var cooldown <-chan time.Time
		if time.Now().Before(cooldownUntil) {
			cooldown = time.After(time.Until(cooldownUntil))
		}
		var result partResult
		select {
		case <-parentDone:
			failed = true
			firstErr = ctx.Err()
			cancel()
			parentDone = nil
			continue
		case <-throttles:
			if adaptive && time.Since(lastThrottle) > 2*time.Second {
				limit = max(1, limit/2)
				successWindow = 0
				lastThrottle = time.Now()
				cooldownUntil = lastThrottle.Add(2 * time.Second)
			}
			continue
		case <-cooldown:
			continue
		case result = <-results:
		}
		active--
		if result.err != nil {
			failed = true
			firstErr = fmt.Errorf("第 %d/%d 块失败: %w", result.index+1, len(parts), result.err)
			cancel()
			continue
		}
		translated[result.index] = result.value
		if result.source == "offline" {
			offlineUsed = true
		}
		completed++
		if progress != nil {
			progress(completed, len(parts))
		}
		if adaptive && !time.Now().Before(cooldownUntil) && limit < maxLimit {
			successWindow++
			if successWindow >= limit {
				limit++
				successWindow = 0
			}
		}
	}
	if firstErr != nil {
		return nil, false, firstErr
	}
	if completed != len(parts) {
		return nil, false, fmt.Errorf("翻译提前结束: 完成 %d/%d 块", completed, len(parts))
	}
	return translated, offlineUsed, nil
}

type cacheMeta struct {
	Created string `json:"created"`
	Updated string `json:"updated"`
}

func cacheDir() string {
	if x := os.Getenv("XDG_CACHE_HOME"); x != "" {
		return filepath.Join(x, "dtr")
	}
	return homePath(".cache", "dtr")
}

func cacheKey(model, target, custom string, layout bool, input string) string {
	p := "default"
	if layout {
		p = "layout"
	}
	data := strings.Join([]string{cacheVersion, model, target, p, custom, input}, "\x00")
	h := sha256.Sum256([]byte(data))
	return hex.EncodeToString(h[:16])
}

func cacheRead(key string) (string, cacheMeta, bool) {
	data, err := os.ReadFile(filepath.Join(cacheDir(), key+".txt"))
	if err != nil {
		return "", cacheMeta{}, false
	}
	metaData, _ := os.ReadFile(filepath.Join(cacheDir(), key+".meta"))
	var meta cacheMeta
	_ = json.Unmarshal(metaData, &meta)
	return string(data), meta, true
}

func atomicWrite(path string, data []byte) error {
	if err := os.MkdirAll(filepath.Dir(path), 0700); err != nil {
		return err
	}
	f, err := os.CreateTemp(filepath.Dir(path), ".dtr-*")
	if err != nil {
		return err
	}
	defer os.Remove(f.Name())
	if err := f.Chmod(0600); err != nil {
		f.Close()
		return err
	}
	if _, err := f.Write(data); err != nil {
		f.Close()
		return err
	}
	if err := f.Close(); err != nil {
		return err
	}
	return os.Rename(f.Name(), path)
}

func cacheWrite(key, value string) error {
	_, old, ok := cacheRead(key)
	now := time.Now().Format("2006-01-02 15:04")
	meta := cacheMeta{Created: now, Updated: now}
	if ok && old.Created != "" {
		meta.Created = old.Created
	}
	base := filepath.Join(cacheDir(), key)
	if err := atomicWrite(base+".txt", []byte(value)); err != nil {
		return err
	}
	data, _ := json.Marshal(meta)
	return atomicWrite(base+".meta", data)
}

func clearCache() (int, error) {
	entries, err := os.ReadDir(cacheDir())
	if errors.Is(err, os.ErrNotExist) {
		return 0, nil
	}
	if err != nil {
		return 0, err
	}
	n := 0
	for _, e := range entries {
		if e.IsDir() || !(strings.HasSuffix(e.Name(), ".txt") || strings.HasSuffix(e.Name(), ".meta")) {
			continue
		}
		if err := os.Remove(filepath.Join(cacheDir(), e.Name())); err != nil {
			return n, err
		}
		n++
	}
	return n, nil
}

func runDTR(args []string) error {
	// Go 标准 flag 在第一个文件名处停止解析；兼容旧命令的任意参数顺序。
	var options, files []string
	for i := 0; i < len(args); i++ {
		a := args[i]
		if strings.HasPrefix(a, "-") {
			options = append(options, a)
			if a == "-m" || a == "--message" || a == "--to" || a == "--engine" || a == "--workers" {
				i++
				if i >= len(args) {
					return fmt.Errorf("%s 缺少参数", a)
				}
				options = append(options, args[i])
			}
		} else {
			files = append(files, a)
		}
	}
	if len(files) > 1 {
		return errors.New("一次只能翻译一个文件")
	}
	fs := flag.NewFlagSet("dtr", flag.ContinueOnError)
	fs.SetOutput(os.Stderr)
	update := fs.Bool("u", false, "重新翻译并更新缓存")
	fs.BoolVar(update, "update", false, "重新翻译并更新缓存")
	noCache := fs.Bool("no-cache", false, "不读写缓存")
	clear := fs.Bool("clear-cache", false, "清空缓存")
	layout := fs.Bool("layout", false, "优化技术文档排版")
	custom := fs.String("m", "", "自定义提示词")
	fs.StringVar(custom, "message", "", "自定义提示词")
	target := fs.String("to", "auto", "目标语言: zh、en 或 auto")
	engine := fs.String("engine", "auto", "翻译引擎: auto、deepseek 或 offline")
	requestedWorkers := fs.Int("workers", 0, "并发数: 0=自适应，1-16=固定")
	if err := fs.Parse(append(options, files...)); err != nil {
		return err
	}
	if *clear {
		n, err := clearCache()
		if err == nil {
			fmt.Fprintf(os.Stderr, "已清理 %d 个缓存文件\n", n)
		}
		return err
	}
	if *target != "auto" && *target != "zh" && *target != "en" {
		return errors.New("--to 只支持 auto、zh、en")
	}
	if *engine != "auto" && *engine != "deepseek" && *engine != "offline" {
		return errors.New("--engine 只支持 auto、deepseek、offline")
	}
	if *requestedWorkers < 0 || *requestedWorkers > 16 {
		return errors.New("--workers 只支持 0-16（0 为自适应）")
	}
	var input []byte
	var err error
	if fs.NArg() > 0 {
		input, err = os.ReadFile(fs.Arg(0))
	} else {
		st, statErr := os.Stdin.Stat()
		if statErr != nil {
			return statErr
		}
		if st.Mode()&os.ModeCharDevice != 0 {
			return errors.New("用法: command | dtr [选项] 或 dtr [选项] file.txt")
		}
		input, err = io.ReadAll(os.Stdin)
	}
	if err != nil {
		return err
	}
	text := cleanMan(string(input))
	if strings.TrimSpace(text) == "" {
		return nil
	}
	conf, err := loadConfig()
	if err != nil {
		return err
	}
	tgt := *target
	if tgt == "auto" {
		tgt = targetLanguage(text)
	}
	key := cacheKey(conf.Model, tgt, *custom, *layout, text)
	if !*noCache && !*update && *engine != "offline" {
		if hit, meta, ok := cacheRead(key); ok {
			fmt.Fprintf(os.Stderr, "[缓存命中 · 译于 %s]\n", meta.Updated)
			_, err := io.WriteString(os.Stdout, hit)
			return err
		}
	}
	tr := newTranslator(conf)
	parts := chunks(text, chunkLimit)
	initial := workerCount(len(parts), *requestedWorkers)
	if len(parts) > 10 {
		mode := "固定"
		if *requestedWorkers == 0 {
			mode = "自适应，最多 5"
		}
		fmt.Fprintf(os.Stderr, "[分块 %d · 初始并发 %d · %s]\n", len(parts), initial, mode)
	}
	var progress func(int, int)
	if len(parts) > 1 {
		progress = func(done, total int) { fmt.Fprintf(os.Stderr, "\r翻译中 %d/%d ...", done, total) }
	}
	translated, offlineUsed, err := translateParts(context.Background(), tr, parts, tgt, *custom, *layout, *engine, *requestedWorkers, progress)
	if len(parts) > 1 {
		fmt.Fprintln(os.Stderr)
	}
	if err != nil {
		return err
	}
	result := strings.Join(translated, "\n\n") + "\n"
	if _, err := io.WriteString(os.Stdout, result); err != nil {
		return err
	}
	if offlineUsed {
		fmt.Fprintln(os.Stderr, "[已使用离线词典；结果未缓存]")
	}
	if !*noCache && !offlineUsed && *engine != "offline" {
		if err := cacheWrite(key, result); err != nil {
			fmt.Fprintf(os.Stderr, "[缓存写入失败: %v]\n", err)
		}
	}
	return nil
}

func runAPI(args []string) error {
	if len(args) < 2 {
		return errors.New("用法: trtool api auto|deepseek|offline zh|en [自定义提示词] [layout]")
	}
	engine, target := args[0], args[1]
	if target != "zh" && target != "en" {
		return errors.New("目标语言只能是 zh 或 en")
	}
	if engine != "auto" && engine != "deepseek" && engine != "offline" {
		return errors.New("引擎只能是 auto、deepseek 或 offline")
	}
	data, err := io.ReadAll(os.Stdin)
	if err != nil {
		return err
	}
	input := strings.TrimSpace(string(data))
	if input == "" {
		return nil
	}
	conf, err := loadConfig()
	if err != nil {
		return err
	}
	if engine == "auto" && (conf.Engine == "offline" || conf.Engine == "deepseek") {
		engine = conf.Engine
	}
	custom := ""
	if len(args) > 2 {
		custom = args[2]
	}
	layout := len(args) > 3 && args[3] == "layout"
	tr := newTranslator(conf)
	parts := chunks(input, chunkLimit)
	translated, offlineUsed, err := translateParts(context.Background(), tr, parts, target, custom, layout, engine, 0, nil)
	if err != nil {
		return err
	}
	if offlineUsed {
		fmt.Fprintln(os.Stderr, "[已使用离线词典；结果未缓存]")
	}
	_, err = fmt.Fprintln(os.Stdout, strings.Join(translated, "\n\n"))
	return err
}

func main() {
	args := os.Args[1:]
	var err error
	if len(args) > 0 && args[0] == "api" {
		err = runAPI(args[1:])
	} else if len(args) > 0 && args[0] == "dtr" {
		err = runDTR(args[1:])
	} else {
		err = runDTR(args)
	}
	if err != nil {
		fmt.Fprintln(os.Stderr, "dtr:", err)
		os.Exit(1)
	}
}
