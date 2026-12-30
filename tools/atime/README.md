# atime

**[Feng-chill](https://github.com/Feng-chill)** · Android 10+ · English / 简体中文 · **[Download APK / 下载 APK](https://github.com/Feng-chill/library-feng/releases/tag/atime-v0.1.4)**

安卓本地屏幕时长统计，界面灵感来自 [btop](https://github.com/aristocratos/btop)。源码公开，限非商业使用。

A small offline screen-time viewer for Android 10 and newer. It opens directly into a touch-operated terminal dashboard. Kotlin, Android Canvas, SQLite and JobScheduler. No account, network permission, foreground service or companion app.

[简体中文](#中文) · [License](LICENSE) · [Notices](app/src/main/assets/legal/NOTICE)

The interface takes inspiration from [btop](https://github.com/aristocratos/btop). This independent project is available for noncommercial use under [PolyForm Noncommercial 1.0.0](LICENSE). Keep the required notice and license or its URL with copies. Contact Feng-chill for commercial licensing. Third-party components retain their own licenses.

Required Notice: Copyright (c) 2026 Feng-chill (https://github.com/Feng-chill)

## Verify a release

Download the APK, the standalone source ZIP, `SHA256SUMS` and `SHA256SUMS.sig` from the release page. Use a trusted copy of [release-signers](release-signers) from this repository. From this directory, with release files in the current directory, run the following commands. The first uses OpenSSH, the last uses Android SDK Build Tools.

```sh
ssh-keygen -Y verify -f release-signers -I Feng-chill -n atime-release -s SHA256SUMS.sig < SHA256SUMS
sha256sum -c SHA256SUMS
./scripts/verify-apk.sh atime-0.1.4.apk
```

Official Android package `dev.feng.atime`. The SHA-256 fingerprint of its APK signing certificate is

```text
291b84242b35644ed06d08fd43c3e3289636b593648c08a7228add0d5bd6f5b6
```

The Android signing key and the release checksum signing key are separate. Compare the certificate with a previously trusted build before installing. Rebuilds signed with other keys cannot update an official installation.

## Use

1. Open atime, select **grant access** and enable usage access in Android settings.
2. Pick **1d**, **7d** or **30d**. Swipe horizontally to move one period. Tap the date for today. Hold it to pick the last day of the period. Tap a bar for the exact recorded duration in hours, minutes and seconds. Drag from the selected bar to inspect nearby columns.
3. Tap an app to see its sessions or export just that app. Use **export** for date ranges, **settings** for language, backups and **help**. Inside Help, switch between the guide and Q&A. Tap a question to expand its answer.

English is the default. Long lists scroll vertically. Narrow layouts drop the percentage column before shortening the time. Very short windows condense the chart or hide it.

## Timing and storage

- Device time covers interactive display intervals. App time estimates unlocked visibility from activity events, including STOP without PAUSE. Overlapping windows of one package are merged. Different visible apps can overlap, so percentages can sum to more than 100%.
- Android usage events cannot establish pixel-level visibility or attention. A missing stop, an overlay or vendor event filtering can change an estimate. A paused activity with no confirmed end falls back to its pause time. The first recovered day can be incomplete.
- The collector checks for available history when opened and requests a persisted job every six hours. While displaying today it refreshes once per minute. Android decides when background work runs. Force stops and battery restrictions can leave gaps once events expire.
- SQLite stores selected events, package labels, sessions and daily aggregates in the app sandbox. There is no age-based deletion. A day uses its saved time zone. Changes of time zone during a day or missing source events can affect boundaries. Uninstalling or clearing storage removes local history.
- A daily backup is optional. It rewrites the file chosen in the Android document picker after the first successful collection each day. Keep separate snapshots before migrations. Restoring a trusted atime database adds missing dates only. Existing dates win. Backups contain private usage history and are unencrypted.

## Data exchange

CSV and UTF-8 JSON Lines contain one record per observed package per local date. CSV includes integer seconds, HH:MM:SS and millisecond values. SQLite backup covers all dates regardless of the export filter.

For JSONL schema 1, merge by `(source, device_id, date, package)`. The device ID is a random database identifier. Prefer a newer `updated_at_ms` for the same key. The record type is `app_usage_daily`. Durations are integer milliseconds. The repeated `device_screen_ms` value should be taken once per date. Status is `open`, `partial` or `complete`. Missing records do not imply zero use. There is no direct sync service.

## Build

Use JDK 21 and Android SDK Platform 36 with Build Tools 36.0.0. Set `ANDROID_HOME` or supply a local `sdk.dir` in `local.properties`. The Gradle wrapper is included.

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintRelease
./gradlew :app:assembleRelease
```

Outputs are under `app/build/outputs/apk/`. Debug uses a separate application ID. Release builds use R8 and resource shrinking. Release output is unsigned unless a PKCS#12 key with alias `atime` and a matching `password` file exist in `~/.local/share/atime-signing/` (file name `atime.p12`). Keep signing material outside the repository, restrict access and back it up securely. Use the same key for future updates.

## 中文

作者为 [Feng-chill](https://github.com/Feng-chill)。界面灵感来自 [btop](https://github.com/aristocratos/btop)。atime 的原创代码与资源采用 [PolyForm Noncommercial 1.0.0](LICENSE)。允许非商业使用、修改和分享。分发时请保留许可文本或许可网址及[必要署名](app/src/main/assets/legal/NOTICE)。商业用途请另行取得授权。第三方组件沿用各自许可。

从[官方发布页](https://github.com/Feng-chill/library-feng/releases/tag/atime-v0.1.4)下载 APK。上方提供发布清单签名、文件校验和与 APK 证书的核验方法。自行构建时请使用自己的签名密钥。

atime 是独立运行的安卓屏幕时长工具，支持 Android 10 及以上。首次启动时开启「使用情况访问权限」。默认英文，在 **settings → language** 切换中文，在 **设置 → 帮助** 查看使用指南和常见问题。点问题可展开或收起答案。

- 首页可按天、最近 7 天或最近 30 天查看，点应用查看使用区间。左右滑动切换时段，单击日期回到今天，长按打开日历。点柱子查看该小时或当天的用时，精确到秒。从选中的柱子左右拖动可查看相邻列。
- 分屏应用分别计时，同一应用重叠区间只算一次。整机统计可交互屏幕时间，应用统计依据系统事件估算解锁时的可见时间。系统事件无法精确反映遮挡，厂商实现和缺失事件可能造成偏差。
- 历史保存在本机 SQLite，不按日期清除。约每六小时请求后台更新，打开时补记。系统可能延迟任务，长期强停可能留下缺口。
- 支持按日期和应用导出 CSV、JSONL，完整备份使用 SQLite。自动备份默认关闭。恢复只补缺失日期，已有日期保留。卸载或清除数据前请另存备份。导出文件和备份未加密，请妥善保管。
