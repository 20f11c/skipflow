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
        # 不要静默兜底。以前缺段落时会用一句固定文案发布，结果 release 详情页
        # 完全没有「这版改了什么」—— 用户看到的是一句没信息量的话。
        # 现在直接失败，让 CI 红掉，逼着补 CHANGELOG，发出去的正文才有内容。
        sys.stderr.write(
            f"错误：CHANGELOG.md 里找不到版本 {tag} 的段落。\n"
            f"发布前必须在 CHANGELOG.md 写好该版本的「改了什么 / 新增了什么」，"
            f"否则 release 详情页会缺发行说明。\n"
        )
        sys.exit(1)
    print(notes)
