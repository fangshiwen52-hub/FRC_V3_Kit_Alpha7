"""環境測試：不同 WPILib 版本、缺函式庫、壞掉的設定檔、特殊資料夾名稱、找不到 JDK 等情況。

重點是「沒檢查到就不能說通過」：結束碼 0 只能出現在真的檢查完的專案。
用法：python maintainer/env_test.py
"""
import json
import os
import pathlib
import shutil
import subprocess
import sys
import tempfile

from jdk import tool

HERE = pathlib.Path(__file__).parent
KIT = HERE.parent / "project/.frc-v3"
JAR = KIT / "v3check.jar"
V3 = {"fileName": "CommandsV3.json", "name": "Commands v3", "uuid": "4decdc05-a056-46cf-9561-39449bbb0130",
      "javaDependencies": [{"groupId": "org.wpilib", "artifactId": "commandsv3-java", "version": "wpilib"}]}
V2 = {"fileName": "CommandsV2.json", "name": "Commands v2", "uuid": "111e20f7-815e-48f8-9dd6-e675ce75b266", "javaDependencies": []}
GOOD = """package frc.robot;
import org.wpilib.command3.*;
import org.wpilib.drivers.motor.PWMSparkMax;
public class Roller implements Mechanism {
  private final PWMSparkMax motor = new PWMSparkMax(1);
  public Roller() { setDefaultCommand(stop()); }
  public Command stop() { return runRepeatedly(() -> motor.setThrottle(0)).withPriority(Command.LOWEST_PRIORITY).named("Roller.Stop"); }
}
"""
TAG = {"2027.0.0-alpha-7": "2027_alpha7", "2027.0.0-alpha-8": "2027_alpha7", "2027.1-1.0-beta": "2027.1-1", "2027.1-1.1-beta": "2027.1-1"}
results = []


class Proj:
    def __init__(self, base, name, version="2027.0.0-alpha-7", kts=False, deps=None, gradle=True):
        self.dir = base / name
        (self.dir / "src/main/java/frc/robot").mkdir(parents=True)
        if gradle:
            line = f'  id("org.wpilib.GradleRIO") version "{version}"' if kts else f'    id "org.wpilib.GradleRIO" version "{version}"'
            (self.dir / ("build.gradle.kts" if kts else "build.gradle")).write_text("plugins {\n    // id \"x\" version \"2026.1.1\"\n" + line + "\n}\n", encoding="utf-8")
        for d in [V3] if deps is None else deps:
            d = dict(d)
            d.setdefault("wpilibVersion" if "1-1" in TAG.get(version, "") else "wpilibYear", TAG.get(version, "2027_alpha7"))
            (self.dir / "vendordeps").mkdir(exist_ok=True)
            (self.dir / "vendordeps" / d["fileName"]).write_text(json.dumps(d), encoding="utf-8")
        self.java("Roller", GOOD)

    def java(self, name, text, encoding="utf-8"):
        (self.dir / f"src/main/java/frc/robot/{name}.java").write_bytes(text.encode(encoding))
        return self

    def run(self, *args, env=None):
        e = {**os.environ, "LC_ALL": "C.UTF-8", **(env or {})}
        r = subprocess.run([tool("java"), "-jar", str(JAR), "--root", str(self.dir), *args], capture_output=True, text=True, encoding="utf-8", env=e)
        return r.returncode, r.stdout


def expect(name, got, code, *texts, without=()):
    rc, out = got
    ok = rc == code and all(t in out for t in texts) and not any(t in out for t in without)
    results.append(ok)
    print(("通過  " if ok else "失敗  ") + name + ("" if ok else f"（結束碼 {rc}，應為 {code}）\n{out}"))


