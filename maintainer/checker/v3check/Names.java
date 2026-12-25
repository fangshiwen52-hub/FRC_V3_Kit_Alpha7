package v3check;

import java.io.IOException;
import java.util.*;
import java.util.jar.JarFile;
import java.util.stream.*;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeMirror;

/**
 * 2026→2027 與 Commands v2→v3 名稱索引與改名對照表。
 *
 * <p>檔案用途：
 * <ul>
 *   <li>啟動時掃描官方 API JAR 與廠商 JAR，建立所有公開類別的套件位置索引（供缺匯入與 {@code check api} 使用）。
 *   <li>維護人工整理的「換了做法／改名」對照表（如 SubsystemBase、CommandGamepad、Swerve、REV/CTRE 2027 變更）。
 *   <li>找不到方法時用編輯距離比對相近的真實方法名稱，避免 AI 憑空猜測。
 * </ul>
 */
final class Names {
  private final Map<String, Set<String>> bySimple = new HashMap<>();

  /** v2 或 2026 的類別 → v3 做法。 */
  private static final Map<String, String> CLASSES = new HashMap<>();

  /** 類別#方法 → 做法。類別寫 * 代表任何類別。 */
  private static final Map<String, String> MEMBERS = new HashMap<>();

  static {
    String mech = "v3 沒有 Subsystem：class X implements Mechanism（import org.wpilib.command3.Mechanism;），不用 super()，也沒有 periodic()";
    for (String s : List.of("SubsystemBase", "Subsystem")) {
      CLASSES.put(s, mech);
    }
    for (String s : List.of("CommandBase", "FunctionalCommand")) {
      CLASSES.put(s, "v3 不繼承 Command 類別，也沒有 initialize／execute／isFinished／end。在機構裡寫方法：return run(coroutine -> { 開始動作; coroutine.waitUntil(...); 停止; }).named(\"名稱\");");
    }
    CLASSES.put("InstantCommand", "機構內：run(coroutine -> 動作).named(\"名稱\")；不占用機構：Command.noRequirements(coroutine -> 動作).named(\"名稱\")");
    CLASSES.put("RunCommand", "在機構裡寫 runRepeatedly(() -> 動作).named(\"名稱\")");
    CLASSES.put("StartEndCommand", "run(coroutine -> { 開始; coroutine.park(); }).whenCanceled(() -> 結束).named(\"名稱\")");
    CLASSES.put("SequentialCommandGroup", "協程裡依序寫 coroutine.await(a); coroutine.await(b);，或 Command.sequence(a, b).named(\"名稱\")");
    CLASSES.put("ParallelCommandGroup", "coroutine.awaitAll(a, b);，或 Command.parallel(a, b).named(\"名稱\")");
    CLASSES.put("ParallelRaceGroup", "coroutine.awaitAny(a, b);，或 Command.race(a, b).named(\"名稱\")");
    CLASSES.put("ParallelDeadlineGroup", "coroutine.fork(背景動作); coroutine.await(主要動作);，主要動作結束時背景會自動取消");
    CLASSES.put("WaitCommand", "coroutine.wait(Seconds.of(秒數));");
    CLASSES.put("WaitUntilCommand", "coroutine.waitUntil(() -> 條件, Seconds.of(逾時秒數));");
    CLASSES.put("ConditionalCommand", "協程裡直接寫 if / else，再 await 對應的命令");
    CLASSES.put("SelectCommand", "協程裡直接寫 switch，再 await 對應的命令");
    CLASSES.put("RepeatCommand", "協程裡寫 while (true) { coroutine.await(命令); coroutine.yield(); }");
    CLASSES.put("Commands", "v3 沒有 Commands 工具類別：Command.sequence／parallel／race／noRequirements／waitFor 都在 org.wpilib.command3.Command，最後都要 .named(...)");
    CLASSES.put("CommandScheduler", "Scheduler.getDefault()（import org.wpilib.command3.Scheduler;）");
    CLASSES.put("ProxyCommand", "v3 不需要 Proxy，直接 coroutine.await(命令) 或 fork(命令)");
    CLASSES.put("SendableChooser", "2027 改用 org.wpilib.tunable.Selectable，並以 Tunables.publish(\"名稱\", 物件) 顯示；自動模式選擇改用 @Autonomous OpMode");
    CLASSES.put("SmartDashboard", "2027 改用 Telemetry.log(\"名稱\", 數值);（import org.wpilib.telemetry.Telemetry;）");
    CLASSES.put("Shuffleboard", "2027 已移除，改用 org.wpilib.telemetry.Telemetry");
    CLASSES.put("Sendable", "2027 改用 org.wpilib.telemetry.TelemetryLoggable");
    CLASSES.put("SwerveModuleState", "2027 改名為 SwerveModuleVelocity（import org.wpilib.math.kinematics.SwerveModuleVelocity;）");
    CLASSES.put("ChassisSpeeds", "2027 改名為 ChassisVelocities（import org.wpilib.math.kinematics.ChassisVelocities;）");

    String[][] renamed = {
      {"CommandGamepad", "getRightTriggerAxis", "getRightTrigger"}, {"CommandGamepad", "getLeftTriggerAxis", "getLeftTrigger"},
      {"CommandGamepad", "povUp", "dpadUp"}, {"CommandGamepad", "povDown", "dpadDown"},
      {"CommandGamepad", "povLeft", "dpadLeft"}, {"CommandGamepad", "povRight", "dpadRight"},
      {"CommandGamepad", "a", "faceDown"}, {"CommandGamepad", "b", "faceRight"},
      {"CommandGamepad", "x", "faceLeft"}, {"CommandGamepad", "y", "faceUp"},
      {"CommandGamepad", "southFace", "faceDown"}, {"CommandGamepad", "eastFace", "faceRight"},
      {"CommandGamepad", "westFace", "faceLeft"}, {"CommandGamepad", "northFace", "faceUp"},
      {"SparkBase", "set", "setThrottle"}, {"SparkBase", "get", "getThrottle"},
      {"SparkMax", "set", "setThrottle"}, {"SparkMax", "get", "getThrottle"},
      {"SparkFlex", "set", "setThrottle"}, {"SparkFlex", "get", "getThrottle"},
      {"PWMSparkMax", "set", "setThrottle"}, {"PWMSparkMax", "get", "getThrottle"},
      {"PWMTalonFX", "set", "setThrottle"}, {"PWMTalonFX", "get", "getThrottle"},
      {"TalonFX", "set", "setThrottle"},
      {"SwerveDriveKinematics", "toSwerveModuleStates", "toSwerveModuleVelocities"},
      {"SwerveDriveKinematics", "desaturateWheelSpeeds", "desaturateWheelVelocities"},
      {"SwerveDriveKinematics", "toChassisSpeeds", "toChassisVelocities"},
      {"*", "withName", "named"}, {"*", "finallyDo", "whenCanceled"}, {"*", "handleInterrupt", "whenCanceled"},
      {"*", "setOperatorPerspectiveForward", "setOperatorForwardDirection"},
    };
    for (var r : renamed) {
      MEMBERS.put(r[0] + "#" + r[1], "改名為 " + r[2] + "()");
    }
    MEMBERS.put("*#finallyDo", "改用 .whenCanceled(...)。注意它只在被取消時執行，自然結束的收尾要寫在命令本體最後一行");
    MEMBERS.put("*#handleInterrupt", "改用 .whenCanceled(...)");
    MEMBERS.put("*#whenExited", "這是 Alpha 8 才有的。Alpha 7 要寫兩處：命令本體最後一行，加上 .whenCanceled(...)");
    MEMBERS.put("*#schedule", "v3 的命令不能自己排程，寫 Scheduler.getDefault().schedule(命令)");
    MEMBERS.put("*#cancel", "寫 Scheduler.getDefault().cancel(命令)");
    MEMBERS.put("*#repeatedly", "協程裡寫 while (true) { coroutine.await(命令); coroutine.yield(); }");
    MEMBERS.put("*#onlyWhile", "改用 .until(() -> !條件)");
    MEMBERS.put("*#onlyIf", "協程裡直接寫 if (條件) { coroutine.await(命令); }");
    MEMBERS.put("*#unless", "協程裡直接寫 if (!條件) { coroutine.await(命令); }");
    MEMBERS.put("*#deadlineWith", "coroutine.fork(背景動作); coroutine.await(主要動作);");
    MEMBERS.put("*#withDeadline", "coroutine.fork(背景動作); coroutine.await(主要動作);");
    MEMBERS.put("*#beforeStarting", "協程裡把要先做的事寫在 await 前面");
    MEMBERS.put("*#ignoringDisable", "v3 沒有這個設定。停用時命令照樣執行，只是馬達沒有輸出");
    MEMBERS.put("*#withInterruptBehavior", "改用 .withPriority(數字)，寫在 .named(...) 之前，數字大的優先");
    MEMBERS.put("*#runOnce", "寫 run(coroutine -> 動作).named(\"名稱\")");
    MEMBERS.put("*#startEnd", CLASSES.get("StartEndCommand"));
    MEMBERS.put("*#runEnd", "runRepeatedly(() -> 動作).whenCanceled(() -> 結束).named(\"名稱\")");
    for (String w : List.of("waitFor", "delay", "sleep", "waitSeconds", "pause")) {
      MEMBERS.put("Coroutine#" + w, "等一段時間用 coroutine.wait(Seconds.of(秒數))；等條件用 coroutine.waitUntil(() -> 條件, Seconds.of(逾時秒數))");
    }
    MEMBERS.put("Coroutine#schedule", "背景執行用 coroutine.fork(命令)，等它完成用 coroutine.await(命令)");
    MEMBERS.put("Coroutine#run", "背景執行用 coroutine.fork(命令)，等它完成用 coroutine.await(命令)");
    MEMBERS.put("Trigger#whenPressed", "v2 舊寫法，改用 onTrue(...)");
    MEMBERS.put("Trigger#whileHeld", "v2 舊寫法，改用 whileTrue(...)");
    MEMBERS.put("Trigger#whenReleased", "v2 舊寫法，改用 onFalse(...)");
    MEMBERS.put("Trigger#whileActiveOnce", "v2 舊寫法，改用 whileTrue(...)");
    MEMBERS.put("Trigger#toggleWhenPressed", "v2 舊寫法，改用 toggleOnTrue(...)");
    MEMBERS.put("Scheduler#getInstance", "寫 Scheduler.getDefault()");
    MEMBERS.put("CommandScheduler#getInstance", "寫 Scheduler.getDefault()");
    MEMBERS.put("TalonFX#set", "Phoenix 6 Alpha 7 改用 setThrottle(比例) 或 setControl(new VoltageOut(伏特))／setControl(new DutyCycleOut(比例))");
    MEMBERS.put("ChassisVelocities#fromFieldRelativeSpeeds", "2027 改用 new ChassisVelocities(vx, vy, omega).toRobotRelative(robotAngle)");
    String revFactor = "REVLib 2027 已移除 conversionFactor。改在讀取 encoder 後自行換算（注意：setpoint、軟限位、PID 增益單位也要一併核對，齒輪比請確認實機規格）";
    MEMBERS.put("EncoderConfig#positionConversionFactor", revFactor);
    MEMBERS.put("EncoderConfig#velocityConversionFactor", revFactor);
    MEMBERS.put("AbsoluteEncoderConfig#positionConversionFactor", revFactor);
    MEMBERS.put("AbsoluteEncoderConfig#velocityConversionFactor", revFactor);
    MEMBERS.put("XboxController#RumbleType", "2027 改用 GenericHID.RumbleType（常數為 LEFT_RUMBLE／RIGHT_RUMBLE，import org.wpilib.driverstation.GenericHID;）");
    MEMBERS.put("RumbleType#kLeftRumble", "2027 改名為 GenericHID.RumbleType.LEFT_RUMBLE");
    MEMBERS.put("RumbleType#kRightRumble", "2027 改名為 GenericHID.RumbleType.RIGHT_RUMBLE");
    MEMBERS.put("RumbleType#kBothRumble", "2027 沒有 kBothRumble，請分別設定 LEFT_RUMBLE 與 RIGHT_RUMBLE");
    MEMBERS.put("DriverStation#getAlliance", "改用 MatchState.getAlliance()（import org.wpilib.driverstation.MatchState;）");
    MEMBERS.put("DriverStation#isEnabled", "改用 RobotState.isEnabled()（import org.wpilib.driverstation.RobotState;）");
    MEMBERS.put("DriverStation#isDisabled", "改用 RobotState.isDisabled()（import org.wpilib.driverstation.RobotState;）");
    MEMBERS.put("DriverStation#isAutonomous", "改用 RobotState.isAutonomous()（import org.wpilib.driverstation.RobotState;）");
    MEMBERS.put("DriverStation#isTeleop", "改用 RobotState.isTeleop()（import org.wpilib.driverstation.RobotState;）");
    MEMBERS.put("DriverStation#getMatchTime", "改用 MatchState.getMatchTime()（import org.wpilib.driverstation.MatchState;）");
  }

