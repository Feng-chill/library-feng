#!/usr/bin/env bash
# 从源码安装到当前用户。
set -euo pipefail
cd "$(dirname "$0")"

for tool in go wl-paste zenity sdcv batcat unzip; do
    if ! command -v "$tool" >/dev/null 2>&1; then
        printf '缺少依赖：%s（Ubuntu: sudo apt install wl-clipboard zenity sdcv bat unzip）\n' "$tool" >&2
        exit 1
    fi
done
build_bin="$(mktemp)"
download_zip=""
trap 'rm -f "$build_bin"; [[ -z "$download_zip" ]] || rm -f "$download_zip"' EXIT
go build -o "$build_bin" .

dict_dir="$HOME/.local/share/tr-sel/dict/stardict-ecdict-2.4.2"
dict_zip=""
if [[ ! -f "$dict_dir/stardict-ecdict-2.4.2.ifo" ]]; then
    if [[ -f ./ecdict-stardict-28.zip ]]; then
        dict_zip=./ecdict-stardict-28.zip
    else
        command -v curl >/dev/null 2>&1 || { printf '缺少 curl，无法下载离线词典\n' >&2; exit 1; }
        download_zip="$(mktemp)"
        dict_zip="$download_zip"
        curl -fL --retry 3 --connect-timeout 15 \
            'https://github.com/skywind3000/ECDICT/releases/download/1.0.28/ecdict-stardict-28.zip' \
            -o "$dict_zip"
    fi
fi

bin="$HOME/.local/bin"
backup="$HOME/.local/share/translation-tools-backup/$(date +%Y%m%d-%H%M%S)"
mkdir -p "$bin" "$backup" "$HOME/.config/tr-sel" "$HOME/.config/translation-tools"
for file in dtr dstrans tr-sel trans-api.py trtool; do
    if [[ -e "$bin/$file" || -L "$bin/$file" ]]; then
        cp -a -- "$bin/$file" "$backup/$file"
    fi
done
install -m 755 "$build_bin" "$bin/trtool"
install -m 755 tr-sel "$bin/tr-sel"
ln -sfn trtool "$bin/dstrans"
ln -sfn trtool "$bin/dtr"
# 旧 Python 后端已备份，现有入口均改用 Go。
rm -f "$bin/trans-api.py"
install -m 644 manz.zsh "$HOME/.config/translation-tools/manz.zsh"

zshrc="$HOME/.zshrc"
if [[ -f "$zshrc" ]]; then
    cp -a -- "$zshrc" "$backup/zshrc"
    temp="$(mktemp)"
    awk '
        /^# manz: 翻译后的 man 页，用 bat 分页阅读$/ { old=1; next }
        old && /^}$/ { old=0; next }
        !old && $0 != "source \"$HOME/.config/translation-tools/manz.zsh\"" { print }
    ' "$zshrc" >"$temp"
    cat "$temp" >"$zshrc"
    rm -f "$temp"
fi
printf '\nsource "$HOME/.config/translation-tools/manz.zsh"\n' >>"$zshrc"

config="$HOME/.config/tr-sel/config"
if [[ ! -e "$config" ]]; then
    install -m 600 config.example "$config"
fi

if [[ -n "$dict_zip" ]]; then
    mkdir -p "$HOME/.local/share/tr-sel/dict"
    unzip -q -o "$dict_zip" -d "$HOME/.local/share/tr-sel/dict"
fi

# 在 GNOME 会话中注册或更新 Super+T；没有会话时允许稍后手工设置。
binding_path='/org/gnome/settings-daemon/plugins/media-keys/custom-keybindings/tr-sel/'
binding_schema="org.gnome.settings-daemon.plugins.media-keys.custom-keybinding:$binding_path"
if command -v gsettings >/dev/null 2>&1 && [[ -n "${DBUS_SESSION_BUS_ADDRESS:-}" ]]; then
    current="$(gsettings get org.gnome.settings-daemon.plugins.media-keys custom-keybindings 2>/dev/null || true)"
    if [[ "$current" != *"$binding_path"* ]]; then
        if [[ "$current" == '[]' || -z "$current" ]]; then
            gsettings set org.gnome.settings-daemon.plugins.media-keys custom-keybindings "['$binding_path']" || true
        else
            gsettings set org.gnome.settings-daemon.plugins.media-keys custom-keybindings "${current%]} , '$binding_path']" || true
        fi
    fi
    gsettings set "$binding_schema" name '划词翻译' || true
    gsettings set "$binding_schema" command "$bin/tr-sel" || true
    gsettings set "$binding_schema" binding '<Super>t' || true
fi

printf '安装完成。旧文件备份：%s\n' "$backup"
printf '请检查 %s 中的 DEEPSEEK_API_KEY，然后重新打开终端以加载 manz。\n' "$config"
