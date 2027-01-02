# dtr：划词与管道翻译

在 Ubuntu / GNOME Wayland 下用 `dtr` 翻译管道和文件，用 **Super+T** 翻译选区，用 `manz` 阅读中文手册。在线翻译使用 DeepSeek。断网时可用 ECDICT 查单词和短语，也可选装本地英译中模型翻译整句。

## 快速开始

### 1. 安装工具和离线词典

以下命令适用于 Ubuntu 24.04（Go 1.22+）。已克隆仓库时，直接进入 `tools/dtr` 运行 [安装脚本](install.sh)。

```bash
sudo apt install git golang-go wl-clipboard zenity sdcv bat unzip curl
git clone --depth 1 https://github.com/Feng-chill/library-feng.git
cd library-feng/tools/dtr
./install.sh
export PATH="$HOME/.local/bin:$PATH"
printf 'Apple!\n' | dtr --engine offline --no-cache
```

看到“苹果”就说明词典可用。首次安装会从 [ECDICT 发行页](https://github.com/skywind3000/ECDICT/releases/tag/1.0.28) 下载词典，已有词典会复用。脚本把程序装到 `~/.local/bin/`，在当前 GNOME 会话注册 Super+T，重新打开 Zsh 后即可使用 `manz`。参见 [词典许可证](ECDICT-LICENSE)。

### 2. 按需安装离线整句翻译

只用在线翻译和 ECDICT 查词时可以跳过这一步。离线整句翻译使用 [腾讯 Hy-MT2-1.8B Q6_K](https://huggingface.co/tencent/Hy-MT2-1.8B-GGUF/tree/6c541cd9ceb0f6ae60efb2c29fb597a498203db1)，需要系统 Python 3.9+ 和支持 Unix 套接字、空闲卸载的 `llama-server`。模型约 1.47 GB，仓库不包含权重。参见 [模型许可证](HY-MT-LICENSE)。

已有 llama.cpp 时，在 `tools/dtr` 中执行以下命令。旧版用户先运行上面的 `./install.sh` 更新 Go 程序。

```bash
./install-offline.sh
printf 'I am reading a book.\n' | dtr --engine offline --no-cache
```

[安装脚本](install-offline.sh) 优先使用 `DTR_LLAMA_SERVER` 指定的可执行文件，其次查找上次保存的路径、系统 PATH 和 `~/apps/llama.cpp/build/bin/llama-server`。首次安装会下载并校验模型，后续安装复用校验通过的文件。已有同版本 GGUF 时可以完全离线安装。

```bash
DTR_LLAMA_SERVER=/path/to/llama-server ./install-offline.sh /path/to/Hy-MT2-1.8B-Q6_K.gguf
```

<details>
<summary>尚未安装 llama.cpp 时，从源码构建已测试的版本</summary>

在 `tools/dtr` 中运行，下面的命令使用新目录 `~/apps/dtr-llama.cpp`，不改动其他 llama.cpp 安装。

```bash
sudo apt install python3 build-essential cmake git libssl-dev
(
    set -e
    dir="$HOME/apps/dtr-llama.cpp"
    mkdir -p "$HOME/apps"
    mkdir "$dir"
    git -C "$dir" init
    git -C "$dir" fetch --depth 1 https://github.com/ggml-org/llama.cpp.git adb55e5148dc93bcdca7212a2d1df3ccc422959a
    git -C "$dir" checkout --detach FETCH_HEAD
    cmake -S "$dir" -B "$dir/build" -DCMAKE_BUILD_TYPE=Release -DLLAMA_BUILD_UI=OFF
    cmake --build "$dir/build" --target llama-server -j 4
    DTR_LLAMA_SERVER="$dir/build/bin/llama-server" ./install-offline.sh
)
```

</details>

从 OPUS-MT 升级后无需 Python 虚拟环境。安装脚本保留旧文件，验证混元正常工作后可移除 `~/.local/share/tr-sel/offline/` 下旧版专用的 `translate-en_zh-1_9/`、`venv/` 和旧入口 `offline.py`。请保留 `hy-mt/`。

### 3. 按需启用在线翻译

编辑 `~/.config/tr-sel/config`，填入 `DEEPSEEK_API_KEY`，保留 `ENGINE=auto`。安装脚本会保留已有配置。选中一段英文按 **Super+T**，或在终端里运行 `echo 'Hello world.' | dtr`。

### 本地模型空闲时会怎样？

模型、后端脚本和服务路径保存在 `~/.local/share/tr-sel/offline/hy-mt/`。安装时会试译一句。日常使用中，只有本地整句翻译需要启动专用的 `llama-server`。服务只通过用户目录下的 Unix 套接字通信，不监听 TCP 端口。连续翻译复用进程，长文建议使用 `dtr --engine offline --workers 1`。

默认从最后一次本地推理结束起计时，两个时限从同一时刻算起。

| 空闲时间 | 服务状态 | 下一次离线整句翻译 |
| --- | --- | --- |
| 不到 2 分钟 | 模型留在内存中 | 直接推理 |
| 满 2 分钟 | 卸载权重和推理缓存，保留服务进程 | 重新加载模型 |
| 满 20 分钟 | 退出 dtr 专用服务 | 自动启动服务并加载模型 |

新一次本地推理会重新计时。**在线翻译成功、命中译文缓存、ECDICT 查到词条均不会唤醒模型或刷新计时。** 即使已联网，DeepSeek 超时或报错也可能触发自动回退。使用 `dtr --engine deepseek` 或为 Super+T 设置 `ENGINE=deepseek` 可以关闭自动回退。

[llama.cpp 的空闲休眠](https://github.com/ggml-org/llama.cpp/blob/adb55e5148dc93bcdca7212a2d1df3ccc422959a/tools/server/README.md#sleeping-on-idle) 会保留监听进程、运行时和动态库。休眠后仍可看到进程的常驻内存（RSS），其中包含共享页。完全退出后，该进程的内存随之释放。两个动作都保留磁盘上的模型、词典和译文缓存。

#### 自定义两个时限

在 `tools/dtr` 目录重新运行安装脚本，参数单位为秒。校验通过的本地模型可以复用。脚本保存设置并重启 dtr 专用服务以应用新参数。后续省略的参数沿用上次设置。

```bash
# 空闲 2 分钟卸载，满 20 分钟退出（默认值）
./install-offline.sh --unload-after 120 --exit-after 1200

# 空闲 1 分钟卸载，满 5 分钟退出
./install-offline.sh --unload-after 60 --exit-after 300

# 保留服务进程，仅自动卸载模型
./install-offline.sh --exit-after 0
```

`--unload-after` 必须为正整数，`--exit-after` 必须为 0 或不小于卸载时间。自动退出使用 Linux 用户会话的 systemd 定时器，无需开机启动或额外常驻监控进程。没有可用的用户级 systemd 时，翻译和模型卸载仍可用，自动退出无法保证。定时器只会停止通过套接字、用户、程序和模型路径校验的 dtr 专用服务。

```bash
# 查看本机设置（依次为卸载和退出秒数）以及下一次退出时间
cat ~/.local/share/tr-sel/offline/hy-mt/idle.conf
systemctl --user list-timers --all dtr-hy-idle.timer
```

## 使用

```bash
printf 'Hello world.\n' | dtr
printf 'Apple!\n' | dtr --engine offline
printf 'I am reading a book.\n' | dtr --engine offline
cat notes.txt | dtr --to zh
dtr --to en notes.zh.txt
dtr --layout --to zh manual.txt
man nc | dtr -m '术语保持英文'
dtr --workers 4 large.txt
manz nc
manz -u nc
```

命令行位置参数是文件名。直接翻译一段文字可用管道或 `dtr <<< 'Hello!'`（Bash、Zsh）。

选中英文后按 **Super+T**，工具读取 Wayland PRIMARY 选区并译成中文。它不会悄悄翻译旧剪贴板；需要翻译复制的内容时可运行 `tr-sel --clipboard`。可用 `tr-sel --to en` 翻译成英文，`TR_SEL_STDOUT=1 tr-sel` 输出调试结果。超过 12000 字符的选区会明确报错，长文请使用 `dtr`。

`dtr` 支持 `-u` / `--update`、`--no-cache`、`--clear-cache`、`--layout`、`-m` / `--message`、`--to zh|en|auto`、`--engine auto|deepseek|offline`、`--workers 0..16`。`stdout` 只输出完整译文；进度和错误走 `stderr`。任何一块失败时返回非零状态，不输出半成品。

## 在线、离线与排版

普通翻译使用简洁提示词与温度 1.3；`--layout` 使用技术文档排版提示词与温度 1.0；`-m` 会在所选提示词后追加自定义指令。请求显式关闭思考模式，使温度参数生效。单次请求超时 60 秒，建立连接限时 4 秒，对暂时网络错误、限流及服务端错误最多重试两次。长段落会继续切分。

分块不超过 10 块时默认串行；超过 10 块时从 2 路并发开始，根据成功完成的请求逐步增加，最多 5 路。遇到 HTTP 429 或 503 时并发减半并短暂暂停派发新请求。`--workers N` 可指定 1–16 路固定并发；`--workers 0` 恢复自适应（默认）。结果始终按原文顺序输出；分块数少于指定并发数时，以分块数为上限。固定并发不自动收缩，请谨慎调高。

默认模式下，未命中缓存时先用 DeepSeek。自动英译中时，遇到拨号或 DNS 连接失败，本次调用的后续分块直接转到离线翻译，下次调用重新尝试在线。每块在线尝试总时间最多 60 秒，120 字符以内最多 12 秒。

离线仅支持英译中。短输入优先查询 `sdcv` + ECDICT，忽略常见首尾标点并尝试不同大小写。未收录的单词明确报错。多词输入未命中、超过 4 个词或 80 字符、含换行的文本交给已安装的本地模型。混元后端提供技术术语提示，并对手册用法区、命令选项和路径等做保护。若重试后仍检测到参数变化，会保留该行原文。离线模型不执行自定义提示词。**离线译文不写入缓存**。用 `dtr --engine offline` 或在配置中为 Super+T 设置 `ENGINE=offline` 可以跳过在线请求。

默认目标语言根据原文中汉字与拉丁字母的数量判断；混排材料建议显式传 `--to`。`manz` 总是指定中文目标；翻译失败时显示原始 man 页。

## 手册排版

`man dash | dtr` 会根据页眉两端重复的 `DASH(1)` 这类标记识别手册，合并常见的七空格缩进正文续行，修复行尾自动断词。普通模式仍用温度 1.3，`manz` 使用 `--layout` 和温度 1.0。直接使用 `dtr` 时可以用 `-m` 追加提示词。

手册和 `--layout` 会优先按句末或换行分块。同段译文直接接续，正文由阅读器按窗口宽度折行。译文非空行数与原文一致时恢复原缩进和空行，否则尝试按段对齐。特殊表格和代码仍需核对。旧手册和排版模式的缓存保留在磁盘上，新规则使用独立的缓存键。

## 缓存与配置

`dtr` 和 **Super+T** 共用在线译文缓存。两者都会先查缓存，包括 `dtr --engine offline` 和配置了 `ENGINE=offline` 的 Super+T。命中时直接返回译文并显示缓存时间，无需联网。未命中时，强制离线模式只用词典或本地模型。

**只有所有分块都在线翻译成功时才保存译文。** 只要有一块用了离线翻译，整篇就不会新增或覆盖缓存。Super+T 也会保存成功的在线译文，旧版本未保存的划词结果无法补回。

缓存目录默认为 `~/.cache/dtr/`，设置了 `XDG_CACHE_HOME` 时使用其下的 `dtr/`。缓存按原文、目标语言、模型、提示词版本、排版模式和 `-m` 内容区分。选区与管道输入可以复用相同译文，兼容旧缓存中常见的 LF、CRLF 行尾。

| 命令 | 行为 |
| --- | --- |
| `dtr --engine offline` | 先查已有在线译文，未命中时离线翻译 |
| `dtr --engine offline --no-cache` | 直接使用本地词典或模型，跳过缓存读写 |
| `dtr -u` | 跳过读取，只有全部在线翻译成功时才更新缓存 |
| `dtr --no-cache` | 跳过缓存读写，仍可在线翻译 |
| `dtr --clear-cache` | 清空两个入口共享的译文缓存 |

配置在 `~/.config/tr-sel/config`，权限建议为 600。**不要提交真实密钥。**

```ini
ENGINE=auto
DEEPSEEK_API_KEY=你的密钥
DEEPSEEK_MODEL=deepseek-flash
DICT_DIR=~/.local/share/tr-sel/dict/stardict-ecdict-2.4.2
```

## 开发与记录

```bash
go test -race ./...
python3 -m unittest test_offline
go build -o trtool .
```

[CHANGELOG.md](CHANGELOG.md) 记录 Go 版本的调整；[构建过程.md](构建过程.md) 是旧 Python 版本的历史记录。安装脚本会把旧入口备份到 `~/.local/share/translation-tools-backup/<时间>/`。当前工具只面向 Linux amd64 / GNOME Wayland 的实际使用场景，没有单独发布发行版。
