#!/usr/bin/env python3
"""Translate person names and job/subrole strings inside movie NFO files.

This is a one-off repair tool for NFO files written before the tMM addon started
translating person names/crew roles.  It does not scrape TMDb and does not touch
images, ratings, plots or other movie fields.

Only these fields are changed:
  actor/name, actor/role
  producer/name, producer/role
  crew/name, crew/role@subrole
  director text, credits text, writer text

Names/roles that already contain CJK characters are left alone.  Known English
job names use an explicit Chinese mapping; other English person names and job
strings use the same Google endpoint as the tinyMediaManager addon, and only
results containing Chinese characters are applied.
"""
from __future__ import annotations

import argparse
import concurrent.futures
import json
import os
import re
import shutil
import sys
import time
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET
from pathlib import Path

CJK = re.compile(r"[\u3400-\u9fff]")

ROLE_MAP = {
    "executive producer": "执行制片人",
    "producer": "制片人",
    "co-producer": "联合制片人",
    "co producer": "联合制片人",
    "associate producer": "联合制片人",
    "line producer": "执行制片",
    "director of photography": "摄影指导",
    "cinematography": "摄影指导",
    "camera": "摄影指导",
    "editor": "剪辑",
    "film editor": "剪辑",
    "assistant editor": "助理编辑",
    "online editor": "在线编辑",
    "composer": "作曲",
    "original music composer": "原创音乐作曲家",
    "original music": "原创音乐",
    "music": "音乐",
    "director": "导演",
    "writer": "编剧",
    "screenplay": "编剧",
    "story": "故事",
    "casting": "选角",
    "production design": "艺术指导",
    "art direction": "艺术指导",
    "visual effects": "视觉特效",
    "sound": "音效",
    "sound designer": "音效设计",
    "costume design": "服装设计",
    "makeup": "化妆",
    "make-up": "化妆",
    "hairstyling": "发型",
    "hair": "发型",
    "executive in charge of production": "制作总监",
    "production manager": "制片经理",
    "unit production manager": "执行制片经理",
    "assistant director": "助理导演",
    "first assistant director": "第一助理导演",
    "second assistant director": "第二助理导演",
    "third assistant director": "第三助理导演",
    "script supervisor": "剧本监督",
    "gaffer": "灯光师",
    "key grip": "机械组长",
    "production coordinator": "制作协调",
    "post-production supervisor": "后期制作主管",
    "visual effects supervisor": "视觉特效总监",
    "stunt coordinator": "特技协调",
    "animation director": "动画导演",
    "character designer": "角色设计",
    "art director": "艺术指导",
    "set decorator": "布景师",
    "property master": "道具师",
    "choreographer": "编舞",
    "dialect coach": "方言教练",
    "dialogue coach": "对白教练",
    "voice actor": "配音演员",
    "additional music": "附加音乐",
}


def has_cjk(value: str | None) -> bool:
    return bool(value and CJK.search(value))


def should_translate(value: str | None) -> bool:
    if not value:
        return False
    s = value.strip()
    if not s or has_cjk(s):
        return False
    # Keep pure punctuation/numeric values untouched.
    return any(ch.isalpha() for ch in s)


def role_translation(value: str | None) -> str | None:
    if not value or has_cjk(value):
        return None
    return ROLE_MAP.get(value.strip().lower())


def add_text(bucket: set[str], value: str | None) -> None:
    if should_translate(value):
        bucket.add(value.strip())


def iter_nfo_paths(roots: list[str], only: str | None = None):
    for root in roots:
        root_path = Path(root)
        if root_path.is_file():
            yield root_path
            continue
        if not root_path.exists():
            print(f"skip missing root: {root}", file=sys.stderr)
            continue
        for dirpath, _dirnames, filenames in os.walk(root_path):
            for filename in filenames:
                if not filename.lower().endswith(".nfo"):
                    continue
                p = Path(dirpath) / filename
                if only and only.lower() not in str(p).lower():
                    continue
                try:
                    r = ET.parse(p).getroot()
                except Exception:
                    continue
                if r.tag.lower() == "movie":
                    yield p


def collect(root: ET.Element, bucket: set[str], roles: set[str]) -> None:
    for tag in ("actor", "producer", "crew"):
        for person in root.findall(tag):
            add_text(bucket, person.findtext("name"))
            role = person.find("role")
            if role is None:
                continue
            if tag == "crew":
                add_text(roles, role.get("subrole"))
            else:
                add_text(roles, role.text)
    for tag in ("director", "credits", "writer"):
        for item in root.findall(tag):
            add_text(bucket, item.text)


def apply(root: ET.Element, cache: dict[str, str]) -> int:
    changed = 0

    def apply_role_element(role: ET.Element, tag: str) -> None:
        nonlocal changed
        if tag == "crew":
            subrole = role.get("subrole")
            if should_translate(subrole):
                mapped = role_translation(subrole) or cache.get(subrole.strip())
                if mapped:
                    role.set("subrole", mapped)
                    changed += 1
            # role.text is the tMM enum (CAMERA/EDITOR/PRODUCER/...); keep it.
            return
        if should_translate(role.text):
            mapped = role_translation(role.text) or cache.get(role.text.strip())
            if mapped:
                role.text = mapped
                changed += 1

    for tag in ("actor", "producer", "crew"):
        for person in root.findall(tag):
            name = person.find("name")
            if name is not None and should_translate(name.text):
                mapped = cache.get(name.text.strip())
                if mapped:
                    name.text = mapped
                    changed += 1
            role = person.find("role")
            if role is not None:
                apply_role_element(role, tag)

    for tag in ("director", "credits", "writer"):
        for item in root.findall(tag):
            if should_translate(item.text):
                mapped = cache.get(item.text.strip())
                if mapped:
                    item.text = mapped
                    changed += 1
    return changed


