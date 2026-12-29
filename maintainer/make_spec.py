"""由 spec.src.md、ai_rules.src.md、範本和官方 API JAR 產生規範書並同步 AI 規則檔。
用法：python3 make_spec.py <完整版輸出檔> <精簡版輸出檔>（環境變數 REV_JAR 可指定 REVLib）

完整版含全部範本程式，給只能上傳一個檔案的網頁 AI；精簡版的範本改成檔案路徑，給能讀專案檔案的 AI，省下重複內容。
"""
import os
import pathlib
import re
import subprocess
import sys

from jdk import tool

H = pathlib.Path(__file__).parent
PROJECT = H.parent / "project"
T = PROJECT / ".frc-v3/templates/first/robot"
JAVA = tool("java")


def api(cls, keep=None, drop=None, lib=None):
    cmd = [JAVA, "-jar", str(PROJECT / ".frc-v3/v3check.jar")] + (["--lib", lib] if lib else []) + ["api", cls]
    out = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8").stdout.strip().splitlines()
    assert out and out[0].startswith("import"), (cls, out)
    name = lambda l: re.sub(r"\(.*", "", l).split()[-1]
    body = [l for l in out[1:] if (not keep or name(l) in keep or l.strip().startswith("new ")) and not (drop and name(l) in drop)]
    return "\n".join([out[0]] + body)


def find_rev_jar():
    if os.environ.get("REV_JAR"):
        return os.environ["REV_JAR"]
    gradle_home = pathlib.Path(os.environ.get("GRADLE_USER_HOME", str(pathlib.Path.home() / ".gradle")))
    rev_dir = gradle_home / "caches/modules-2/files-2.1/com.revrobotics.frc/REVLib-java/2027.0.0-alpha-7"
    if rev_dir.is_dir():
        for p in rev_dir.rglob("REVLib-java-2027.0.0-alpha-7.jar"):
            return str(p)
    return None


def cached_rev_section():
    spec = PROJECT / ".frc-v3/SPEC.md"
    if not spec.is_file():
        return ""
    text = spec.read_text(encoding="utf-8")
    m = re.search(r"(### REVLib：[\s\S]*?)(?=\n單位：)", text)
    return "\n" + m.group(1).strip() + "\n" if m else ""


def sync_ai_rules():
    src = H / "ai_rules.src.md"
    if not src.is_file():
        return
    body = src.read_text(encoding="utf-8").strip() + "\n"
    cursor_header = "---\ndescription: FRC Commands v3 規則（WPILib 2027 Alpha 7）\nalwaysApply: true\n---\n\n"
    targets = [
        (PROJECT / "AGENTS.md", body),
        (PROJECT / "CLAUDE.md", body),
        (PROJECT / "GEMINI.md", body),
        (PROJECT / ".github/copilot-instructions.md", body),
        (PROJECT / ".cursor/rules/frc-v3.mdc", cursor_header + body),
    ]
    for path, content in targets:
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8")


parts = [
    ("Mechanism（在機構裡直接呼叫）", api("Mechanism")),
    ("Command", api("Command", drop={"onCancel", "conflictsWith", "isLowerPriorityThan", "requires", "run"})),
    ("命令建造過程（最後一定要 named）", api("NeedsNameBuilderStage") + "\n" + api("NeedsExecutionBuilderStage")),
    ("Coroutine", api("Coroutine", drop={"requestCancellation"})),
    ("Trigger", api("Trigger")),
    ("CommandGamepad（port 從 0 開始；另有省略的 EventLoop 版本）", api("CommandGamepad", drop={f"misc{i}" for i in range(1, 7)})),
    ("CommandGenericHID（用 gamepad.getHID() 取得）", api("CommandGenericHID", keep={"isConnected", "setRumble", "getRawAxis"})),
    ("RobotModeTriggers", api("RobotModeTriggers")),
    ("Scheduler", api("Scheduler", keep={"getDefault", "run", "schedule", "cancel", "cancelAll", "isRunning", "getRunningCommandsFor"})),
    ("OpMode 生命週期", api("OpMode", drop={"getCallbacks"})),
    ("RobotState／MatchState", api("RobotState", keep={"isEnabled", "isDisabled", "isAutonomous", "isTeleop"}) + "\n" + api("MatchState", keep={"getAlliance", "getMatchTime"})),
]

rev_jar = find_rev_jar()
extra_rev = ""
if rev_jar:
    parts.append(("REVLib：SparkMax", api("SparkMax", keep={"setThrottle", "getThrottle", "setVoltage", "stopMotor", "configure", "getEncoder", "getClosedLoopController", "getAbsoluteEncoder", "getOutputCurrent", "getLastError"}, lib=rev_jar)))
    parts.append(("REVLib：RelativeEncoder、Signal", api("RelativeEncoder", lib=rev_jar) + "\n" + api("Signal", keep={"get", "isValid"}, lib=rev_jar)))
else:
    extra_rev = cached_rev_section()
    print("注意：找不到 REVLib 2027.0.0-alpha-7，附錄的 REVLib 段落" + ("沿用上一版的內容，沒有重新產生" if extra_rev else "是空的") + "。用環境變數 REV_JAR 指定 JAR 可重新產生。")

s = (H / "spec.src.md").read_text(encoding="utf-8")
api_text = "\n".join(f"### {t}\n```java\n{b}\n```\n" for t, b in parts) + extra_rev
s = s.replace("{{api}}", api_text + "\n單位：`import static org.wpilib.units.Units.Seconds;` 之後寫 `Seconds.of(1.5)`，取數值寫 `.in(Seconds)`。其他單位同理：`Volts`、`Rotations`、`RotationsPerSecond`、`Degrees`、`Meters`。\n")
full = re.sub(r"\{\{(.+?)\}\}", lambda m: (T / m.group(1)).read_text(encoding="utf-8").strip(), s)
slim = re.sub(r"```java\n\{\{(.+?)\}\}\n```", lambda m: f"完整程式：`.frc-v3/templates/first/robot/{m.group(1)}`（要用到時再讀）", s)
assert "{{" not in slim

sync_ai_rules()
for out, text in zip(sys.argv[1:], (full, slim)):
    pathlib.Path(out).write_text(text, encoding="utf-8")
print(f"完整版 {len(full)} 字元、精簡版 {len(slim)} 字元（已同步 5 份 AI 規則檔）")
