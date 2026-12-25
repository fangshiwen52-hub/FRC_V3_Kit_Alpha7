"""跨平台建置與完整驗證腳本（Windows / macOS / Linux，需要 JDK 25 與 Python 3）。

用法：
  python maintainer/build.py                      # 重打包 v3check.jar（沿用現有 JAR 內的官方 javacPlugin）
  python maintainer/build.py --plugin <目錄>       # 使用指定目錄的官方 javacPlugin 重打包
  python maintainer/build.py --all                # 重打包 + 同步規則與規範書 + 跑全部測試
  python maintainer/build.py --test               # 只跑全部測試（題庫、對照表、行為測試、範本自檢）
"""
import argparse
import os
import pathlib
import shutil
import subprocess
import sys
import tempfile
import zipfile

from jdk import tool

HERE = pathlib.Path(__file__).parent
ROOT = HERE.parent
PROJECT = ROOT / "project"
JAR = PROJECT / ".frc-v3" / "v3check.jar"
API_JAR = PROJECT / ".frc-v3" / "lib" / "wpilib-2027.0.0-alpha-7-api.jar"
TEMPLATES = PROJECT / ".frc-v3" / "templates"


def run(cmd: list[str], cwd: pathlib.Path | None = None) -> None:
    print(">", " ".join(cmd), flush=True)
    r = subprocess.run(cmd, cwd=cwd)
    if r.returncode != 0:
        sys.exit(r.returncode)


def build_jar(plugin_dir: pathlib.Path | None) -> None:
    javac = tool("javac")
    jar = tool("jar")
    with tempfile.TemporaryDirectory() as tmp:
        out = pathlib.Path(tmp) / "classes"
        out.mkdir()
        if plugin_dir is not None:
            org_src = plugin_dir / "org"
            if not org_src.is_dir():
                sys.exit(f"找不到 {org_src}")
            shutil.copytree(org_src, out / "org")
            plugin_cp = str(plugin_dir)
        else:
            if not JAR.is_file():
                sys.exit("找不到現有的 v3check.jar，請用 --plugin 指定官方 javacPlugin 編譯後的目錄。")
            with zipfile.ZipFile(JAR) as zf:
                for name in zf.namelist():
                    if name.startswith("org/") and not name.endswith("/"):
                        dest = out / name
                        dest.parent.mkdir(parents=True, exist_ok=True)
                        dest.write_bytes(zf.read(name))
            plugin_cp = str(out)

        checker = HERE / "checker" / "v3check"
        run([
            javac,
            "--add-exports", "jdk.compiler/com.sun.tools.javac.tree=ALL-UNNAMED",
            "-encoding", "UTF-8",
            "-cp", plugin_cp,
            "-d", str(out),
            str(checker / "V3Check.java"),
            str(checker / "Names.java"),
            str(checker / "ApiLookup.java"),
        ])
        run([
            javac,
            "--release", "8",
            "-Xlint:-options",
            "-encoding", "UTF-8",
            "-d", str(out),
            str(checker / "Launch.java"),
        ])
        mf = pathlib.Path(tmp) / "MANIFEST.MF"
        mf.write_text(
            "Main-Class: v3check.Launch\nAdd-Exports: jdk.compiler/com.sun.tools.javac.tree\n",
            encoding="utf-8",
        )
        run([jar, "cfm", str(JAR), str(mf), "-C", str(out), "."])
    print("已更新", JAR, flush=True)


def sync_docs() -> None:
    run([
        sys.executable,
        str(HERE / "make_spec.py"),
        str(ROOT / "FRC_Commands_v3_開發規範書_Alpha7.md"),
        str(PROJECT / ".frc-v3" / "SPEC.md"),
    ])


def test_snippets() -> None:
    print("\n=== 編譯規範書對照表（snippets/Snippets.java） ===", flush=True)
    javac = tool("javac")
    with tempfile.TemporaryDirectory() as tmp:
        run([
            javac,
            "-encoding", "UTF-8",
            "-cp", str(API_JAR),
            "-d", tmp,
            str(HERE / "snippets" / "Snippets.java"),
        ])
    print("snippets 編譯通過", flush=True)


def test_behavior() -> None:
    print("\n=== 執行官方排程器行為測試（TemplateBehavior.java） ===", flush=True)
    javac = tool("javac")
    java = tool("java")
    template_files = [
        str(p) for p in sorted(TEMPLATES.rglob("*.java"))
        if p.name not in {"RevMotor.java", "CtreMotor.java", "Robot.java", "DriverTeleop.java", "DriveAndShootAuto.java"}
    ]
    with tempfile.TemporaryDirectory() as tmp:
        run([
            javac,
            "-encoding", "UTF-8",
            "-cp", str(API_JAR),
            "-d", tmp,
            *template_files,
            str(HERE / "behavior" / "org" / "wpilib" / "command3" / "TemplateBehavior.java"),
        ])
        cp = os.pathsep.join([tmp, str(API_JAR)])
        run([
            java,
            "--add-opens", "java.base/jdk.internal.vm=ALL-UNNAMED",
            "--add-opens", "java.base/java.lang=ALL-UNNAMED",
            "-cp", cp,
            "org.wpilib.command3.TemplateBehavior",
        ])


def test_templates_check() -> None:
    print("\n=== 用檢查器自檢範本程式 ===", flush=True)
    java = tool("java")
    with tempfile.TemporaryDirectory() as tmp:
        src = pathlib.Path(tmp) / "src" / "main" / "java"
        shutil.copytree(TEMPLATES, src)
        run([java, "-jar", str(JAR), "--root", tmp])


def test_cases() -> None:
    print("\n=== 執行錯誤／正確題庫（cases.py） ===", flush=True)
    run([sys.executable, str(HERE / "cases.py")])


def main() -> None:
    ap = argparse.ArgumentParser(description="建置與驗證 FRC Commands v3 工具包")
    ap.add_argument("--plugin", type=pathlib.Path, help="官方 javacPlugin 編譯後的目錄（省略則沿用現有 JAR 內的副本）")
    ap.add_argument("--all", action="store_true", help="重打包、同步規範書與 AI 規則檔，並執行全部測試")
    ap.add_argument("--test", action="store_true", help="只執行全部測試（不重打包）")
    ap.add_argument("--docs", action="store_true", help="只重新產生規範書與 AI 規則檔")
    args = ap.parse_args()

    if args.docs:
        sync_docs()
        return
    if not args.test:
        build_jar(args.plugin)
    if args.all:
        sync_docs()
    if args.all or args.test:
        test_snippets()
        test_behavior()
        test_templates_check()
        test_cases()


if __name__ == "__main__":
    main()