def fetch_batch(batch: list[str], source_lang: str = "auto") -> dict[str, str]:
    params = [
        ("client", "dict-chrome-ex"),
        ("sl", source_lang),
        ("tl", "zh-CN"),
    ] + [("q", value) for value in batch]
    url = "https://clients5.google.com/translate_a/t?" + urllib.parse.urlencode(params)
    request = urllib.request.Request(
        url,
        headers={
            "User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/120 Safari/537.36"
        },
    )
    with urllib.request.urlopen(request, timeout=30) as response:
        data = json.loads(response.read().decode("utf-8"))
    out: dict[str, str] = {}
    if not isinstance(data, list):
        return out
    for source, item in zip(batch, data):
        value = item
        if isinstance(value, list) and value:
            value = value[0]
        if isinstance(value, str) and value.strip() and has_cjk(value):
            out[source] = value.strip()
    return out


def translate_one_batch(batch: list[str], source_lang: str = "auto") -> dict[str, str]:
    last = None
    for attempt in range(4):
        try:
            return fetch_batch(batch, source_lang)
        except Exception as exc:
            last = exc
            time.sleep(1.5 * (attempt + 1))
    print(f"batch failed: {last}", file=sys.stderr)
    return {}


def translate_missing(values: set[str], cache: dict[str, str], cache_path: Path, workers: int, source_lang: str) -> int:
    pending = sorted(
        v for v in values
        if should_translate(v) and v.strip() not in cache and not role_translation(v)
    )
    pending = sorted({v.strip() for v in pending if v.strip() not in cache})
    batches = [pending[i:i + 20] for i in range(0, len(pending), 20)]
    total = len(pending)
    completed = 0
    with concurrent.futures.ThreadPoolExecutor(max_workers=max(1, workers)) as pool:
        futures = [pool.submit(translate_one_batch, batch, source_lang) for batch in batches]
        for future in concurrent.futures.as_completed(futures):
            cache.update(future.result())
            completed += 1
            if completed % 10 == 0:
                cache_path.write_text(json.dumps(cache, ensure_ascii=False, indent=1, sort_keys=True), encoding="utf-8")
                print(f"translated batches {completed}/{len(batches)}; names {min(completed * 20, total)}/{total}", flush=True)
    cache_path.write_text(json.dumps(cache, ensure_ascii=False, indent=1, sort_keys=True), encoding="utf-8")
    return total

def write_nfo(path: Path, root: ET.Element) -> None:
    header = '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n'
    body = ET.tostring(root, encoding="unicode")
    path.write_text(header + body, encoding="utf-8", newline="\n")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("roots", nargs="+", help="Movie NFO root directories or one NFO")
    parser.add_argument("--only", help="only paths containing this text (for a small test)")
    parser.add_argument("--backup-dir", help="copy original NFOs here before writing")
    parser.add_argument("--cache", default=str(Path(__file__).with_name("nfo-person-translation-cache.json")))
    parser.add_argument("--dry-run", action="store_true")
    parser.add_argument("--limit", type=int, default=0, help="debug: stop after this many NFOs")
    parser.add_argument("--workers", type=int, default=8, help="parallel translation requests")
    parser.add_argument("--source-lang", default="auto", help="Google source language (auto/en)")
    args = parser.parse_args()

    paths = []
    for path in iter_nfo_paths(args.roots, args.only):
        paths.append(path)
        if args.limit and len(paths) >= args.limit:
            break
    print(f"movie NFOs: {len(paths)}")
    if not paths:
        return 1

    cache_path = Path(args.cache)
    cache: dict[str, str] = {}
    if cache_path.exists():
        try:
            cache = json.loads(cache_path.read_text(encoding="utf-8"))
        except Exception:
            cache = {}

    docs = []
    names: set[str] = set()
    roles: set[str] = set()
    for path in paths:
        root = ET.parse(path).getroot()
        docs.append((path, root))
        collect(root, names, roles)

    print(f"unique person/name texts needing translation: {len(names)}")
    print(f"unique role/subrole texts needing translation: {len(roles)}")
    if args.dry_run:
        for example in sorted(names)[:20]:
            print("  name:", example)
        for example in sorted(roles)[:20]:
            print("  role:", example)
        return 0

    translated = translate_missing(names | roles, cache, cache_path, args.workers, args.source_lang)
    print(f"requested {translated} unique texts; cache={len(cache)}")

    backup_root = Path(args.backup_dir) if args.backup_dir else None
    changed_files = 0
    changed_fields = 0
    for path, root in docs:
        before = ET.tostring(root, encoding="unicode")
        count = apply(root, cache)
        after = ET.tostring(root, encoding="unicode")
        if count and after != before:
            if backup_root:
                # Back up by absolute drive/UNC path so multiple roots do not collide.
                try:
                    rel = Path(*path.parts[1:]) if path.anchor else Path(path.name)
                except Exception:
                    rel = Path(path.name)
                dst = backup_root / rel
                dst.parent.mkdir(parents=True, exist_ok=True)
                if not dst.exists():
                    shutil.copy2(path, dst)
            write_nfo(path, root)
            changed_files += 1
            changed_fields += count
            print(f"updated {path} ({count} fields)")
    print(f"done: changed_files={changed_files}, changed_fields={changed_fields}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