  static final Map<String, String> BARE = Map.of(
      "addRequirements", "v3 不用這個。命令寫在機構的 run(...) 裡就會自動占用該機構；跨機構用 Command.requiring(a, b).executing(...)",
      "runOnce", "v3 沒有 runOnce，寫 run(coroutine -> 動作).named(\"名稱\")",
      "startEnd", CLASSES.get("StartEndCommand"),
      "runEnd", MEMBERS.get("*#runEnd"),
      "defer", "v3 不需要 defer，在協程裡計算完再 await 命令");

  static Names load(V3Check.Project project) throws IOException {
    var n = new Names();
    var jars = new ArrayList<java.nio.file.Path>();
    jars.add(project.apiJar);
    jars.addAll(project.vendorJars);
    for (var jar : jars) {
      try (var jf = new JarFile(jar.toFile())) {
        jf.stream().map(e -> e.getName()).filter(e -> e.endsWith(".class") && !e.matches(".*\\$\\d.*")).forEach(e -> {
          String fq = e.substring(0, e.length() - 6).replace('/', '.').replace('$', '.');
          if (fq.startsWith("org.wpilib")
              || fq.startsWith("com.")
              || fq.startsWith("org.photonvision")
              || fq.startsWith("org.littletonrobotics")
              || fq.startsWith("choreo.")
              || fq.startsWith("swervelib.")) {
            if (!fq.contains(".internal.") && !fq.contains(".proto.") && !fq.contains(".jni.") && !fq.contains(".struct.")) {
              n.bySimple.computeIfAbsent(fq.substring(fq.lastIndexOf('.') + 1), k -> new LinkedHashSet<>()).add(fq);
            }
          }
        });
      }
    }
    return n;
  }

