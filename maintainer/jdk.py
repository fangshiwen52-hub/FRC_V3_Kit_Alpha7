"""自動尋找本機的 JDK 25（優先使用 WPILib 2027 Alpha 7 內建 JDK）。"""
import glob
import os
import pathlib
import shutil
import subprocess
import sys


def _is_jdk25(javac_path: pathlib.Path) -> bool:
    if not javac_path.is_file():
        return False
    try:
        r = subprocess.run([str(javac_path), "-version"], capture_output=True, text=True)
        return "javac 25" in (r.stdout + r.stderr)
    except OSError:
        return False


def find_jdk25() -> pathlib.Path:
    ext = ".exe" if os.name == "nt" else ""
    candidates: list[pathlib.Path] = []
    if os.name == "nt":
        pub = os.environ.get("PUBLIC", r"C:\Users\Public")
        candidates.append(pathlib.Path(pub) / "wpilib" / "2027_alpha7" / "jdk")
    candidates.append(pathlib.Path.home() / "wpilib" / "2027_alpha7" / "jdk")
    if os.environ.get("JAVA_HOME"):
        candidates.append(pathlib.Path(os.environ["JAVA_HOME"]))
    for pattern in (
        "/Library/Java/JavaVirtualMachines/*25*/Contents/Home",
        "/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home",
        "/usr/local/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home",
        "/usr/lib/jvm/java-25-openjdk-*",
        "/usr/lib/jvm/*25*",
    ):
        candidates.extend(pathlib.Path(p) for p in sorted(glob.glob(pattern)))
    javac_on_path = shutil.which("javac")
    if javac_on_path:
        candidates.append(pathlib.Path(javac_on_path).resolve().parent.parent)

    for root in candidates:
        if _is_jdk25(root / "bin" / f"javac{ext}"):
            return root
    sys.exit("找不到 JDK 25（含 javac）。請先安裝 WPILib 2027 Alpha 7 或設定 JAVA_HOME。")


def tool(name: str) -> str:
    ext = ".exe" if os.name == "nt" else ""
    return str(find_jdk25() / "bin" / f"{name}{ext}")
