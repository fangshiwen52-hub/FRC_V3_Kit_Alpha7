package v3check;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.jar.JarFile;
import java.util.regex.*;
import java.util.stream.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.tools.*;

/**
 * FRC Commands v3 靜態檢查器主引擎。
 *
 * <p>檔案用途：
 * <ol>
 *   <li>讀取專案的 {@code build.gradle}（或 {@code .kts}）與 {@code vendordeps/*.json}，自動載入廠商 JAR。
 *   <li>透過 JDK 25 {@link JavaCompiler} 掛載官方 {@code WPILibJavacPlugin} 進行真實編譯與型別分析。
 *   <li>把英文編譯錯誤與改名問題翻譯成繁體中文的「問題＋改法」建議。
 *   <li>以語法樹（AST）檢查編譯會過但實機會出事的 v3 陷阱（迴圈讓出、await 永不結束、搶機構、收尾、OpMode 綁定等）。
 * </ol>
 *
 * <p>結束碼：0＝完整檢查且沒有必改；1＝有必改；2＝沒有必改，但有東西沒檢查到；3＝環境或參數問題。
 *
 * <p>打包方式：在工具包根目錄執行 {@code python maintainer/build.py --all}。
 */
public final class V3Check {
  enum Level {
    MUST("❌ 必改"),
    ASK("⚠️ 請確認"),
    TIP("💡 提醒"),
    SKIP("⬜ 沒檢查到");
    final String label;

    Level(String label) {
      this.label = label;
    }
  }

  record Finding(Level level, String rule, Path file, long line, String problem, String fix) {}

  static final String CMD = "org.wpilib.command3.Command";
  static final String CORO = "org.wpilib.command3.Coroutine";
  static final String MECH = "org.wpilib.command3.Mechanism";
  static final String TRIG = "org.wpilib.command3.Trigger";
  static final Set<String> STRONG = Set.of("yield", "park", "wait");
  static final Set<String> WEAK = Set.of("waitUntil", "await", "awaitAll", "awaitAny");
  static final Set<String> OUTPUT =
      Set.of(
          "setThrottle", "setVoltage", "setControl", "setVelocity", "setSetpoint", "setPosition",
          "setSpeed", "tankDrive", "arcadeDrive", "setReference");
  static final Set<String> BINDERS =
      Set.of(
          "onTrue", "onFalse", "whileTrue", "whileFalse", "retryWhileTrue", "retryWhileFalse",
          "toggleOnTrue", "toggleOnFalse");
  static final Set<String> AXES =
      Set.of(
          "getLeftX", "getLeftY", "getRightX", "getRightY", "getLeftTrigger", "getRightTrigger",
          "getRawAxis");

  static final PrintStream OUT = new PrintStream(new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8);

  static final String USAGE =
      """
      用法：check [選項]                    檢查整個專案
            check api 類別名稱 [關鍵字]     查詢真正有的方法與欄位
            check install 專案資料夾        把工具包裝進（或更新到）機器人專案

      選項：
        --root 資料夾      專案根目錄（預設自動往上找 build.gradle）
        --only 檔名        只列出檔名包含這段文字的檔案，可重複（移植舊專案時用）
        --lib JAR或資料夾  額外的函式庫
        --wpilib 版本      指定 WPILib 版本（預設讀 build.gradle）
        --many 資料夾      底下每個子資料夾各當一個專案檢查（維護測試用）

      結束碼：0 完整通過；1 有必改；2 沒有必改但有東西沒檢查到；3 環境或參數問題
      """;

