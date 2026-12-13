#!/usr/bin/env python3
"""从 CHANGELOG.md 里提取指定版本的发行说明，供 CI 写进 GitHub Release。

用法：
    python3 scripts/release_notes.py v1.0.22+23

找不到对应版本时打印一段兜底说明（而不是让 release 没有正文）。
"""
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
CHANGELOG = ROOT / "CHANGELOG.md"


def extract(tag: str) -> str:
    text = CHANGELOG.read_text(encoding="utf-8")
    lines = text.splitlines()
    start = None
    for i, line in enumerate(lines):
        if line.strip().startswith("## ") and tag in line:
            start = i
            break
    if start is None:
        return ""
    # 从标题下一行开始，收集到下一个 "## " 标题为止
    out = []
    for line in lines[start + 1:]:
        if line.startswith("## "):
            break
        out.append(line)
    # 去掉首尾空行
    while out and not out[0].strip():
        out.pop(0)
    while out and not out[-1].strip():
        out.pop()
    return "\n".join(out)


if __name__ == "__main__":
    tag = sys.argv[1] if len(sys.argv) > 1 else ""
    notes = extract(tag)
    if not notes:
        notes = f"正式版 {tag}。包名 com.skipflow.app，与调试版可共存。"
    print(notes)
