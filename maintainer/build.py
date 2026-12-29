"""跨平台建置與完整驗證腳本（Windows / macOS / Linux，需要 JDK 25 與 Python 3）。

用法：
  python maintainer/build.py                      # 重打包 v3check.jar
  python maintainer/build.py --all                # 重打包 + 同步規則與規範書 + 跑全部測試
  python maintainer/build.py --test               # 只跑全部測試（固定題庫、對照表、行為測試、環境測試、三種隨機測試）
"""
import argparse
import os
import pathlib
import shutil
import subprocess
import sys
import tempfile
import time

from jdk import tool

HERE = pathlib.Path(__file__).parent
ROOT = HERE.parent
PROJECT = ROOT / "project"
JAR = PROJECT / ".frc-v3" / "v3check.jar"
API_JARS = sorted((PROJECT / ".frc-v3" / "lib").glob("wpilib-*-api.jar"))
API_JAR = PROJECT / ".frc-v3" / "lib" / "wpilib-2027.0.0-alpha-7-api.jar"
TEMPLATES = PROJECT / ".frc-v3" / "templates"
WARNINGS: list[str] = []
VERSION = (PROJECT / ".frc-v3" / "VERSION").read_text(encoding="utf-8").strip()


def run(cmd: list[str], cwd: pathlib.Path | None = None) -> None:
    print(">", " ".join(cmd), flush=True)
    r = subprocess.run(cmd, cwd=cwd)
    if r.returncode != 0:
        sys.exit(r.returncode)


def build_jar() -> None:
    javac = tool("javac")
    jar = tool("jar")
    with tempfile.TemporaryDirectory() as tmp:
        out = pathlib.Path(tmp) / "classes"
        out.mkdir()
        checker = HERE / "checker" / "v3check"
        run([
            javac,
            "--add-exports", "jdk.compiler/com.sun.tools.javac.tree=ALL-UNNAMED",
            "-encoding", "UTF-8",
            "-d", str(out),
            *[str(p) for p in sorted(checker.glob("*.java")) if p.name != "Launch.java"],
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
            f"Main-Class: v3check.Launch\nImplementation-Version: {VERSION}\n"
            "Add-Exports: jdk.compiler/com.sun.tools.javac.tree\n",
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
    javac = tool("javac")
    java = tool("java")
    template_files = [
        str(p) for p in sorted(TEMPLATES.rglob("*.java"))
        if p.name not in {"RevMotor.java", "CtreMotor.java", "Robot.java", "DriverTeleop.java", "DriveAndShootAuto.java"}
    ]
    for api in API_JARS:
        print(f"\n=== 用官方排程器執行範本行為測試：{api.name} ===", flush=True)
        shim = "alpha7" if "alpha-7" in api.name else "newer"
        with tempfile.TemporaryDirectory() as tmp:
            run([
                javac,
                "-encoding", "UTF-8",
                "-cp", str(api),
                "-d", tmp,
                *template_files,
                str(HERE / "behavior" / shim / "org" / "wpilib" / "command3" / "FakeRobot.java"),
                str(HERE / "behavior" / "org" / "wpilib" / "command3" / "TemplateBehavior.java"),
            ])
            run([
                java,
                "--add-opens", "java.base/jdk.internal.vm=ALL-UNNAMED",
                "--add-opens", "java.base/java.lang=ALL-UNNAMED",
                "-cp", os.pathsep.join([tmp, str(api)]),
                "org.wpilib.command3.TemplateBehavior",
            ])


def test_templates_check(vendor: pathlib.Path | None) -> None:
    """把範本放進正常專案檢查。範本不能有任何必改、請確認、提醒；缺廠商函式庫時要大聲說出來。"""
    import env_test

    print("\n=== 用檢查器自檢範本程式 ===", flush=True)
    deps = [
        {"fileName": "REVLib.json", "name": "REVLib", "javaDependencies": [{"groupId": "com.revrobotics.frc", "artifactId": "REVLib-java", "version": "2027.0.0-alpha-7"}]},
        {"fileName": "Phoenix6.json", "name": "CTRE-Phoenix (v6)", "javaDependencies": [{"groupId": "com.ctre.phoenix6", "artifactId": "wpiapi-java", "version": "26.70.0-alpha-2"}]},
    ]
    with tempfile.TemporaryDirectory() as tmp:
        p = env_test.Proj(pathlib.Path(tmp), "templates", deps=[env_test.V3, *deps])
        shutil.rmtree(p.dir / "src")
        shutil.copytree(TEMPLATES, p.dir / "src" / "main" / "java")
        code, out = p.run(*(["--lib", str(vendor)] if vendor else []))
    print(out)
    if "必改 0、請確認 0、提醒 0、" not in out or code not in (0, 2):
        sys.exit("範本自檢沒通過")
    if code == 2:
        WARNINGS.append("範本裡的廠商馬達沒有完整檢查（缺 REVLib 或 Phoenix 6）。用 --vendor 放 JAR 的資料夾 再跑一次")


def test_script(name: str, *args: str) -> None:
    print(f"\n=== {name} {' '.join(args)} ===", flush=True)
    run([sys.executable, str(HERE / name), *args])


def main() -> None:
    ap = argparse.ArgumentParser(description="建置與驗證 FRC Commands v3 工具包")
    ap.add_argument("--vendor", type=pathlib.Path, help="放 REVLib／Phoenix 6 JAR 的資料夾，用來檢查廠商馬達範本")
    ap.add_argument("--seed", type=int, help="隨機測試的種子（省略就用目前時間，每次題目不同）")
    ap.add_argument("--all", action="store_true", help="重打包、同步規範書與 AI 規則檔，並執行全部測試")
    ap.add_argument("--test", action="store_true", help="只執行全部測試（不重打包）")
    ap.add_argument("--docs", action="store_true", help="只重新產生規範書與 AI 規則檔")
    args = ap.parse_args()

    if args.docs:
        sync_docs()
        return
    if not args.test:
        build_jar()
    if args.all:
        sync_docs()
    if args.all or args.test:
        seed = str(args.seed if args.seed is not None else int(time.time()))
        test_snippets()
        test_behavior()
        test_templates_check(args.vendor)
        test_script("cases.py")
        test_script("env_test.py")
        test_script("exam.py", "--seed", seed)
        test_script("fuzz.py", "--seed", seed, "--count", "300")
        test_script("mutate.py", "--seed", seed, "--count", "200")
        print("\n全部測試通過（隨機種子 " + seed + "）")
        for w in WARNINGS:
            print("⚠️ 還有沒檢查到的：" + w)


if __name__ == "__main__":
    main()