  public static void main(String[] args) throws Exception {
    if (Runtime.version().feature() < 25 || ToolProvider.getSystemJavaCompiler() == null) {
      OUT.println("需要 JDK 25（要含編譯器）。目前是 Java " + Runtime.version()
              + "。\nWindows 請用 check.bat，它會自動找 WPILib 內建的 JDK 25。");
      System.exit(3);
    }
    Path root = null;
    Path many = null;
    String wpilib = null;
    List<Path> libs = new ArrayList<>();
    List<String> rest = new ArrayList<>();
    List<String> only = new ArrayList<>();
    for (int i = 0; i < args.length; i++) {
      String a = args[i];
      if (a.equals("-h") || a.equals("--help")) {
        OUT.print(USAGE);
        System.exit(0);
      }
      if (!a.startsWith("--")) {
        rest.add(a);
        continue;
      }
      if (!Set.of("--root", "--only", "--lib", "--wpilib", "--many").contains(a) || i + 1 >= args.length) {
        OUT.println(i + 1 >= args.length ? a + " 後面少了內容" : "沒有 " + a + " 這個選項");
        OUT.print(USAGE);
        System.exit(3);
      }
      String v = args[++i];
      switch (a) {
        case "--root" -> root = Path.of(v);
        case "--only" -> only.add(v.replace('\\', '/'));
        case "--lib" -> libs.add(Path.of(v));
        case "--wpilib" -> wpilib = v;
        default -> many = Path.of(v);
      }
    }
    if (!rest.isEmpty() && !Set.of("api", "install").contains(rest.get(0))) {
      OUT.println("看不懂：" + String.join(" ", rest));
      OUT.print(USAGE);
      System.exit(3);
    }
    Path home =
        Path.of(V3Check.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getParent();
    if (!rest.isEmpty() && rest.get(0).equals("install")) {
      System.exit(Install.run(home, rest.subList(1, rest.size())));
    }
    if (many != null) {
      List<Path> dirs;
      try (var s = Files.list(many)) {
        dirs = s.filter(Files::isDirectory).sorted().toList();
      }
      for (Path d : dirs) {
        OUT.println("=== " + d.getFileName());
        int code = safely(d.toAbsolutePath().normalize(), home, libs, wpilib, only);
        OUT.println("=== 結束碼 " + code);
      }
      System.exit(0);
    }
    if (root == null) {
      root = findRoot(Path.of("").toAbsolutePath(), home);
    }
    if (!Files.isDirectory(root)) {
      OUT.println("找不到資料夾 " + root);
      System.exit(3);
    }
    if (!rest.isEmpty()) {
      System.exit(new ApiLookup(new Project(root.toAbsolutePath().normalize(), home, libs, wpilib)).run(rest.subList(1, rest.size())));
    }
    System.exit(safely(root.toAbsolutePath().normalize(), home, libs, wpilib, only));
  }

  /** 檢查器自己出錯時也要講清楚，不能讓人以為通過。 */
  static int safely(Path root, Path home, List<Path> libs, String wpilib, List<String> only) {
    try {
      var c = new V3Check(new Project(root, home, libs, wpilib));
      c.only.addAll(only);
      return c.run();
    } catch (Exception | StackOverflowError | AssertionError e) {
      OUT.println("檢查器自己出錯，這次沒有檢查完，不能當作通過：" + e);
      for (var t : Arrays.stream(e.getStackTrace()).limit(6).toList()) {
        OUT.println("    " + t);
      }
      return 3;
    }
  }

  static String kitVersion(Path home) {
    try {
      return Files.readString(home.resolve("VERSION")).strip();
    } catch (IOException e) {
      return "版本不明";
    }
  }

  static Path findRoot(Path cwd, Path home) {
    for (Path p = cwd; p != null; p = p.getParent()) {
      if (Files.exists(p.resolve("build.gradle")) || Files.exists(p.resolve("build.gradle.kts")) || Files.isDirectory(p.resolve("src/main/java"))) {
        return p;
      }
    }
    return home.getFileName() != null && home.getFileName().toString().equals(".frc-v3")
        ? home.getParent()
        : cwd;
  }

  // ------------------------------------------------------------------ 主流程

  final Project project;
  final List<Finding> findings = new ArrayList<>();
  final Map<CompilationUnitTree, String> text = new HashMap<>();
  /** 找不到的廠商函式庫。 */
  final Set<String> thirdPartyMissing = new TreeSet<>();
  /** 在匯入那一行已經回報過的名稱。 */
  final Set<String> missingSimpleNames = new HashSet<>();
  /** 來自找不到的廠商函式庫的名稱。 */
  final Set<String> vendorSimpleNames = new HashSet<>();
  /** 用萬用字元匯入了找不到的廠商套件，名稱來源無法判斷的檔案。 */
  final Set<Path> wildcardFiles = new HashSet<>();
  /** 因為缺函式庫而無法判斷的地方：「檔案:行」→ 說明。 */
  final Map<String, String> skipped = new LinkedHashMap<>();
  /** 用 v3ok 豁免的項目。 */
  final List<String> waived = new ArrayList<>();
  final List<String> only = new ArrayList<>();
  final Set<String> tainted = new HashSet<>();
  final Set<String> untainted = new HashSet<>();
  JavacTask task;
  Trees trees;
  Names names;
  List<CompilationUnitTree> units = new ArrayList<>();

  V3Check(Project project) {
    this.project = project;
  }

  Throwable crash;

  int run() throws Exception {
    List<Path> sources = project.sources();
    if (sources.isEmpty()) {
      OUT.println("在 " + project.root + " 找不到 Java 檔。請在含 build.gradle 的專案資料夾執行。");
      return 3;
    }
    if (!only.isEmpty() && sources.stream().noneMatch(this::shownFile)) {
      OUT.println("--only 沒有對到任何檔案：" + String.join("、", only));
      return 3;
    }
    names = Names.load(project);
    findings.addAll(project.configFindings);

    JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
    var diagnostics = new DiagnosticCollector<JavaFileObject>();
    try (var fm = compiler.getStandardFileManager(diagnostics, Locale.ENGLISH, StandardCharsets.UTF_8)) {
      task =
          (JavacTask)
              compiler.getTask(
                  Writer.nullWriter(), fm, diagnostics,
                  options(),
                  null, fm.getJavaFileObjectsFromPaths(sources));
      task.setLocale(Locale.ENGLISH);
      Plugin plugin = officialPlugin();
      if (plugin == null) {
        project.gaps.put("找不到官方編譯外掛，while 迴圈讓出、命令沒使用等官方檢查沒有執行", "執行 gradlew build 由官方工具檢查");
      } else {
        plugin.init(task);
      }
      trees = Trees.instance(task);
      for (var u : task.parse()) {
        units.add(u);
        text.put(u, u.getSourceFile().getCharContent(true).toString());
      }
      boolean syntaxOk = diagnostics.getDiagnostics().stream().noneMatch(d -> d.getKind() == Diagnostic.Kind.ERROR);
      if (syntaxOk) {
        try {
          task.analyze();
        } catch (RuntimeException | AssertionError e) { // 官方外掛遇到壞掉的程式碼有時會自己當掉
          crash = e;
          project.gaps.put("編譯器或官方外掛處理這份程式時自己當掉（" + e.getClass().getSimpleName() + "），檢查沒有做完", "先修好已列出的問題再執行一次；沒有列出問題時，執行 gradlew compileJava 看錯誤");
        }
      } else {
        project.gaps.put("有語法錯誤，這次只找得到語法問題，名稱、型別和 v3 架構都還沒檢查", "修好語法後再執行一次");
      }

      var compileErrors =
          diagnostics.getDiagnostics().stream().filter(d -> d.getKind() == Diagnostic.Kind.ERROR).toList();
      findV2Imports();
      collectMissing(compileErrors);
      for (var d : compileErrors) {
        repeated = false;
        explain(d);
        if (!repeated) {
          fallback(d); // 編譯器有報錯，就一定要讓人看到
        }
      }
      if (syntaxOk) {
        try {
          new Rules(this).check();
        } catch (RuntimeException | AssertionError e) {
          if (compileErrors.isEmpty()) {
            throw e;
          }
          project.gaps.put("程式還有編譯錯誤，架構檢查中途停下來了，沒有做完", "修好編譯錯誤後再執行一次");
        }
      }
      if (crash != null && compileErrors.isEmpty()) {
        throw new IllegalStateException(crash);
      }
      return report(sources.size());
    }
  }

  /** 這個編譯錯誤有交代了：回報成問題、記到「沒檢查到」，或根源已經在別行回報過。 */
  boolean repeated;

  List<String> options() {
    var o = new ArrayList<>(List.of("-proc:none", "-parameters", "-Xlint:none", "-Xmaxerrs", "5000", "-XDshould-stop.ifError=FLOW", "-implicit:none", "-classpath", project.classpath()));
    if (project.generated() != null) {
      o.addAll(List.of("-sourcepath", project.generated().toString()));
    }
    return o;
  }

  /** 從所用版本的官方 JAR 載入編譯外掛，這樣規則會跟著 WPILib 版本走。 */
  Plugin officialPlugin() throws Exception {
    var urls = new ArrayList<java.net.URL>();
    for (Path p : project.apiJars) {
      urls.add(p.toUri().toURL());
    }
    try {
      var loader = new java.net.URLClassLoader(urls.toArray(java.net.URL[]::new), V3Check.class.getClassLoader());
      return (Plugin) loader.loadClass("org.wpilib.javacplugin.WPILibJavacPlugin").getDeclaredConstructor().newInstance();
    } catch (ReflectiveOperationException | LinkageError e) {
      return null;
    }
  }

  void fallback(Diagnostic<? extends JavaFileObject> d) {
    push(Level.MUST, "編譯", d.getSource() == null ? project.root : pathOf(d.getSource()), d.getLineNumber(),
        "編譯錯誤：" + d.getMessage(Locale.ENGLISH).lines().map(String::strip).collect(Collectors.joining("；")), "依錯誤訊息修正這一行，不要重寫整個檔案");
  }

  static Path pathOf(JavaFileObject f) {
    URI u = f.toUri();
    return u.getScheme().equals("file") ? Path.of(u) : Path.of(f.getName());
  }

  void add(Level level, String rule, CompilationUnitTree cu, Tree at, String problem, String fix) {
    long pos = trees.getSourcePositions().getStartPosition(cu, at);
    long line = pos < 0 ? 1 : cu.getLineMap().getLineNumber(pos);
    Path file = pathOf(cu.getSourceFile());
    if (findings.stream().anyMatch(f -> f.rule.equals(rule) && f.line == line && f.file.equals(file))) {
      return;
    }
    String[] lines = text.get(cu).split("\n", -1);
    int idx = (int) line - 1;
    String here = idx >= 0 && idx < lines.length ? lines[idx] : "";
    String prev = idx >= 1 && idx - 1 < lines.length && lines[idx - 1].strip().startsWith("//") ? lines[idx - 1] : "";
    Matcher w = Pattern.compile("//.*?v3ok:\\s*(?:\\[([^\\]]*)\\])?\\s*(.*)").matcher(here.contains("v3ok:") ? here : prev);
    if (w.find()) {
      String name = w.group(1) == null ? "" : w.group(1).strip(), why = w.group(2).strip();
      boolean ruleOk = name.isEmpty() ? level != Level.MUST : Arrays.asList(name.split("[、,，]\\s*")).contains(rule);
      if (ruleOk && why.length() >= 4 && !UNWAIVABLE.contains(rule)) {
        String item = "[" + rule + "] " + shown(file) + ":" + line + "　理由：" + why;
        if (!waived.contains(item)) {
          waived.add(item);
        }
        return;
      }
      if (level == Level.MUST && !UNWAIVABLE.contains(rule)) {
        fix += "（這一行的豁免無效：必改要寫成 // v3ok:[" + rule + "] 至少四個字的理由，而且要由人決定）";
      } else if (ruleOk) {
        fix += "（這一行的豁免無效：理由太短）";
      }
    }
    findings.add(new Finding(level, rule, file, line, problem, fix));
  }

  /** 這幾類一定會編譯失敗或讓官方檢查失效，不能豁免。 */
  static final Set<String> UNWAIVABLE = Set.of("V2", "官方檢查", "套件", "版本");

  boolean shownFile(Path f) {
    String n = f.toString().replace('\\', '/');
    return only.isEmpty() || only.stream().anyMatch(n::contains);
  }

  String shown(Path f) {
    return (f.startsWith(project.root) ? project.root.relativize(f) : f).toString().replace('\\', '/');
  }

  // ------------------------------------------------------------------ V2 匯入

  void findV2Imports() {
    for (var cu : units) {
      for (var imp : cu.getImports()) {
        String q = imp.getQualifiedIdentifier().toString();
        if (!q.startsWith("edu.wpi.first") && !q.startsWith("org.wpilib.command2")) {
          continue;
        }
        String simple = q.substring(q.lastIndexOf('.') + 1);
        if (!simple.equals("*")) {
          missingSimpleNames.add(simple);
        }
        boolean command = q.contains(".command2") || q.contains("wpilibj2.command");
        String advice = names.v2Class(simple);
        if (advice == null || (!command && !names.locations(simple).isEmpty())) {
          var where = names.locations(simple).stream().filter(n -> !n.contains(".command2.")).toList();
          advice =
              !where.isEmpty()
                  ? "2027 的正確匯入：import " + String.join("; 或 import ", where) + ";"
                  : advice != null ? advice
                      : simple.equals("*") ? "移除這行，改成一個一個匯入 v3 的類別（org.wpilib.command3.*、org.wpilib.*）"
                          : "2027 沒有同名類別，用 check api " + simple + " 查相近名稱";
        }
        add(Level.MUST, "V2", cu, imp,
            (command ? "使用 Commands v2：" : "使用 2026 以前的舊套件：") + q, advice);
      }
      // 不寫 import，直接寫完整名稱也算
      new TreePathScanner<Void, Void>() {
        @Override
        public Void visitImport(ImportTree n, Void p) {
          return null;
        }

        @Override
        public Void visitMemberSelect(MemberSelectTree n, Void p) {
          String q = n.toString();
          if (!q.startsWith("edu.wpi.first.") && !q.startsWith("org.wpilib.command2.")) {
            return super.visitMemberSelect(n, p);
          }
          String simple = Arrays.stream(q.split("\\.")).filter(x -> !x.isEmpty() && Character.isUpperCase(x.charAt(0))).findFirst().orElse(n.getIdentifier().toString());
          boolean command = q.contains(".command2.") || q.contains("wpilibj2.command");
          String advice = names.v2Class(simple);
          var where = names.locations(simple).stream().filter(x -> !x.contains(".command2.")).toList();
          add(Level.MUST, "V2", cu, n, (command ? "使用 Commands v2：" : "使用 2026 以前的舊套件：") + q,
              advice != null ? advice : where.isEmpty() ? "2027 沒有同名類別，用 check api " + simple + " 查相近名稱" : "2027 的正確位置：" + String.join(" 或 ", where));
          return null;
        }
      }.scan(new TreePath(cu), null);
    }
  }

  boolean reported(String rule, Path file, long line) {
    return findings.stream().anyMatch(f -> f.rule.equals(rule) && f.line == line && f.file.equals(file));
  }

  // ------------------------------------------------------------------ 編譯錯誤

  static boolean isWpilib(String pkg) {
    return pkg.startsWith("org.wpilib") || pkg.startsWith("edu.wpi.first");
  }

  void collectMissing(List<? extends Diagnostic<? extends JavaFileObject>> errors) {
    Set<String> own =
        units.stream()
            .map(u -> u.getPackageName() == null ? "" : u.getPackageName().toString())
            .collect(Collectors.toSet());
    var missingPackages = new HashSet<String>();
    for (var d : errors) {
      if (d.getCode().equals("compiler.err.doesnt.exist")) {
        Matcher m = Pattern.compile("package (\\S+) does not exist").matcher(d.getMessage(Locale.ENGLISH));
        if (m.find()) {
          missingPackages.add(m.group(1));
        }
      }
    }
    for (var cu : units) {
      for (var imp : cu.getImports()) {
        String q = imp.getQualifiedIdentifier().toString();
        if (isWpilib(q) || q.startsWith("java.") || q.startsWith("javax.")) {
          continue;
        }
        for (String p : missingPackages) {
          boolean ownRoot = !(project.gradleFile != null && declared(p)) && own.stream().anyMatch(o -> !o.isEmpty() && p.split("\\.")[0].equals(o.split("\\.")[0]) && !KNOWN.keySet().stream().anyMatch(p::startsWith));
          boolean wildcard = q.equals(p + ".*");
          if ((q.startsWith(p + ".") || wildcard) && !ownRoot && !vendorInstalled(p) && !misspelled(p, q)) {
            if (notDeclared(p)) {
              continue; // 專案根本沒裝，這是真的錯，不是沒檢查到
            }
            thirdPartyMissing.add(vendorName(p));
            if (q.endsWith(".*")) {
              wildcardFiles.add(pathOf(cu.getSourceFile()));
            }
            for (String x : q.substring(p.length() + 1).split("\\.")) {
              missingSimpleNames.add(x);
              vendorSimpleNames.add(x);
            }
          }
        }
      }
    }
  }

  /** 同名類別（或同名子套件）其實在 WPILib、Java 或自己的專案裡：是套件打錯，不是缺函式庫。 */
  boolean misspelled(String pkg, String imported) {
    if (project.gradleFile != null && declared(pkg)) {
      return false;
    }
    if (pkg.matches("(frc|first)(\\..*)?")) {
      return true; // 這是機器人專案自己的套件，不是函式庫
    }
    if (KNOWN.keySet().stream().anyMatch(k -> pkg.equals(k) || pkg.startsWith(k + "."))) {
      return false;
    }
    for (String x : imported.split("\\.")) {
      if (!x.isEmpty() && Character.isUpperCase(x.charAt(0)) && (!names.locations(x).isEmpty() || ownClass(x) != null || javaClass(x) != null)) {
        return true;
      }
    }
    String[] seg = pkg.split("\\.");
    for (int i = 1; i < Math.min(3, seg.length); i++) {
      String tail = "." + String.join(".", Arrays.copyOfRange(seg, i, seg.length));
      if (names.hasPackage("org.wpilib" + tail) || units.stream().anyMatch(u -> u.getPackageName() != null && u.getPackageName().toString().endsWith(tail))) {
        return true;
      }
    }
    return false;
  }

  String ownClass(String simple) {
    for (var u : units) {
      for (var t : u.getTypeDecls()) {
        if (t instanceof ClassTree c && c.getSimpleName().contentEquals(simple) && u.getPackageName() != null) {
          return u.getPackageName() + "." + simple;
        }
      }
    }
    return null;
  }

  String javaClass(String simple) {
    for (String p : List.of("java.util", "java.util.function", "java.util.stream", "java.util.concurrent", "java.io", "java.nio.file", "java.time")) {
      if (task.getElements().getTypeElement(p + "." + simple) != null) {
        return p + "." + simple;
      }
    }
    return null;
  }

  /** 已知的 FRC 廠商套件 → 顯示名稱。 */
  static final Map<String, String> KNOWN = new LinkedHashMap<>();

  static {
    KNOWN.put("com.ctre", "CTRE Phoenix 6");
    KNOWN.put("com.revrobotics", "REVLib");
    KNOWN.put("com.pathplanner", "PathPlannerLib");
    KNOWN.put("org.photonvision", "PhotonLib");
    KNOWN.put("org.littletonrobotics", "AdvantageKit");
    KNOWN.put("choreo", "ChoreoLib");
    KNOWN.put("com.reduxrobotics", "ReduxLib");
    KNOWN.put("com.studica", "Studica");
    KNOWN.put("com.thethriftybot", "ThriftyLib");
    KNOWN.put("swervelib", "YAGSL");
    KNOWN.put("dev.doglog", "DogLog");
    KNOWN.put("yams", "YAMS");
    KNOWN.put("com.playingwithfusion", "Playing With Fusion");
    KNOWN.put("au.grapplerobotics", "Grapple");
    KNOWN.put("com.lumynlabs", "LumynLabs");
  }

  /** 同一家廠商的其他類別找得到，代表函式庫有載入，找不到的套件就是真的不存在。 */
  boolean vendorInstalled(String pkg) {
    String[] p = pkg.split("\\.");
    String head = KNOWN.keySet().stream().filter(k -> pkg.equals(k) || pkg.startsWith(k + ".")).findFirst()
        .orElse(p.length > 1 ? p[0] + "." + p[1] : pkg);
    return names.hasPackage(head);
  }

  /** vendordeps 或 build.gradle 有提到這個套件的某一段名稱（例如 bline、limelightvision）。 */
  boolean declared(String pkg) {
    String all = (String.join(" ", project.vendorGroups) + " " + String.join(" ", project.vendordepNames) + " " + project.gradleText).toLowerCase(Locale.ROOT);
    String known = vendorName(pkg).toLowerCase(Locale.ROOT).split(" ")[0];
    return all.contains(known) || Arrays.stream(pkg.toLowerCase(Locale.ROOT).split("\\.")).limit(5)
        .anyMatch(x -> x.length() > 3 && !Set.of("wpilib", "robot", "first", "util", "github", "java", "main", "subsystems", "mechanisms", "commands", "command", "routines", "opmode", "opmodes", "constants", "hardware", "drive", "autos", "auto").contains(x) && all.contains(x));
  }

  /** 有 build.gradle，但 vendordeps 和 build.gradle 都沒提到這個函式庫，也沒有 libs 資料夾。 */
  boolean notDeclared(String pkg) {
    return project.gradleFile != null && !declared(pkg) && !Files.isDirectory(project.root.resolve("libs"));
  }

  static String vendorName(String pkg) {
    for (var e : KNOWN.entrySet()) {
      if (pkg.equals(e.getKey()) || pkg.startsWith(e.getKey() + ".")) {
        return e.getValue();
      }
    }
    String[] p = pkg.split("\\.");
    return p.length > 1 ? p[0] + "." + p[1] : pkg;
  }

  // ---- 缺函式庫造成的連鎖錯誤

  /** 這個專案類別的上層來自找不到的廠商函式庫，所以它有哪些方法無法判斷。 */
  boolean isTainted(Element e) {
    if (thirdPartyMissing.isEmpty() || !(e instanceof TypeElement t)) {
      return false;
    }
    String q = t.getQualifiedName().toString();
    if (tainted.contains(q)) {
      return true;
    }
    if (q.startsWith("java.") || q.startsWith("org.wpilib.") || !untainted.add(q)) {
      return false;
    }
    var up = new ArrayList<TypeMirror>(t.getInterfaces());
    up.add(t.getSuperclass());
    for (TypeMirror m : up) {
      boolean bad = m.getKind() == TypeKind.ERROR
          ? mentionsVendor(m.toString()) || wildcardFiles.stream().anyMatch(f -> f.getFileName().toString().equals(t.getSimpleName() + ".java"))
          : m instanceof DeclaredType d && isTainted(d.asElement());
      if (bad) {
        tainted.add(q);
        untainted.remove(q);
        return true;
      }
    }
    return isTainted(t.getEnclosingElement());
  }

  boolean mentionsVendor(String s) {
    Matcher m = Pattern.compile("[A-Za-z_$][\\w$]*").matcher(s);
    while (m.find()) {
      if (vendorSimpleNames.contains(m.group())) {
        return true;
      }
    }
    return false;
  }

  /** 錯誤發生的位置在哪個類別裡。 */
  TypeElement classAt(CompilationUnitTree cu, Diagnostic<?> d) {
    if (cu == null) {
      return null;
    }
    var hit = new TypeElement[1];
    var sp = trees.getSourcePositions();
    new TreePathScanner<Void, Void>() {
      @Override
      public Void visitClass(ClassTree n, Void p) {
        if (sp.getStartPosition(cu, n) <= d.getPosition() && d.getPosition() <= sp.getEndPosition(cu, n)
            && trees.getElement(getCurrentPath()) instanceof TypeElement t) {
          hit[0] = t;
        }
        return super.visitClass(n, p);
      }
    }.scan(new TreePath(cu), null);
    return hit[0];
  }

  /** 訊息提到的專案類別，有沒有任何一個是繼承自找不到的函式庫。 */
  boolean mentionsTainted(String msg) {
    if (mentionsVendor(msg)) {
      return true;
    }
    Matcher m = Pattern.compile("(?:[a-z_][\\w]*\\.)*[A-Z][\\w$]*").matcher(msg);
    while (m.find()) {
      String n = m.group();
      if (isTainted(task.getElements().getTypeElement(n)) || tainted.stream().anyMatch(t -> t.endsWith("." + n))) {
        return true;
      }
    }
    return false;
  }

  /** 缺函式庫時無法判斷真假的錯誤：記到「沒檢查到」，不能叫人去改。 */
  boolean uncertain(Diagnostic<? extends JavaFileObject> d, CompilationUnitTree cu, String msg, String code) {
    if (thirdPartyMissing.isEmpty()) {
      return false;
    }
    TypeElement recv = receiverAt(cu, d);
    boolean maybe;
    if (recv != null) {
      maybe = isTainted(recv);
    } else if (code.startsWith("compiler.err.cant.resolve") || code.contains("does.not.override")) {
      maybe = isTainted(classAt(cu, d)) && !msg.matches("(?s).*symbol:\\s+class.*") || mentionsTainted(msg);
    } else {
      maybe = mentionsTainted(msg);
    }
    maybe |= (recv == null || code.startsWith("compiler.err.cant.apply")) && usesTainted(cu, d);
    if (maybe) {
      skip(d, msg);
    }
    return maybe;
  }

  void autoLogged(Diagnostic<? extends JavaFileObject> d, String msg) {
    skip(d, msg);
    project.gaps.put("有些類別要由註解處理器產生（例如 *AutoLogged、Epilogue），現在還沒有", "先執行一次 gradlew build");
  }

  /** 出錯的那個呼叫，參數裡有沒有用到繼承自找不到的函式庫的類別。 */
  boolean usesTainted(CompilationUnitTree cu, Diagnostic<?> d) {
    if (cu == null) {
      return false;
    }
    var sp = trees.getSourcePositions();
    var call = new TreePath[1];
    new TreePathScanner<Void, Void>() {
      @Override
      public Void scan(Tree t, Void p) {
        if ((t instanceof MethodInvocationTree || t instanceof NewClassTree)
            && sp.getStartPosition(cu, t) <= d.getPosition() && d.getPosition() <= sp.getEndPosition(cu, t)) {
          call[0] = new TreePath(getCurrentPath(), t);
        }
        return super.scan(t, p);
      }
    }.scan(new TreePath(cu), null);
    if (call[0] == null) {
      return false;
    }
    var hit = new boolean[1];
    new TreePathScanner<Void, Void>() {
      void look() {
        Element e = trees.getElement(getCurrentPath());
        TypeMirror t = trees.getTypeMirror(getCurrentPath());
        hit[0] |= isTainted(e) || t instanceof DeclaredType dt && isTainted(dt.asElement());
      }

      @Override
      public Void visitIdentifier(IdentifierTree n, Void p) {
        look();
        return null;
      }

      @Override
      public Void visitMemberSelect(MemberSelectTree n, Void p) {
        look();
        return super.visitMemberSelect(n, p);
      }
    }.scan(call[0], null);
    return hit[0];
  }

  void skip(Diagnostic<? extends JavaFileObject> d, String msg) {
    repeated = true;
    String at = (d.getSource() == null ? "專案" : shown(pathOf(d.getSource()))) + ":" + d.getLineNumber();
    skipped.putIfAbsent(at, msg.lines().map(String::strip).limit(3).collect(Collectors.joining("；")));
  }

  void explain(Diagnostic<? extends JavaFileObject> d) {
    String msg = d.getMessage(Locale.ENGLISH);
    String code = d.getCode();
    Path file = d.getSource() == null ? project.root : pathOf(d.getSource());
    CompilationUnitTree cu =
        units.stream().filter(u -> u.getSourceFile().equals(d.getSource())).findFirst().orElse(null);
    long line = d.getLineNumber();

    if (project.generated() != null && file.startsWith(project.generated())) {
      repeated = true;
      project.gaps.putIfAbsent("註解處理器產生的舊檔案有錯誤，沒有列出", "執行一次 gradlew build 重新產生");
      return;
    }
    if (code.contains("illegal.char.for.encoding")) {
      push(Level.MUST, "編碼", file, line, "這個檔案不是 UTF-8 編碼，中文會變成亂碼，建置也會失敗", "在 VS Code 右下角點編碼名稱，選「以編碼重新開啟」原本的編碼（通常是 Big5），再選「以編碼儲存」UTF-8");
      return;
    }
    // 官方編譯外掛
    if (code.contains("proc.messager")) {
      explainPlugin(msg, file, line);
      return;
    }
    if (code.equals("compiler.err.doesnt.exist") || code.startsWith("compiler.err.cant.resolve")) {
      Matcher pkg = Pattern.compile("package (\\S+) does not exist").matcher(msg);
      if (pkg.find()) {
        String p = pkg.group(1);
        if (p.matches("[A-Z]\\w*")) { // 其實是找不到類別（例如 Constants.Intake）
          if (vendorSimpleNames.contains(p) || wildcardFiles.contains(file)) {
            skip(d, msg);
          } else if (missingSimpleNames.add(p)) {
            push(Level.MUST, "找不到", file, line, "找不到類別 " + p, classHint(p));
          } else {
            repeated = true;
          }
          return;
        }
        if (p.startsWith("edu.wpi.first") && reported("V2", file, line)) {
          repeated = true;
          return;
        }
        if (importAt(cu, line) instanceof String im && im.endsWith("AutoLogged")) {
          autoLogged(d, msg);
          return;
        }
        if (!isWpilib(p) && !vendorInstalled(p) && !notDeclared(p)
            && (thirdPartyMissing.contains(vendorName(p)) || KNOWN.containsValue(vendorName(p)))) {
          thirdPartyMissing.add(vendorName(p));
          skip(d, msg);
          return;
        }
        String imported = importAt(cu, line);
        if (!isWpilib(p) && notDeclared(p) && KNOWN.containsValue(vendorName(p)) && !vendorInstalled(p)) {
          push(Level.MUST, "找不到", file, line, "專案沒有安裝 " + vendorName(p) + "（" + p + "）", "在 VS Code 的 WPILib Vendor Dependencies 安裝它；如果沒有要用這家的硬體，就移除這段程式");
          if (imported != null) {
            missingSimpleNames.add(imported.substring(imported.lastIndexOf('.') + 1));
          }
          return;
        }
        if (imported != null) {
          String simple = imported.substring(imported.lastIndexOf('.') + 1);
          var where = names.locations(simple);
          push(Level.MUST, "找不到", file, line, "沒有這個套件：" + p,
              where.isEmpty() ? ownPackageHint(p, simple) : "正確匯入：import " + String.join("; 或 import ", where) + ";");
          missingSimpleNames.add(simple);
          return;
        }
        push(Level.MUST, "找不到", file, line, "沒有這個套件：" + p, ownPackageHint(p, ""));
        return;
      }
      explainSymbol(d, msg, file, cu, line);
      return;
    }
    if (uncertain(d, cu, msg, code)) {
      return;
    }
    if (code.startsWith("compiler.err.cant.apply")) {
      explainArguments(d, msg, file, cu, line);
      return;
    }
    if (code.equals("compiler.err.prob.found.req")) {
      if (msg.matches("(?s).*(double|int) cannot be converted to (java\\.util\\.function\\.)?DoubleSupplier.*")) {
        push(Level.MUST, "搖桿", file, line, "這裡要的是「每次重新讀值的方法」，不是一個數字", "在前面加上 () -> ，例如 () -> -driver.getLeftY()");
        return;
      }
      if (msg.contains("NeedsNameBuilderStage cannot be converted")
          || msg.contains("GroupBuilder cannot be converted")) {
        push(Level.MUST, "命名", file, line, "命令還沒完成：最後少了 .named(\"名稱\")", "在整串最後加上 .named(\"機構.動作\")");
        return;
      }
      if (explainSignal(msg, file, line)) {
        return;
      }
      String[] unit = unitHint(msg);
      if (unit != null) {
        push(Level.MUST, "單位", file, line, "這裡要的是" + unit[1] + "單位，不是數字",
            "寫成 " + unit[2] + ".of(" + unit[3] + ")，並匯入 import static org.wpilib.units.Units." + unit[2] + ";");
        return;
      }
    }
    if (code.startsWith("compiler.err.operator.cant.be.applied") && explainSignal(msg, file, line)) {
      return;
    }
    push(Level.MUST, "編譯", file, line, "編譯錯誤：" + msg.lines().map(String::strip).collect(Collectors.joining("；")),
        code.contains("expected") || code.contains("premature") || code.contains("illegal.start")
            ? "語法錯誤，先檢查這一行和上一行的括號、分號"
            : "依錯誤訊息修正這一行，不要重寫整個檔案");
  }

  boolean explainSignal(String msg, Path file, long line) {
    if (msg.matches("(?s).*(?<![A-Za-z0-9_])StatusSignal<[^>]+>.*")) {
      push(Level.MUST, "單位", file, line, "Phoenix 6 的感測器回傳的是 StatusSignal，不能直接當數字或做運算",
          "改用 .getValueAsDouble()（或 .getValue().in(Rotations)）取出數值");
      return true;
    }
    if (msg.matches("(?s).*(?<![A-Za-z0-9_])Signal<[^>]+>.*")) {
      boolean boolSig = msg.contains("Signal<java.lang.Boolean>") || msg.contains("Signal<Boolean>");
      String defVal = boolSig ? "false" : "0.0";
      push(Level.MUST, "單位", file, line, "REVLib 2027 的感測器回傳的是 Signal，不能直接當數字或做運算",
          "在後面加上 .get(" + defVal + ") 取出數值（注意：若 " + defVal + " 本身也是合法位置，請先檢查 .isValid()）");
      return true;
    }
    return false;
  }

  static String[] unitHint(String msg) {
    String[][] map = {
      {"Time", "時間", "Seconds", "0.5"},
      {"Voltage", "電壓", "Volts", "6.0"},
      {"Angle", "角度", "Rotations", "1.0"},
      {"AngularVelocity", "角速度", "RotationsPerSecond", "60.0"},
      {"Distance", "距離", "Meters", "1.0"},
      {"LinearVelocity", "線速度", "MetersPerSecond", "1.0"},
    };
    for (var u : map) {
      if (msg.matches("(?s).*cannot be converted to (org\\.wpilib\\.units\\.measure\\.)?" + u[0] + "\\b.*")) {
        return u;
      }
    }
    return null;
  }

  boolean isUnit(String name) {
    return ApiLookup.isUnit(task, name);
  }

  String classHint(String simple) {
    var where = names.locations(simple).stream().filter(n -> !n.contains(".command2.")).toList();
    return !where.isEmpty()
        ? "正確匯入：import " + String.join("; 或 import ", where) + ";"
        : ownPackageHint("", simple);
  }

  String ownPackageHint(String p, String simple) {
    String own = ownClass(simple), java = javaClass(simple);
    if (own != null) {
      return "這個類別在你的專案裡：import " + own + ";";
    }
    if (java != null && !simple.isEmpty()) {
      return "正確匯入：import " + java + ";";
    }
    return isWpilib(p) ? "這一版 WPILib 沒有這個套件，用 check api " + simple + " 查正確位置" : "確認名稱和套件。專案根套件要跟現有檔案一致；真的沒有這個檔案就先建立它";
  }

  static String importAt(CompilationUnitTree cu, long line) {
    if (cu == null) {
      return null;
    }
    for (var i : cu.getImports()) {
      long pos = ((com.sun.tools.javac.tree.JCTree) i).getStartPosition();
      if (cu.getLineMap().getLineNumber(pos) == line) {
        return i.getQualifiedIdentifier().toString();
      }
    }
    return null;
  }

  void push(Level level, String rule, Path file, long line, String problem, String fix) {
    if (project.approximate && level == Level.MUST && Set.of("找不到", "參數", "單位", "編譯").contains(rule)) {
      level = Level.ASK;
      fix = "先確認你用的版本有沒有這個寫法（這裡是拿 " + project.version + " 比對）。" + fix;
    }
    var f = new Finding(level, rule, file, line, problem, fix);
    repeated = true;
    if (!findings.contains(f)) {
      findings.add(f);
    }
  }

  void explainPlugin(String msg, Path file, long line) {
    // 新版外掛會加上前綴，並提示用 @SuppressWarnings 關掉；這裡不要把關掉檢查的方法告訴 AI
    msg = msg.replaceFirst("^\\[WPILib\\]\\s*", "").replaceAll("\\s*If this is intentional.*", "").strip();
    if (msg.startsWith("Missing call to")) {
      push(Level.MUST, "迴圈", file, line, "while 迴圈裡沒有讓出控制權，機器人會卡死",
          "在迴圈裡每一圈都會執行到的地方加 coroutine.yield();");
    } else if (msg.contains("may not be in scope")) {
      push(Level.MUST, "協程", file, line, "用到外層的 coroutine：" + msg, "巢狀命令要用最內層自己的 coroutine 參數");
    } else if (msg.contains("may not be stored in fields")) {
      push(Level.MUST, "協程", file, line, "把 coroutine 存進欄位", "coroutine 只能在自己的命令本體裡使用，不能存起來");
    } else if (msg.contains("will never exit")) {
      push(Level.MUST, "協程", file, line, "park() 後面的程式永遠不會執行", "收尾動作改放 .whenCanceled(...)，或把 park() 移到最後一行");
    } else if (msg.contains("Commands must be used")) {
      push(Level.MUST, "命令", file, line, "建立了命令卻沒有使用，這一行不會有任何動作",
          "流程中用 coroutine.await(...) 或 coroutine.fork(...)；按鍵用 trigger.onTrue(...)；其他地方用 Scheduler.getDefault().schedule(...)");
    } else if (msg.contains("NoDiscard") && !msg.contains("command3")) {
      push(Level.MUST, "官方檢查", file, line, "這個方法會回傳新的結果，不會改變原本的物件，但你沒有用到回傳值", "把結果存起來再用，例如 x = x.方法(...);");
    } else if (msg.contains("NoDiscard") || msg.contains("Builder")) {
      push(Level.MUST, "命名", file, line, "命令只寫了一半就丟掉", "補上 .named(\"名稱\")，並且回傳、綁定或排程它");
    } else if (msg.contains("OpMode") || msg.contains("@Autonomous") || msg.contains("@Teleop") || msg.contains("@Utility")) {
      push(Level.MUST, "OpMode", file, line, "OpMode 宣告有誤：" + msg,
          "確認類別繼承 CommandOpMode（或實作 OpMode）、有公開建構子且 @Autonomous／@Teleop 名稱不重複");
    } else {
      push(Level.MUST, "官方檢查", file, line, msg, "這是 WPILib 官方編譯外掛的錯誤，實際建置一定會失敗");
    }
  }

  void explainSymbol(
      Diagnostic<? extends JavaFileObject> d, String msg, Path file, CompilationUnitTree cu, long line) {
    Matcher sym = Pattern.compile("symbol:\\s+(class|variable|method|static|interface)\\s+([\\w$]+)").matcher(msg);
    String kind = "", name = "";
    if (sym.find()) {
      kind = sym.group(1);
      name = sym.group(2);
    } else {
      Matcher st = Pattern.compile("static ([\\w$]+)").matcher(msg);
      if (st.find()) {
        kind = "static";
        name = st.group(1);
      }
    }
    if (!kind.equals("method") && missingSimpleNames.contains(name)) {
      if (vendorSimpleNames.contains(name)) {
        skip(d, msg);
      } else {
        repeated = true; // 匯入那一行已經回報過
      }
      return;
    }
    if (uncertain(d, cu, msg, d.getCode())) {
      return;
    }
    if (name.endsWith("AutoLogged") || String.valueOf(importAt(cu, line)).endsWith("AutoLogged") || project.generated() == null && name.equals("Epilogue") && names.locations(name).isEmpty()) {
      autoLogged(d, msg);
      return;
    }
    TypeElement receiver = receiverAt(cu, d);
    if (receiver != null) {
      String owner = receiver.getSimpleName().toString();
      List<String> members = memberSignatures(receiver);
      String advice = names.renamedMember(receiver, name, members);
      if (advice == null && receiver.getQualifiedName().contentEquals("org.wpilib.driverstation.Gamepad")) {
        TypeElement cmdGp = task.getElements().getTypeElement("org.wpilib.command3.button.CommandGamepad");
        if (cmdGp != null) {
          List<String> cmdMembers = memberSignatures(cmdGp);
          String symName = name;
          String cmdHint = names.renamedMember(cmdGp, symName, cmdMembers);
          boolean inCmd = cmdHint != null || cmdMembers.stream().anyMatch(m -> Names.bare(m).equals(symName));
          if (inCmd) {
            advice = "你宣告的是 driverstation.Gamepad，指令按鍵綁定請改用 org.wpilib.command3.button.CommandGamepad"
                + (cmdHint != null ? "（並" + cmdHint + "）" : "");
          }
        }
      }
      if (advice == null) {
        advice = names.similar(name, members);
      }
      if (advice == null) {
        advice = "用 check api " + owner + " 列出真正有的方法，不要猜";
      }
      push(Level.MUST, "找不到", file, line, owner + " 沒有 " + name + (kind.equals("method") ? "()" : ""), advice);
      return;
    }
    String imported = importAt(cu, line);
    if (imported != null) {
      name = imported.substring(imported.lastIndexOf('.') + 1);
      missingSimpleNames.add(name);
    }
    if (imported == null && wildcardFiles.contains(file)) {
      skip(d, msg); // 可能來自找不到的廠商套件
      return;
    }
    var where = names.locations(name).stream().filter(n -> !n.contains(".command2.")).toList();
    String v2 = names.v2Class(name);
    if (kind.equals("class") || imported != null || kind.equals("variable")) {
      if (v2 != null) {
        push(Level.MUST, "V2", file, line, name + " 是舊寫法", v2);
        return;
      }
      if (!where.isEmpty()) {
        push(Level.MUST, "找不到", file, line, (imported != null ? "匯入位置錯誤：" + imported : "沒有匯入 " + name),
            "正確匯入：import " + String.join("; 或 import ", where) + ";");
        return;
      }
    }
    if (isUnit(name)) {
      push(Level.MUST, "單位", file, line, "沒有匯入單位 " + name, "加上 import static org.wpilib.units.Units." + name + ";");
      return;
    }
    if (imported != null && !isWpilib(imported)) {
      push(Level.MUST, "找不到", file, line, "專案裡沒有 " + imported, classHint(name));
      return;
    }
    String advice = names.bareMethod(name);
    push(Level.MUST, "找不到", file, line,
        "找不到 " + name + (kind.equals("method") ? "()" : ""),
        advice != null ? advice : "確認拼字、是否漏宣告或漏匯入。是 WPILib 的東西就用 check api " + name + " 查");
  }

  void explainArguments(
      Diagnostic<? extends JavaFileObject> d, String msg, Path file, CompilationUnitTree cu, long line) {
    Matcher m = Pattern.compile("(?:method|constructor) ([\\w$]+) in (?:class|interface|enum|record) ([\\w.$<>?]+)").matcher(msg);
    Matcher many = Pattern.compile("no suitable (?:method|constructor) found for ([\\w$]+)").matcher(msg);
    String name = m.find() ? m.group(1) : many.find() ? many.group(1) : "";
    Matcher found = Pattern.compile("(?:found:\\s+|found for [\\w$]+)\\(?([^\\n]*)").matcher(msg);
    String actual = found.find() ? found.group(1).replaceAll("\\)$", "") : "";
    if (explainSignal(msg, file, line)) {
      return;
    }
    String[] unit = unitHint(msg);
    if (unit != null) {
      push(Level.MUST, "單位", file, line, name + "() 要的是" + unit[1] + "單位，不是數字",
          "寫成 " + name + "(" + unit[2] + ".of(" + unit[3] + "))，並匯入 import static org.wpilib.units.Units." + unit[2] + ";");
      return;
    }
    TypeElement recv = receiverAt(cu, d);
    List<String> real = signaturesNamed(cu, d, name);
    if (recv != null && recv.getQualifiedName().contentEquals("org.wpilib.driverstation.Gamepad")
        && real.stream().anyMatch(r -> r.contains("EventLoop"))) {
      push(Level.MUST, "參數", file, line, "driverstation.Gamepad 的 " + name + "() 需要傳 EventLoop，不能直接當按鍵 Trigger 用",
          "把宣告改成 org.wpilib.command3.button.CommandGamepad（它的按鍵方法直接回傳 Trigger，不用傳 EventLoop）");
      return;
    }
    if (actual.strip().matches("(double|int|float|long)")) {
      String[][] map = {
        {"Time", "時間", "Seconds", "秒數"},
        {"Voltage", "電壓", "Volts", "伏特"},
        {"Angle", "角度", "Rotations", "轉數"},
        {"AngularVelocity", "角速度", "RotationsPerSecond", "每秒轉數"},
        {"Distance", "距離", "Meters", "公尺"},
        {"LinearVelocity", "線速度", "MetersPerSecond", "每秒公尺"},
      };
      for (var u : map) {
        if (real.stream().anyMatch(r -> r.contains("(" + u[0] + " "))) {
          push(Level.MUST, "單位", file, line, name + "() 要的是" + u[1] + "單位，不是數字",
              "寫成 " + name + "(" + u[2] + ".of(" + u[3] + "))，並匯入 import static org.wpilib.units.Units." + u[2] + ";");
          return;
        }
      }
    }
    push(Level.MUST, "參數", file, line, name + "() 的參數不對，你傳的是：" + (actual.isBlank() ? "（無）" : actual.strip()),
        real.isEmpty() ? "依錯誤訊息核對參數順序和型別" : "真正的宣告：" + String.join(" 或 ", real));
  }

  /** 找出出錯的「物件.方法」中，物件的型別。 */
  TypeElement receiverAt(CompilationUnitTree cu, Diagnostic<?> d) {
    if (cu == null) {
      return null;
    }
    var sp = trees.getSourcePositions();
    var hit = new TypeElement[1];
    new TreePathScanner<Void, Void>() {
      @Override
      public Void visitMemberSelect(MemberSelectTree n, Void p) {
        if (sp.getStartPosition(cu, n) == d.getStartPosition() && sp.getEndPosition(cu, n) == d.getEndPosition()) {
          TypeMirror t = trees.getTypeMirror(new TreePath(getCurrentPath(), n.getExpression()));
          if (t instanceof DeclaredType dt && t.getKind() == TypeKind.DECLARED && dt.asElement() instanceof TypeElement e) {
            hit[0] = e;
          }
        }
        return super.visitMemberSelect(n, p);
      }
    }.scan(new TreePath(cu), null);
    return hit[0];
  }

  List<String> signaturesNamed(CompilationUnitTree cu, Diagnostic<?> d, String name) {
    TypeElement t = receiverAt(cu, d);
    if (t != null) {
      return memberSignatures(t).stream().filter(s -> s.matches(".*\\b" + Pattern.quote(name) + "\\(.*")).limit(4).toList();
    }
    var out = new ArrayList<String>();
    for (var type : names.allTypes(name)) {
      TypeElement e = task.getElements().getTypeElement(type);
      if (e != null) {
        for (var c : e.getEnclosedElements()) {
          if (c.getKind() == ElementKind.CONSTRUCTOR && c.getModifiers().contains(Modifier.PUBLIC)) {
            out.add("new " + signature((ExecutableElement) c, name));
          }
        }
      }
    }
    return out.stream().limit(4).toList();
  }

  List<String> memberSignatures(TypeElement t) {
    return ApiLookup.members(task, t);
  }

  static String signature(ExecutableElement m, String name) {
    String list =
        m.getParameters().stream()
            .map(p -> simplify(p.asType().toString()) + " " + p.getSimpleName())
            .collect(Collectors.joining(", ", "(", ")"));
    return name + (m.isVarArgs() ? list.replaceAll("\\[\\] (\\w+\\))$", "... $1") : list);
  }

  static String simplify(String type) {
    return type.replaceAll("@[\\w.]+(\\([^)]*\\))?\\s*", "").replaceAll("\\b(?:[a-z_][\\w]*\\.)+(?=[A-Z])", "").replace(",", ", ");
  }

  // ------------------------------------------------------------------ 報告

  int report(int count) {
    long hidden = findings.stream().filter(f -> f.level == Level.MUST && !shownFile(f.file)).count();
    findings.removeIf(f -> !shownFile(f.file));
    findings.sort(Comparator.comparing((Finding f) -> f.level).thenComparing(f -> f.file.toString()).thenComparing(f -> f.line));
    OUT.println("FRC Commands v3 檢查 " + kitVersion(project.home) + "（比對 WPILib " + project.version + "，JDK " + Runtime.version().feature() + "），共 " + count + " 個 Java 檔");
    if (!project.vendorNotes.isEmpty()) {
      OUT.println("函式庫：" + String.join("、", project.vendorNotes));
    }
    // 同一個檔案的同一個問題合併成一項
    var groups = new LinkedHashMap<List<Object>, List<Long>>();
    for (var f : findings) {
      groups.computeIfAbsent(List.of(f.level, f.rule, f.file, f.problem, f.fix), k -> new ArrayList<>()).add(f.line);
    }
    findings.clear();
    var more = new HashMap<Finding, String>();
    groups.forEach((k, lines) -> {
      var f = new Finding((Level) k.get(0), (String) k.get(1), (Path) k.get(2), lines.get(0), (String) k.get(3), (String) k.get(4));
      findings.add(f);
      if (lines.size() > 1) {
        more.put(f, "（同樣問題還在第 " + lines.stream().skip(1).limit(12).map(String::valueOf).collect(Collectors.joining("、")) + (lines.size() > 13 ? " 等" : "") + " 行）");
      }
    });
    Level last = null;
    for (var f : findings) {
      if (f.level != last) {
        OUT.println("\n" + f.level.label);
        last = f.level;
      }
      Path shown = f.file.startsWith(project.root) ? project.root.relativize(f.file) : f.file;
      OUT.println("- [" + f.rule + "] " + shown.toString().replace('\\', '/') + ":" + f.line + more.getOrDefault(f, ""));
      OUT.println("  問題：" + f.problem);
      OUT.println("  改法：" + f.fix);
    }
    if (!waived.isEmpty()) {
      OUT.println("\n🔕 已豁免（有人寫了 v3ok，請確認理由成立）");
      waived.forEach(w -> OUT.println("- " + w));
    }
    if (!thirdPartyMissing.isEmpty()) {
      project.gaps.put("找不到廠商函式庫：" + String.join("、", thirdPartyMissing)
              + "。用到它們的程式沒有檢查" + (skipped.isEmpty() ? "" : "，共 " + skipped.size() + " 處"),
          "先執行一次 gradlew build 讓電腦下載，或把 JAR 放進 .frc-v3/lib/vendor。不要為了消除這些訊息去改程式");
    }
    if (!only.isEmpty()) {
      project.gaps.put("只列出 " + String.join("、", only) + "，其他檔案還有 " + hidden + " 個必改沒有列出", "全部改完後，不加 --only 再執行一次");
    }
    if (!project.gaps.isEmpty()) {
      OUT.println("\n" + Level.SKIP.label);
      project.gaps.forEach((what, how) -> {
        OUT.println("- " + what);
        OUT.println("  補救：" + how);
      });
      skipped.entrySet().stream().filter(e -> only.isEmpty() || only.stream().anyMatch(e.getKey()::contains)).limit(12)
          .forEach(e -> OUT.println("  · " + e.getKey() + "　" + e.getValue()));
      if (skipped.size() > 12) {
        OUT.println("  · 另外還有 " + (skipped.size() - 12) + " 處");
      }
    }
    long must = findings.stream().filter(f -> f.level == Level.MUST).count();
    long ask = findings.stream().filter(f -> f.level == Level.ASK).count();
    long tip = findings.stream().filter(f -> f.level == Level.TIP).count();
    OUT.println("\n結論：必改 " + must + "、請確認 " + ask + "、提醒 " + tip + "、沒檢查到 " + project.gaps.size() + "、已豁免 " + waived.size());
    if (must > 0) {
      OUT.println("先修「必改」，每次只改出錯的那幾行，改完再執行一次。");
      return 1;
    }
    if (!project.gaps.isEmpty()) {
      OUT.println("還不能算通過：上面「沒檢查到」的部分要先補救。");
      return 2;
    }
    OUT.println((ask > 0 ? "沒有必改，但每一項「請確認」都要看過：修正，或寫 // v3ok:[規則] 理由。" : "編譯和已知的 v3 陷阱都檢查過了。") + "還沒驗證的：Gradle 正式建置、模擬、實機。");
    return 0;
  }
}