def main():
    base = pathlib.Path(tempfile.mkdtemp())
    empty = {"GRADLE_USER_HOME": str(base / "none")}
    try:
        for v in TAG:
            expect(f"正常專案 {v}", Proj(base, "ok" + v, v).run(env=empty), 0, "必改 0、請確認 0、提醒 0、沒檢查到 0")
        expect("build.gradle.kts", Proj(base, "kts", kts=True).run(env=empty), 0)
        expect("資料夾名稱有中文和空白", Proj(base, "我的 機器人(1)").run(env=empty), 0)
        w = "class W { static org.wpilib.command3.Command a(Roller r) { return r.run(co -> co.park()).whenExited(() -> {}).named(\"a\"); } }"
        expect("Alpha 7 沒有 whenExited", Proj(base, "we7").java("W", "package frc.robot;\n" + w).run(env=empty), 1, "whenExited")
        expect("Alpha 8 有 whenExited", Proj(base, "we8", "2027.0.0-alpha-8").java("W", "package frc.robot;\n" + w).run(env=empty), 0)
        expect("沒內附的新版：明說只能參考，不說通過", Proj(base, "new", "2027.5.1").java("W", "package frc.robot;\nclass W { Object a = org.wpilib.system.Timer.brandNew(); }").run(env=empty), 2, "工具包沒有這一版", "必改 0")
        cache = base / "gradle/caches/modules-2/files-2.1"
        d = cache / "org.wpilib/commandsv3-java/2027.5.1/abc"
        d.mkdir(parents=True)
        shutil.copy(KIT / "lib/wpilib-2027.1-1.1-beta-api.jar", d / "commandsv3-java-2027.5.1.jar")
        local = {"GRADLE_USER_HOME": str(base / "gradle")}
        expect("沒內附但電腦有裝：改用電腦上的那一版", Proj(base, "new2", "2027.5.1").run(env=local), 0, "使用這台電腦安裝的版本")
        expect("2026 專案", Proj(base, "y26", "2026.2.1").run(env=empty), 1, "這是 WPILib 2026.2.1 專案")
        expect("裝了 Commands v2", Proj(base, "v2", deps=[V3, V2]).run(env=empty), 1, "裝了 Commands v2")
        expect("沒裝 Commands v3", Proj(base, "nov3", deps=[]).run(env=empty), 1, "沒有 Commands v3")
        rev = {"fileName": "REVLib.json", "name": "REVLib", "mavenUrls": ["https://x/", ["nested"]], "javaDependencies": [{"groupId": "com.revrobotics.frc", "artifactId": "REVLib-java", "version": "9.9"}]}
        arm = "package frc.robot;\nimport com.revrobotics.spark.SparkMax;\nclass Arm extends SparkMax { Arm() { super(null, 1, null); setVoltage(3); } @Override public void close() {} int a() { return new Arm().getDeviceId(); } }"
        expect("缺廠商函式庫：不能叫人改程式，也不能說通過", Proj(base, "norev", deps=[V3, rev]).java("Arm", arm).run(env=empty), 2, "找不到廠商函式庫：REVLib", "必改 0")
        expect("專案根本沒裝那個廠商函式庫：必改", Proj(base, "norev2").java("Arm", arm).run(env=empty), 1, "專案沒有安裝 REVLib")
        lib = base / "gradle/caches/modules-2/files-2.1/com.revrobotics.frc/REVLib-java/9.9/abc"
        lib.mkdir(parents=True)
        src = base / "rev/com/revrobotics/spark"
        src.mkdir(parents=True)
        (src / "SparkMax.java").write_text("package com.revrobotics.spark; public class SparkMax { public SparkMax(Object p, int id, Object t) {} public void setVoltage(double v) {} public void close() {} public int getDeviceId() { return 1; } }", encoding="utf-8")
        subprocess.run([tool("javac"), "-d", str(base / "revo"), str(src / "SparkMax.java")], check=True, stderr=subprocess.DEVNULL)
        subprocess.run([tool("jar"), "cf", str(lib / "REVLib-java-9.9.jar"), "-C", str(base / "revo"), "."], check=True, stderr=subprocess.DEVNULL)
        expect("Gradle 快取有廠商函式庫：自動載入", Proj(base, "rev", deps=[V3, rev]).java("Arm", arm).run(env=local), 0, "REVLib 9.9")
        fake = "package frc.robot;\nimport com.revrobotics.spark.SparkMax;\nclass Arm { void a(SparkMax m) { m.setSpeedNow(1); } com.revrobotics.nothing.Foo f; }"
        expect("函式庫有載入，但方法和套件是編的：必改", Proj(base, "rev3", deps=[V3, rev]).java("Arm", fake).run(env=local), 1, "setSpeedNow", "com.revrobotics.nothing")
        p = Proj(base, "badjson")
        (p.dir / "vendordeps/Bad.json").write_text('{"name": "Bad", ', encoding="utf-8")
        expect("vendordeps 檔案壞掉", p.run(env=empty), 1, "不是正確的 JSON")
        wrong = dict(rev, wpilibYear="2026")
        expect("廠商函式庫版本不對", Proj(base, "year", deps=[V3, wrong]).run(env=local), 1, "是給 WPILib「2026」用的")
        expect("沒有 build.gradle：不說通過", Proj(base, "nogradle", gradle=False).run(env=empty), 2, "找不到 build.gradle")
        p = Proj(base, "kotlin")
        (p.dir / "src/main/java/frc/robot/B.kt").write_text("class B", encoding="utf-8")
        expect("有 Kotlin 檔：明說沒檢查", p.run(env=empty), 2, "看不懂")
        expect("語法錯誤：明說其他還沒檢查", Proj(base, "syntax").java("Bad", "package frc.robot;\nclass Bad { void a( { } }").run(env=empty), 1, "都還沒檢查")
        expect("AutoLog 產生的類別還沒有", Proj(base, "auto").java("L", "package frc.robot;\nclass L { ArmInputsAutoLogged a; }").run(env=empty), 2, "註解處理器")
        p = Proj(base, "auto2").java("L", "package frc.robot;\nclass L { ArmInputsAutoLogged a; }")
        g = p.dir / "build/generated/sources/annotationProcessor/java/main/frc/robot"
        g.mkdir(parents=True)
        (g / "ArmInputsAutoLogged.java").write_text("package frc.robot; public class ArmInputsAutoLogged {}", encoding="utf-8")
        expect("AutoLog 產生的類別已經有了", p.run(env=empty), 0)
        expect("Big5 編碼的檔案：說明怎麼轉 UTF-8", Proj(base, "big5").java("C", "package frc.robot;\n// 手臂\nclass C {}", "big5").run(env=empty), 1, "不是 UTF-8 編碼")
        expect("Windows 換行", Proj(base, "crlf").java("C", GOOD.replace("Roller", "C").replace("(1)", "(2)").replace("\n", "\r\n")).run(env=empty), 0)
        two = Proj(base, "only").java("D", "package frc.robot;\nclass D { int a() { } }")
        expect("--only 看別的檔案：提醒還有其他必改", two.run("--only", "Roller", env=empty), 2, "其他檔案還有 1 個必改")
        expect("--only 對不到檔案", two.run("--only", "Nope", env=empty), 3, "沒有對到")
        expect("打錯選項", two.run("--rooot", "x", env=empty), 3, "沒有 --rooot")
        api = two.run("api", "Command", "PRIORITY", env=empty)
        expect("api 查得到公開欄位", api, 0, "LOWEST_PRIORITY")
        expect("api 查不到時不回報成功", two.run("api", "SuperMotor", env=empty), 1, "沒有叫做 SuperMotor")
        loop = "package frc.robot;\nclass E { %sorg.wpilib.command3.Command a(Roller r) { return org.wpilib.command3.Command.noRequirements(co -> { co.fork(r.stop());\n co.await(r.idleFor(null)); // v3ok:%s\n }).named(\"e\"); } }"
        expect("豁免要寫理由", Proj(base, "ok1").java("E", loop % ("", "[搶機構]")).run(env=empty), 0, "豁免無效")
        expect("豁免會列在報告裡", Proj(base, "ok2").java("E", loop % ("", "[搶機構] 測試刻意取代")).run(env=empty), 0, "已豁免 1", "測試刻意取代")
        if os.name != "nt":
            sh = KIT / "check.sh"
            r = subprocess.run(["/bin/sh", str(sh), "--root", str(base / "kts")], capture_output=True, text=True, encoding="utf-8", env={**os.environ, "GRADLE_USER_HOME": str(base / "none"), "JAVA_HOME": "/nope", "LANG": "C", "LC_ALL": ""})
            expect("check.sh：JAVA_HOME 設錯也找得到 JDK", (r.returncode, r.stdout), 0)
            fakebin = base / "bin"
            fakebin.mkdir()
            for t in ("sh", "dirname", "grep", "cygpath"):
                if shutil.which(t):
                    os.symlink(shutil.which(t), fakebin / t)
            text = sh.read_text(encoding="utf-8").replace("/usr/lib/jvm/*25*", "/nope/*").replace("/Library/Java", "/nope").replace("/opt/homebrew", "/nope").replace("/usr/local/opt", "/nope")
            (base / "check.sh").write_text(text, encoding="utf-8")
            r = subprocess.run(["/bin/sh", str(base / "check.sh")], capture_output=True, text=True, encoding="utf-8", env={"PATH": str(fakebin), "HOME": str(base)})
            expect("check.sh：完全沒有 Java", (r.returncode, r.stdout), 3, "沒有檢查")
            old = [p for p in pathlib.Path("/usr/lib/jvm").glob("*/bin/java") if "25" not in str(p)]
            if old:
                r = subprocess.run([str(old[0]), "-jar", str(JAR)], capture_output=True, text=True, encoding="utf-8")
                expect("用舊版 Java 執行：說明原因", (r.returncode, r.stdout), 3, "需要 JDK 25")
        print(f"\n環境測試 {sum(results)}/{len(results)} 通過")
        return all(results)
    finally:
        shutil.rmtree(base, ignore_errors=True)


if __name__ == "__main__":
    sys.exit(not main())