  List<String> locations(String simple) {
    var all = bySimple.getOrDefault(simple, Set.of()).stream().sorted(Comparator.comparingInt(String::length)).toList();
    var top = all.stream().filter(f -> f.split("\\.(?=[A-Z])").length == 2).toList();
    return (top.isEmpty() ? all : top).stream().limit(3).toList();
  }

  List<String> allTypes(String simple) {
    return List.copyOf(bySimple.getOrDefault(simple, Set.of()));
  }

  Set<String> simpleNames() {
    return bySimple.keySet();
  }

  String v2Class(String simple) {
    return CLASSES.get(simple);
  }

  String bareMethod(String name) {
    return BARE.get(name);
  }

  String renamedMember(TypeElement owner, String name, List<String> members) {
    String hit = lookupHierarchy(owner, name);
    if (hit == null) {
      hit = MEMBERS.get("*#" + name);
    }
    if (hit != null && hit.startsWith("改名為 ")) {
      String to = hit.substring(4, hit.length() - 2);
      var real = members.stream().filter(m -> m.matches(".*\\b" + to + "\\(.*")).findFirst();
      if (real.isPresent()) {
        return hit + "，宣告：" + real.get();
      }
      return owner.getSimpleName().toString().matches("Command(Gamepad|XboxController)") ? null : hit;
    }
    return hit;
  }

