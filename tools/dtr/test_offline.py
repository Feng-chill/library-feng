"""Test the local adapter without downloading weights or starting a server."""

import fcntl
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import offline


class OfflineTests(unittest.TestCase):
    @patch("offline.complete", return_value="打印匹配行")
    def test_manual(self, complete):
        text = (
            "NAME\n  grep - print matching lines\n\nSYNOPSIS\n  grep [OPTION...] PATTERNS [FILE...]"
        )
        self.assertEqual(
            offline.translate_lines(text),
            "名称\n  grep - 打印匹配行\n\n用法概要\n  grep [OPTION...] PATTERNS [FILE...]",
        )
        complete.assert_called_once()

    @patch("offline.complete", side_effect=["运行 git 命令。", "运行 ZXQ0QXZ。"])
    def test_retry(self, complete):
        self.assertEqual(
            offline.translate_line("Run `git diff --cached`.", False), "运行 `git diff --cached`。"
        )
        self.assertEqual(complete.call_count, 2)

    @patch("offline.complete", return_value="选项丢失。")
    def test_reject_corrupted_parameters(self, _complete):
        line = "Use --force to overwrite /tmp/notes"
        self.assertEqual(offline.translate_line(line, False), line)

    def test_technical_literals(self):
        line = "Use -- before -r, --force, $HOME, /tmp/test or read(2) with 2>&1"
        self.assertEqual(
            offline.LITERAL.findall(line),
            ["--", "-r", "--force", "$HOME", "/tmp/test", "read(2)", "2>&1"],
        )

    @patch(
        "offline.request",
        return_value={"choices": [{"message": {"content": "半句"}, "finish_reason": "length"}]},
    )
    def test_truncation(self, _request):
        with self.assertRaises(RuntimeError):
            offline.complete("A long sentence", False, {})


class IdleTests(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        change = patch.object(offline, "HY", self.root)
        change.start()
        self.addCleanup(change.stop)

    def test_settings(self):
        self.assertEqual(offline.idle_settings(), (120, 1200))
        config = self.root / "idle.conf"
        config.write_text("40 0")
        self.assertEqual(offline.idle_settings(), (40, 0))
        config.write_text("100 99")
        with self.assertRaises(ValueError):
            offline.idle_settings()

    @patch("offline.stop_socket_owner")
    @patch("offline.time.monotonic", return_value=2000)
    def test_timer_guard(self, _clock, stop):
        last = self.root / "last-request"
        last.write_text("801")
        offline.stop_server(idle_only=True)
        stop.assert_not_called()
        last.write_text("800")
        with (self.root / "in-use.lock").open("a") as lock:
            fcntl.flock(lock, fcntl.LOCK_SH)
            offline.stop_server(idle_only=True)
            stop.assert_not_called()
        offline.stop_server(idle_only=True)
        stop.assert_called_once()
        (self.root / "idle.conf").write_text("120 0")
        offline.stop_server(idle_only=True)
        stop.assert_called_once()

    @patch("offline.arm_timer")
    @patch("offline.ensure_server")
    @patch("offline.translate_lines", return_value="译文")
    def test_rearm_on_completion(self, _translate, start, arm):
        self.assertEqual(offline.translate("text"), "译文")
        start.assert_called_once_with(120)
        self.assertEqual(arm.call_count, 2)
        (self.root / "idle.conf").write_text("42 0")
        arm.reset_mock()
        offline.translate("text")
        start.assert_called_with(42)
        arm.assert_not_called()


if __name__ == "__main__":
    unittest.main()
