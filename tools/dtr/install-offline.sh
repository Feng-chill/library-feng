#!/usr/bin/env bash
# 可选的本地英译中模型，运行时无需网络。
set -euo pipefail
if (( $# > 1 )); then
    echo "用法: $0 [模型文件.argosmodel]" >&2
    exit 2
fi
script_dir="$(cd "$(dirname "$0")" && pwd)"
root="$HOME/.local/share/tr-sel/offline"
model=translate-en_zh-1_9
sha256=433e7c4f034d87fbe2353161e05f18646d7999452f801a4e1f0378522b9850ab
deps=(ctranslate2==4.9.5 sentencepiece==0.2.3 numpy==2.6.0 pyyaml==6.0.5)
python="$root/venv/bin/python"
archive="${1:-}"
mkdir -p "$root"
tmp="$(mktemp -d "$root/.install.XXXXXXXX")"
trap 'rm -rf "$tmp"' EXIT

if [[ -z "$archive" ]]; then
    archive="$tmp/$model.argosmodel"
    curl -fL --retry 3 --connect-timeout 15 "https://argos-net.com/v1/$model.argosmodel" -o "$archive"
fi
if [[ "$(sha256sum < "$archive" | cut -d' ' -f1)" != "$sha256" ]]; then
    echo "模型 SHA-256 校验失败，请重新下载。" >&2
    exit 1
fi
unzip -q "$archive" -d "$tmp"

if command -v uv >/dev/null 2>&1; then
    if [[ ! -x "$python" ]]; then
        uv venv --python /usr/bin/python3 --no-project "$root/venv"
    fi
    uv pip install --python "$python" --only-binary=:all: "${deps[@]}"
else
    if [[ ! -x "$python" ]] || ! "$python" -m pip --version >/dev/null 2>&1; then
        /usr/bin/python3 -m venv "$root/venv"
    fi
    "$python" -m pip install --only-binary=:all: "${deps[@]}"
fi

# 先验证模型和推理脚本，再更新现有安装。
install -m 644 "$script_dir/offline.py" "$tmp/offline.py"
printf 'This is an offline translation test.' | "$python" -I "$tmp/offline.py"
cp -R "$tmp/$model" "$root/"
install -m 644 "$tmp/offline.py" "$root/offline.py"
echo "英译中模型安装完成，dtr 和 Super+T 均可使用。"
