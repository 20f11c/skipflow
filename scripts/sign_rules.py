#!/usr/bin/env python3
"""给官方规则包生成 ECDSA-P256 签名 sidecar（.sig）。

签名对象：规则包文件的原始字节（不做任何 JSON 规范化）。
验签方：Android 客户端 core/rules 的 RuleSignature（SHA256withECDSA）。

私钥**绝不入库**：通过环境变量 RULE_SIGNING_KEY 传入 PEM 文本或 PEM 文件路径。
与内置公钥配对；公钥变更必须同步更新 RuleSignature.OFFICIAL_PUB_DER_B64。

用法：
    RULE_SIGNING_KEY=/path/to/private.pem python3 scripts/sign_rules.py
    RULE_SIGNING_KEY="$(cat private.pem)" python3 scripts/sign_rules.py

默认对 rules/ 与 app/src/main/assets/rules/ 两份规则包各生成 .sig。
"""
import os
import sys
from pathlib import Path

try:
    from cryptography.hazmat.primitives import hashes, serialization
    from cryptography.hazmat.primitives.asymmetric import ec
except ImportError:
    sys.stderr.write(
        "错误：需要 cryptography 库（pip install cryptography）。\n"
    )
    sys.exit(1)

ROOT = Path(__file__).resolve().parent.parent


def load_private_key() -> ec.EllipticCurvePrivateKey:
    raw = os.environ.get("RULE_SIGNING_KEY", "").strip()
    if not raw:
        sys.stderr.write(
            "错误：未设置 RULE_SIGNING_KEY（PEM 私钥文本或文件路径）。\n"
            "私钥绝不入库，只在发布/签名时通过环境变量注入。\n"
        )
        sys.exit(1)
    # 既接受文件路径，也接受直接的 PEM 文本
    pem = Path(raw).read_bytes() if "\n" not in raw and Path(raw).is_file() else raw.encode()
    key = serialization.load_pem_private_key(pem, password=None)
    if not isinstance(key, ec.EllipticCurvePrivateKey) or not isinstance(key.curve, ec.SECP256R1):
        sys.stderr.write("错误：私钥必须是 ECDSA P-256（prime256v1）。\n")
        sys.exit(1)
    return key


def main() -> None:
    key = load_private_key()
    # ECDSA 签名带随机 nonce，同一内容签两次字节不同。
    # 因此只签一次 rules/ 规范源，再把同一份 .sig 复制到 assets，
    # 保证两处逐字节一致（Kimi优化方案 阶段B 资产一致性要求）。
    canonical = ROOT / "rules"
    for rule in sorted(canonical.glob("*.json")):
        data = rule.read_bytes()
        sig = key.sign(data, ec.ECDSA(hashes.SHA256()))
        import base64
        sig_text = base64.b64encode(sig).decode("ascii") + "\n"
        rule.with_suffix(rule.suffix + ".sig").write_text(sig_text, encoding="ascii")
        print(f"已签名: rules/{rule.name}")
        dest_dir = ROOT / "app" / "src" / "main" / "assets" / "rules"
        if dest_dir.is_dir():
            dest = dest_dir / (rule.name + ".sig")
            dest.write_text(sig_text, encoding="ascii")
            print(f"已同步: app/src/main/assets/rules/{dest.name}")
    print("完成。rules/ 与 assets/rules/ 的 .sig 逐字节一致。")


if __name__ == "__main__":
    main()
