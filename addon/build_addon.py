#!/usr/bin/env python3
"""Build the tinyMediaManager zh-cast addon JAR.

Usage:
  python addon/build_addon.py --tmm-home "C:\\tinyMediaManagerV5"

Requirements:
  * Python 3.8+
  * A JDK with javac (JAVA_HOME/bin/javac, or javac on PATH)
  * tinyMediaManager installation containing tmm.jar and lib/
"""
import argparse, os, shutil, subprocess, sys, zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent
SRC = ROOT / "src" / "main" / "java"
RES = ROOT / "src" / "main" / "resources"
BUILD = ROOT / "build" / "classes"
DEFAULT_OUT = ROOT / "dist" / "zh-cast-addon.jar"

def find_javac(java_home=None):
    if java_home:
        p = Path(java_home) / "bin" / ("javac.exe" if os.name == "nt" else "javac")
        if p.exists():
            return str(p)
    env_home = os.environ.get("JAVA_HOME")
    if env_home:
        p = Path(env_home) / "bin" / ("javac.exe" if os.name == "nt" else "javac")
        if p.exists():
            return str(p)
    found = shutil.which("javac")
    if found:
        return found
    raise SystemExit("javac not found: set JAVA_HOME or add javac to PATH")

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--tmm-home", default=os.environ.get("TMM_HOME"), help="tinyMediaManager install directory")
    ap.add_argument("--java-home", default=os.environ.get("JAVA_HOME"), help="JDK directory containing bin/javac")
    ap.add_argument("--out", default=str(DEFAULT_OUT))
    args = ap.parse_args()
    if not args.tmm_home:
        raise SystemExit("--tmm-home is required (or set TMM_HOME)")
    tmm = Path(args.tmm_home)
    tmm_jar = tmm / "tmm.jar"
    libs = tmm / "lib"
    if not tmm_jar.exists():
        raise SystemExit(f"tmm.jar not found: {tmm_jar}")
    javac = find_javac(args.java_home)
    if BUILD.exists():
        shutil.rmtree(BUILD)
    BUILD.mkdir(parents=True)
    sources = sorted(str(p) for p in SRC.rglob("*.java"))
    if not sources:
        raise SystemExit("no Java source files found")
    cp = str(tmm_jar)
    if libs.is_dir():
        cp += os.pathsep + str(libs / "*")
    cmd = [javac, "-encoding", "UTF-8", "-cp", cp, "-d", str(BUILD), *sources]
    print(" ".join(cmd))
    subprocess.run(cmd, check=True)
    if RES.is_dir():
        for p in RES.rglob("*"):
            if p.is_file():
                dst = BUILD / p.relative_to(RES)
                dst.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(p, dst)
    out = Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\nCreated-By: tmm-zh-cast-addon\r\n\r\n")
        for p in sorted(BUILD.rglob("*")):
            if p.is_file():
                z.write(p, p.relative_to(BUILD).as_posix())
    print(f"built: {out} ({out.stat().st_size} bytes)")

if __name__ == "__main__":
    main()
