#!/usr/bin/env python3
"""Generate categorized release notes and update CHANGELOG.md for CarPlayLegacy44.

Modes:
  1. Generate GitHub Release body (combining CHANGELOG.md section, git commits since the
     previous tag, APK SHA-256 checksum, and API-19 audit summary):
       python3 scripts/generate-changelog.py --release-notes v0.1.7 \
         --apk dist/CarPlayLegacy44-0.1.7-ARMv7.apk \
         --audit dist/audit-api19.txt \
         --signing release \
         --output dist/release-notes.md

  2. Update CHANGELOG.md for a new release version (promotes [Unreleased] and merges any
     uncategorized commits since the previous v* tag):
       python3 scripts/generate-changelog.py --update-changelog 0.1.8
"""
import argparse
import datetime
import hashlib
import os
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
CHANGELOG_PATH = ROOT / "CHANGELOG.md"

COMMIT_GROUPS = [
    ("新增功能", re.compile(r"^feat(?:\([^)]+\))?!?:(?:\s*)(.+)$", re.IGNORECASE)),
    ("问题修复", re.compile(r"^fix(?:\([^)]+\))?!?:(?:\s*)(.+)$", re.IGNORECASE)),
    ("性能优化与重构", re.compile(r"^(?:perf|refactor)(?:\([^)]+\))?!?:(?:\s*)(.+)$", re.IGNORECASE)),
    ("文档与构建", re.compile(r"^(?:docs|ci|build|test|chore)(?:\([^)]+\))?!?:(?:\s*)(.+)$", re.IGNORECASE)),
]


def run_git(*args: str) -> str:
    res = subprocess.run(
        ["git", *args],
        cwd=ROOT,
        stdout=subprocess.PIPE,
        stderr=subprocess.DEVNULL,
        text=True,
        check=False,
    )
    return res.stdout.strip()


PRERELEASE_RE = re.compile(r"(alpha|beta|rc|pre)", re.IGNORECASE)


def is_prerelease_tag(tag: str) -> bool:
    return bool(PRERELEASE_RE.search(tag))


def previous_tag(current_tag: str) -> str | None:
    tags = [t for t in run_git("tag", "--list", "v*", "--sort=-creatordate").splitlines() if t]
    skip_prereleases = not is_prerelease_tag(current_tag)
    for tag in tags:
        if tag == current_tag:
            continue
        if skip_prereleases and is_prerelease_tag(tag):
            continue
        return tag
    return None


def collect_commits(since_tag: str | None, until_ref: str = "HEAD") -> dict[str, list[str]]:
    rev_range = f"{since_tag}..{until_ref}" if since_tag else until_ref
    # Cap history when there is no previous tag so initial release notes stay concise.
    cmd = ["log", "--no-merges", "--pretty=format:%h%x09%s"]
    if not since_tag:
        cmd.extend(["-n", "20"])
    cmd.append(rev_range)
    raw = run_git(*cmd)
    grouped: dict[str, list[str]] = {
        "新增功能": [],
        "问题修复": [],
        "性能优化与重构": [],
        "文档与构建": [],
        "其他提交": [],
    }
    for line in raw.splitlines():
        if "\t" not in line:
            continue
        short_sha, subject = line.split("\t", 1)
        subject = subject.strip()
        if not subject or subject.lower().startswith("release v"):
            continue
        matched = False
        for group_name, pattern in COMMIT_GROUPS:
            m = pattern.match(subject)
            if m:
                grouped[group_name].append(f"- {m.group(1).strip()} (`{short_sha}`)")
                matched = True
                break
        if not matched:
            grouped["其他提交"].append(f"- {subject} (`{short_sha}`)")
    return {k: v for k, v in grouped.items() if v}


def extract_changelog_section(version: str) -> str | None:
    if not CHANGELOG_PATH.is_file():
        return None
    text = CHANGELOG_PATH.read_text(encoding="utf-8")
    escaped = re.escape(version)
    pattern = re.compile(
        rf"^## \[{escaped}\][^\n]*\n(.*?)(?=^## \[|\Z)",
        re.MULTILINE | re.DOTALL,
    )
    m = pattern.search(text)
    if not m:
        return None
    body = m.group(1).strip()
    body = re.sub(r"\n?---\s*$", "", body).strip()
    return body or None


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def human_size(size_bytes: int) -> str:
    return f"{size_bytes / (1024 * 1024):.2f} MB ({size_bytes:,} 字节)"


