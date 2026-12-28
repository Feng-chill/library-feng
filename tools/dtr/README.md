# dtr：划词与管道翻译

这是一个适用于 Ubuntu / GNOME Wayland 的个人小工具。Go 程序负责 DeepSeek 请求、重试、缓存和离线词典回退；`tr-sel` 提供 Super+T 划词弹窗；`manz` 用于阅读翻译后的 man 页。源码不包含 API 密钥、词典数据或预编译发行包。

## 安装

需要 Go 1.22+、`wl-clipboard`、`zenity`、`sdcv`、`bat`、`unzip` 和 `curl`。在 Ubuntu 上可先运行：

```bash
sudo apt install golang-go wl-clipboard zenity sdcv bat unzip curl
```

从仓库根目录执行：

```bash
cd tools/dtr
./install.sh
```

安装脚本从源码构建程序，安装到 `~/.local/bin/`，并在词典不存在时从 [ECDICT 官方发行页](https://github.com/skywind3000/ECDICT/releases/tag/1.0.28)下载词典。它会备份旧入口，保留已有的 `~/.config/tr-sel/config`；新机器会创建 [config.example](config.example) 对应的配置，请填入 `DEEPSEEK_API_KEY`。当前 GNOME 会话会注册 Super+T。重新打开终端后，`manz` 生效。词典许可证见 [ECDICT-LICENSE](ECDICT-LICENSE)。

## 使用

```bash
printf 'Hello world.\n' | dtr
cat notes.txt | dtr --to zh
dtr --to en notes.zh.txt
dtr --layout --to zh manual.txt
man nc | dtr -m '术语保持英文'
dtr --workers 4 large.txt
manz nc
manz -u nc
```

选中英文后按 **Super+T**，工具读取 Wayland PRIMARY 选区并译成中文。它不会悄悄翻译旧剪贴板；需要翻译复制的内容时可运行 `tr-sel --clipboard`。可用 `tr-sel --to en` 翻译成英文，`TR_SEL_STDOUT=1 tr-sel` 输出调试结果。超过 12000 字符的选区会明确报错，长文请使用 `dtr`。

`dtr` 支持 `-u` / `--update`、`--no-cache`、`--clear-cache`、`--layout`、`-m` / `--message`、`--to zh|en|auto`、`--engine auto|deepseek|offline`、`--workers 0..16`。`stdout` 只输出完整译文；进度和错误走 `stderr`。任何一块失败时返回非零状态，不输出半成品。

## 在线、离线与排版

普通翻译使用简洁提示词与温度 1.3；`--layout` 使用技术文档排版提示词与温度 1.0；`-m` 会在所选提示词后追加自定义指令。请求显式关闭思考模式，使温度参数生效。请求超时 60 秒，对暂时网络错误、限流及服务端错误最多重试两次。长段落会继续切分。

分块不超过 10 块时默认串行；超过 10 块时从 2 路并发开始，根据成功完成的请求逐步增加，最多 5 路。遇到 HTTP 429 或 503 时并发减半并短暂暂停派发新请求。`--workers N` 可指定 1–16 路固定并发；`--workers 0` 恢复自适应（默认）。结果始终按原文顺序输出；分块数少于指定并发数时，以分块数为上限。固定并发不自动收缩，请谨慎调高。

默认引擎优先 DeepSeek。若失败，会尝试 `sdcv` + ECDICT；离线词典只支持英译中、不超过 4 个词和 80 字符的单词或短语。**离线译文不写入缓存**。超出范围时会同时报告在线错误和离线词典限制。配置 `ENGINE=offline` 可以让 Super+T 只用词典。

默认目标语言根据原文中汉字与拉丁字母的数量判断；混排材料建议显式传 `--to`。`manz` 总是指定中文目标；翻译失败时显示原始 man 页。

## 手册排版

`man dash | dtr` 会根据页眉两端重复的 `DASH(1)` 这类标记识别手册，合并常见的七空格缩进正文续行，修复行尾自动断词。普通模式仍用温度 1.3，`manz` 使用 `--layout` 和温度 1.0。直接使用 `dtr` 时可以用 `-m` 追加提示词。

手册和 `--layout` 会优先按句末或换行分块。同段译文直接接续，正文由阅读器按窗口宽度折行。译文非空行数与原文一致时恢复原缩进和空行，否则尝试按段对齐。特殊表格和代码仍需核对。旧手册和排版模式的缓存保留在磁盘上，新规则使用独立的缓存键。

## 缓存与配置

DeepSeek 成功译文存在 `~/.cache/dtr/`。键包含原文、目标语言、模型、提示词版本、排版模式和 `-m` 内容。`-u` 强制刷新，`--no-cache` 跳过读写，`--clear-cache` 清空。失败和离线结果不写入。

配置在 `~/.config/tr-sel/config`，权限建议为 600。**不要提交真实密钥。**

```ini
ENGINE=auto
DEEPSEEK_API_KEY=你的密钥
DEEPSEEK_MODEL=deepseek-flash
DICT_DIR=~/.local/share/tr-sel/dict/stardict-ecdict-2.4.2
```

## 开发与记录

```bash
go test ./...
go build -o trtool .
```

[CHANGELOG.md](CHANGELOG.md) 记录 Go 版本的调整；[构建过程.md](构建过程.md) 是旧 Python 版本的历史记录。安装脚本会把旧入口备份到 `~/.local/share/translation-tools-backup/<时间>/`。当前工具只面向 Linux amd64 / GNOME Wayland 的实际使用场景，没有单独发布发行版。