  private static String lookupHierarchy(TypeElement type, String name) {
    var seen = new HashSet<String>();
    var queue = new ArrayDeque<TypeElement>();
    queue.add(type);
    while (!queue.isEmpty()) {
      TypeElement cur = queue.poll();
      if (!seen.add(cur.getQualifiedName().toString())) {
        continue;
      }
      String hit = MEMBERS.get(cur.getSimpleName() + "#" + name);
      if (hit != null) {
        return hit;
      }
      TypeMirror sup = cur.getSuperclass();
      if (sup instanceof DeclaredType dt && dt.asElement() instanceof TypeElement te) {
        queue.add(te);
      }
      for (TypeMirror iface : cur.getInterfaces()) {
        if (iface instanceof DeclaredType dt && dt.asElement() instanceof TypeElement te) {
          queue.add(te);
        }
      }
    }
    return null;
  }

  String similar(String name, Collection<String> signatures) {
    var ranked = signatures.stream()
        .map(s -> Map.entry(s, score(name, bare(s))))
        .filter(e -> e.getValue() > 0.5)
        .sorted((a, b) -> Double.compare(b.getValue(), a.getValue()))
        .map(Map.Entry::getKey).limit(4).toList();
    return ranked.isEmpty() ? null : "真正有的相近名稱：" + String.join("；", ranked);
  }

  static String bare(String signature) {
    int p = signature.indexOf('(');
    String s = p < 0 ? signature : signature.substring(0, p);
    return s.substring(s.lastIndexOf(' ') + 1);
  }

  static double score(String a, String b) {
    a = a.toLowerCase();
    b = b.toLowerCase();
    if (a.equals(b)) {
      return 1;
    }
    int[] prev = new int[b.length() + 1];
    for (int j = 0; j <= b.length(); j++) {
      prev[j] = j;
    }
    for (int i = 1; i <= a.length(); i++) {
      int[] cur = new int[b.length() + 1];
      cur[0] = i;
      for (int j = 1; j <= b.length(); j++) {
        cur[j] = Math.min(Math.min(cur[j - 1], prev[j]) + 1, prev[j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1));
      }
      prev = cur;
    }
    double s = 1 - prev[b.length()] / (double) Math.max(a.length(), b.length());
    return b.length() > 3 && (a.contains(b) || b.contains(a)) ? Math.max(s, 0.75) : s;
  }
}