def build_release_notes(
    tag: str,
    apk_path: Path | None,
    source_archive_path: Path | None,
    audit_path: Path | None,
    signing_mode: str,
) -> str:
    version = tag.lstrip("vV")
    prev = previous_tag(tag)
    changelog_body = extract_changelog_section(version)
    unreleased_body = extract_changelog_section("Unreleased") if not changelog_body else None
    commits = collect_commits(prev, "HEAD")

    lines: list[str] = [f"# CarPlayLegacy44 {tag}", ""]

    if changelog_body:
        lines.extend(["## 更新内容", "", changelog_body, ""])
    elif unreleased_body:
        lines.extend(["## 更新内容", "", unreleased_body, ""])

    if commits and (prev is not None or (not changelog_body and not unreleased_body)):
        heading = f"## 提交记录（自 `{prev}` 起）" if prev else "## 最近提交"
        lines.extend([heading, ""])
        for group, items in commits.items():
            lines.append(f"### {group}")
            lines.extend(items)
            lines.append("")

    if apk_path and apk_path.is_file():
        digest = sha256_file(apk_path)
        size_str = human_size(apk_path.stat().st_size)
        signing_desc = (
            "正式发布签名（支持直接覆盖升级）"
            if signing_mode == "release"
            else "回退调试签名（若先前版本签名不同需先卸载旧版）"
        )
        lines.extend([
            "## 发布产物",
            "",
            "| 项目 | 说明 |",
            "|---|---|",
            f"| 安装包 | `{apk_path.name}` |",
            "| 应用包名 | `com.carplaylegacy44.app` |",
            "| 适用平台 | Android 4.3 / 4.4+（`minSdk 18`，32 位 ARMv7） |",
            f"| 文件大小 | {size_str} |",
            f"| 签名方式 | {signing_desc} |",
            f"| SHA-256 | `{digest}` |",
            "",
        ])

    if audit_path and audit_path.is_file():
        audit_text = audit_path.read_text(encoding="utf-8").strip()
        if audit_text:
            summary_lines = [
                ln for ln in audit_text.splitlines()
                if not ln.strip().startswith("hidden:")
            ]
            lines.extend([
                "## Android 4.4 (API 19) Dalvik 兼容性审计",
                "",
                "```text",
                *summary_lines,
                "```",
                "",
            ])

    commit_sha = run_git("rev-parse", "HEAD") or "unknown"
    repo_url = "https://github.com/git0x4c/CarPlayLegacy44"
    source_lines = [
        "## 源码与开源合规",
        "",
        f"- **版本源码**：{repo_url}/tree/{tag}",
        f"- **对应提交**：`{commit_sha}`",
    ]
    if source_archive_path and source_archive_path.is_file():
        src_sha = sha256_file(source_archive_path)
        source_lines.append(
            f"- **完整源码包（Corresponding Source）**：`{source_archive_path.name}`（SHA-256：`{src_sha}`）"
        )
    else:
        source_lines.append(
            f"- **完整源码包（Corresponding Source）**：{repo_url}/archive/refs/tags/{tag}.tar.gz"
        )
    source_lines.extend([
        "- **开源协议**：GNU AGPL-3.0（依据 GPL-3.0 第 13 条组合 GPL-3.0 组件，并遵循 Apache-2.0 / BSD-3-Clause / MIT 等依赖协议）",
        f"- **第三方声明**：[THIRD_PARTY_NOTICES.md]({repo_url}/blob/{tag}/THIRD_PARTY_NOTICES.md)",
        "- **应用内离线许可**：完整协议原文（`AGPL-3.0`、`GPL-3.0`、`Apache-2.0`、`BSD-3-Clause`、`MIT`）与第三方声明已内置于 APK（`设置 → 关于 → 开源许可证与法律声明`）。",
        "- **实验性认证材料说明**：公开代码仓库与源码压缩包**不包含**任何 MFi 认证材料。通过 `DIPLAY_AUTH_ASSETS_DIR` 构建的独立 Release APK 内置实验性非官方认证文件（`assets/offline-mfi/`），按设计可从 APK 提取，**不代表** Apple 官方 MFi 认证；开源许可证仅覆盖源码部分，不授予第三方凭据再分发权利。",
        "",
        "## 安装说明与致谢",
        "",
        "- Android 4.4.2 车机安装指南：[docs/INSTALL-4.4.2.md](docs/INSTALL-4.4.2.md)",
        "- 实车测试清单：[docs/CAR-TEST.md](docs/CAR-TEST.md)",
        "- 本项目基于 [CarLink](https://github.com/F-e-n-y-x/CarLink)、"
        "[DiPlay](https://github.com/shihabal3amri/DiPlay)、"
        "DiPlay 吉利 Android 4.3/4.4 移植版（`xikai6282`）、"
        "[xcertplay](https://github.com/shilapi/xcertplay) 与 "
        "[JmDNS](https://github.com/jmdns/jmdns) 构建，详见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。",
        "",
    ])
    lines.extend(source_lines)
    return "\n".join(lines)


