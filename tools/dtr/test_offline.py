"""Test the local adapter without downloading weights or starting a server."""

import unittest
from unittest.mock import patch

import offline


class OfflineTests(unittest.TestCase):
    @patch("offline.ensure_server")
    @patch("offline.complete", return_value="打印匹配行")
    def test_manual(self, complete, _server):
        text = (
            "NAME\n  grep - print matching lines\n\nSYNOPSIS\n  grep [OPTION...] PATTERNS [FILE...]"
        )
        self.assertEqual(
            offline.translate(text),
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


if __name__ == "__main__":
    unittest.main()
