"""本地英译中。只使用已安装的 Argos OPUS-MT 模型，输入来自 stdin。"""
import re
import sys
from pathlib import Path

import ctranslate2
import sentencepiece

root = Path(__file__).resolve().parent / "translate-en_zh-1_9"
tokenizer = sentencepiece.SentencePieceProcessor(model_file=str(root / "sentencepiece.model"))
translator = ctranslate2.Translator(
    str(root / "model"), device="cpu", compute_type="int8", intra_threads=4
)


def segments(line):
    # 先按句切分。单句过长时优先在单词之间分块，避免截断输入。
    for sentence in re.split(r"(?<=[.!?])\s+(?=[A-Z0-9])", line.strip()):
        tokens = tokenizer.encode(sentence, out_type=str)
        while len(tokens) > 320:
            cut = next((i for i in range(320, 239, -1) if tokens[i].startswith("▁")), 320)
            yield tokens[:cut]
            tokens = tokens[cut:]
        if tokens:
            yield tokens


def translate(text):
    lines = text.split("\n")
    parts = [(i, tokens) for i, line in enumerate(lines) for tokens in segments(line)]
    results = translator.translate_batch(
        [tokens for _, tokens in parts], max_batch_size=8, beam_size=4,
        max_input_length=0, max_decoding_length=512, replace_unknowns=True
    )
    output = [[] for _ in lines]
    for (i, _), result in zip(parts, results, strict=True):
        words = "".join(result.hypotheses[0]).replace("▁", " ").strip()
        if not words:
            raise ValueError("本地模型返回了空译文")
        words = re.sub(r"\s+([，。！？、；：])", r"\1", words)
        words = re.sub(r"(?<=[\u4e00-\u9fff])([,!?])\s*", lambda m: {",": "，", "!": "！", "?": "？"}[m[1]], words)
        if output[i] and output[i][-1][-1] not in "。！？.!?":
            output[i].append(" ")
        output[i].append(words)
    return "\n".join("".join(line) for line in output)


if __name__ == "__main__":
    print(translate(sys.stdin.read()))