def update_changelog(version: str) -> None:
    if not CHANGELOG_PATH.is_file():
        raise SystemExit(f"{CHANGELOG_PATH} does not exist")

    text = CHANGELOG_PATH.read_text(encoding="utf-8")
    if re.search(rf"^## \[{re.escape(version)}\]", text, re.MULTILINE):
        print(f"CHANGELOG.md already contains section [{version}]; leaving it intact.")
        return

    today = datetime.date.today().isoformat()
    prev = previous_tag(f"v{version}")
    unreleased = extract_changelog_section("Unreleased")
    commits = collect_commits(prev, "HEAD")

    section_lines = [f"## [{version}] - {today}", ""]
    if unreleased:
        section_lines.append(unreleased)
        section_lines.append("")
    elif commits:
        for group, items in commits.items():
            section_lines.append(f"### {group}")
            section_lines.extend(items)
            section_lines.append("")
    else:
        section_lines.extend(["### Changed", f"- Release {version}.", ""])

    new_section = "\n".join(section_lines).rstrip() + "\n\n---\n"
    unreleased_header = "## [Unreleased]"

    if unreleased_header in text:
        pattern = re.compile(
            r"^## \[Unreleased\][^\n]*\n.*?(?=^## \[|\Z)",
            re.MULTILINE | re.DOTALL,
        )
        replacement = f"## [Unreleased]\n\n---\n\n{new_section}\n"
        updated = pattern.sub(replacement, text, count=1)
    else:
        updated = f"# Changelog\n\n## [Unreleased]\n\n---\n\n{new_section}\n{text}"

    CHANGELOG_PATH.write_text(updated, encoding="utf-8")
    print(f"Updated {CHANGELOG_PATH} with section [{version}] - {today}.")


def main() -> int:
    parser = argparse.ArgumentParser(description="Generate release notes or update CHANGELOG.md")
    group = parser.add_mutually_exclusive_group(required=True)
    group.add_argument("--release-notes", metavar="TAG", help="Generate release notes for TAG (e.g. v0.1.7)")
    group.add_argument("--update-changelog", metavar="VERSION", help="Update CHANGELOG.md for VERSION (e.g. 0.1.8)")
    parser.add_argument("--apk", type=Path, help="Path to built release APK")
    parser.add_argument("--source-archive", type=Path, help="Path to Corresponding Source .tar.gz archive")
    parser.add_argument("--audit", type=Path, help="Path to audit-api19.py text output")
    parser.add_argument("--signing", default="release", choices=["release", "debug"], help="APK signing mode")
    parser.add_argument("--output", type=Path, help="Write release notes to file instead of stdout")
    args = parser.parse_args()

    if args.update_changelog:
        update_changelog(args.update_changelog.lstrip("vV"))
        return 0

    notes = build_release_notes(
        args.release_notes,
        args.apk,
        args.source_archive,
        args.audit,
        args.signing,
    )
    if args.output:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(notes, encoding="utf-8")
        print(f"Wrote release notes to {args.output}")
    else:
        sys.stdout.write(notes)
    return 0


if __name__ == "__main__":
    sys.exit(main())
