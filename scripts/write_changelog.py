#!/usr/bin/env python3
"""
专门负责在每次打包前写入版本更新日志的脚本接口。
同时更新：
  1. app/src/main/java/com/davidzhu/wantnote/update/ChangelogRegistry.kt（App 内「关于 → 更新日志」读取）
  2. README.md（仓库变更日志）

用法：
  python3 scripts/write_changelog.py --version 0.22.0 --date 2026-11-29 --item "改动要点1" --item "改动要点2"
"""
import argparse
import datetime
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
REGISTRY_FILE = ROOT / "app/src/main/java/com/davidzhu/wantnote/update/ChangelogRegistry.kt"
README_FILE = ROOT / "README.md"
MARKER = "// CHANGELOG_ENTRIES_START"


def esc_kt(text: str) -> str:
    return text.replace("\\", "\\\\").replace('"', '\\"').replace("\n", "\\n")


def write_release_changelog(version: str, date_str: str, items: list[str]) -> None:
    version = version.strip()
    date_str = date_str.strip() or datetime.date.today().isoformat()
    clean_items = [x.strip() for x in items if x.strip()]
    if not version or not clean_items:
        raise ValueError("version and at least one --item are required")

    # 1. Update ChangelogRegistry.kt
    reg_src = REGISTRY_FILE.read_text(encoding="utf-8")
    if f'version = "{version}"' not in reg_src:
        lines = [
            "        ReleaseChangelog(",
            f'            version = "{esc_kt(version)}",',
            f'            date = "{esc_kt(date_str)}",',
            "            items = listOf(",
        ]
        for item in clean_items:
            lines.append(f'                "{esc_kt(item)}",')
        lines.append("            ),")
        lines.append("        ),")
        block = "\n".join(lines)
        assert MARKER in reg_src, f"Marker {MARKER} not found in {REGISTRY_FILE}"
        reg_src = reg_src.replace(MARKER, f"{MARKER}\n{block}", 1)
        REGISTRY_FILE.write_text(reg_src, encoding="utf-8")
        print(f"Prepended {version} to {REGISTRY_FILE.name}")
    else:
        print(f"{version} already exists in {REGISTRY_FILE.name}, skipped.")

    # 2. Update README.md
    if README_FILE.exists():
        readme = README_FILE.read_text(encoding="utf-8")
        if f"## {version}" not in readme:
            md_block = f"## {version}\n" + "".join(f"- {item}\n" for item in clean_items) + "\n"
            idx = readme.find("\n## ")
            if idx != -1:
                readme = readme[: idx + 1] + md_block + readme[idx + 1 :]
            else:
                readme = readme + "\n" + md_block
            README_FILE.write_text(readme, encoding="utf-8")
            print(f"Prepended {version} to {README_FILE.name}")
        else:
            print(f"{version} already exists in {README_FILE.name}, skipped.")


def main() -> None:
    parser = argparse.ArgumentParser(description="Write a new WantNote release entry to ChangelogRegistry.kt & README.md")
    parser.add_argument("--version", required=True, help="Version name, e.g. 0.21.0")
    parser.add_argument("--date", default=datetime.date.today().isoformat(), help="Release date YYYY-MM-DD")
    parser.add_argument("--item", action="append", required=True, help="Concise changelog bullet item (repeatable)")
    args = parser.parse_args()
    write_release_changelog(args.version, args.date, args.item)


if __name__ == "__main__":
    main()
