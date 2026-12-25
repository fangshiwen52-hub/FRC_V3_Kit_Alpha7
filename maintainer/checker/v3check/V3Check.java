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
import org.wpilib.javacplugin.WPILibJavacPlugin;

/**
 * FRC Commands v3 靜態檢查器主引擎（WPILib 2027.0.0-alpha-7）。
 *
 * <p>檔案用途：
 * <ol>
 *   <li>讀取專案的 {@code build.gradle}（或 {@code .kts}）與 {@code vendordeps/*.json}，自動載入廠商 JAR。
 *   <li>透過 JDK 25 {@link JavaCompiler} 掛載官方 {@link WPILibJavacPlugin} 進行真實編譯與型別分析。
 *   <li>把英文編譯錯誤與改名問題翻譯成繁體中文的「問題＋改法」建議。
 *   <li>以語法樹（AST）檢查編譯會過但實機會出事的 v3 陷阱（迴圈讓出、await 永不結束、搶機構、收尾、OpMode 綁定等）。
 * </ol>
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

  public static void main(String[] args) throws Exception {
    if (Runtime.version().feature() < 25 || ToolProvider.getSystemJavaCompiler() == null) {
      OUT.println("需要 JDK 25（要含編譯器）。目前是 Java " + Runtime.version()
              + "。\nWindows 請用 check.bat，它會自動找 WPILib 內建的 JDK 25。");
      System.exit(3);
    }
    Path root = null;
    List<Path> libs = new ArrayList<>();
    List<String> rest = new ArrayList<>();
    for (int i = 0; i < args.length; i++) {
      switch (args[i]) {
        case "-h", "--help" -> {
          OUT.println("用法：check [--root 專案目錄] [--lib 額外JAR或目錄] [api 類別名稱 [方法關鍵字]]");
          System.exit(0);
        }
        case "--root" -> {
          if (i + 1 >= args.length) {
            OUT.println("--root 後面缺少專案目錄路徑");
            System.exit(2);
          }
          root = Path.of(args[++i]);
        }
        case "--lib" -> {
          if (i + 1 >= args.length) {
            OUT.println("--lib 後面缺少 JAR 或目錄路徑");
            System.exit(2);
          }
          libs.add(Path.of(args[++i]));
        }
        default -> rest.add(args[i]);
      }
    }
    Path home =
        Path.of(V3Check.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getParent();
    if (root == null) {
      root = findRoot(Path.of("").toAbsolutePath(), home);
    }
    Project project = new Project(root.toAbsolutePath().normalize(), home, libs);
    if (!rest.isEmpty() && rest.get(0).equals("api")) {
      System.exit(new ApiLookup(project).run(rest.subList(1, rest.size())));
    }
    System.exit(new V3Check(project).run());
  }

  static Path findRoot(Path cwd, Path home) {
    for (Path p = cwd; p != null; p = p.getParent()) {
      if (Files.exists(p.resolve("build.gradle")) || Files.isDirectory(p.resolve("src/main/java"))) {
        return p;
      }
    }
    return home.getFileName() != null && home.getFileName().toString().equals(".frc-v3")
        ? home.getParent()
        : cwd;
  }

  // ------------------------------------------------------------------ 專案與函式庫

  static final class Project {
    final Path root;
    final Path home;
    final Path apiJar;
    final Set<Path> vendorJars = new LinkedHashSet<>();
    final Set<Path> transitiveJars = new LinkedHashSet<>();
    final List<String> vendorNotes = new ArrayList<>();
    final Set<String> vendordepNames = new LinkedHashSet<>();
    final List<Finding> configFindings = new ArrayList<>();

    Project(Path root, Path home, List<Path> extraLibs) throws IOException {
      this.root = root;
      this.home = home;
      Path jar = home.resolve("lib/wpilib-2027.0.0-alpha-7-api.jar");
      this.apiJar = jar;
      if (!Files.exists(jar)) {
        OUT.println("找不到 " + jar + "，請重新解壓縮工具包。");
        System.exit(3);
      }
      for (Path lib : extraLibs) {
        addJars(lib);
      }
      addJars(home.resolve("lib/vendor"));
      loadVendordeps();
      checkGradle();
    }

    void addJars(Path dir) throws IOException {
      if (Files.isRegularFile(dir)) {
        vendorJars.add(dir.toAbsolutePath().normalize());
      } else if (Files.isDirectory(dir)) {
        try (var s = Files.walk(dir)) {
          s.filter(p -> p.toString().endsWith(".jar"))
              .filter(p -> !p.toString().matches(".*-(sources|javadoc)\\.jar"))
              .map(p -> p.toAbsolutePath().normalize())
              .sorted()
              .forEach(vendorJars::add);
        }
      }
    }

    List<Path> mavenRoots() {
      String user = System.getProperty("user.home");
      String pub = System.getenv().getOrDefault("PUBLIC", "C:\\Users\\Public");
      return List.of(
          Path.of(pub, "wpilib", "2027_alpha7", "maven"),
          Path.of(user, "wpilib", "2027_alpha7", "maven"));
    }

    void loadVendordeps() throws IOException {
      Path dir = root.resolve("vendordeps");
      if (!Files.isDirectory(dir)) {
        return;
      }
      String gradleHome = System.getenv("GRADLE_USER_HOME");
      Path cache =
          (gradleHome != null ? Path.of(gradleHome) : Path.of(System.getProperty("user.home"), ".gradle"))
              .resolve("caches/modules-2/files-2.1");
      List<Path> files;
      try (var s = Files.list(dir)) {
        files = s.filter(p -> p.toString().endsWith(".json")).sorted().toList();
      }
      for (Path f : files) {
        String text = Files.readString(f);
        String name = find(text, "\"name\"\\s*:\\s*\"([^\"]+)\"", f.getFileName().toString());
        vendordepNames.add(name);
        boolean yearOk = false;
        String yearRaw = "未標示";
        Matcher ym = Pattern.compile("\"(?:wpilibYears?|frcYear)\"\\s*:\\s*(\\[[^\\]]*\\]|\"[^\"]*\")").matcher(text);
        if (ym.find()) {
          yearRaw = ym.group(1).replaceAll("[\\[\\]\"\\s]", "");
          yearOk = Pattern.compile("\"2027_alpha7\"").matcher(ym.group(1)).find();
        }
        if (!yearOk) {
          configFindings.add(
              new Finding(Level.MUST, "版本", f, 1,
                  name + " 是給 WPILib「" + yearRaw + "」用的，跟 Alpha 7 不相容",
                  "在 VS Code 的 WPILib Vendor Dependencies 重新安裝 Alpha 7 版（REVLib 2027.0.0-alpha-7、Phoenix 6 26.70.0-alpha-2）"));
        }
        if (find(text, "\"uuid\"\\s*:\\s*\"([^\"]+)\"", "").equals("111e20f7-815e-48f8-9dd6-e675ce75b266")) {
          configFindings.add(
              new Finding(Level.MUST, "V2", f, 1, "專案裝了 Commands v2 函式庫。官方規定不能跟 v3 同時安裝，而且 AI 誤用 v2 時會照樣編譯通過",
                  "確定沒有程式使用 org.wpilib.command2 後，移除這個 vendordep，只留 CommandsV3.json"));
        }
        int at = text.indexOf("\"javaDependencies\"");
        if (at < 0) {
          continue;
        }
        int start = text.indexOf('[', at);
        int end = start >= 0 ? text.indexOf(']', start) : -1;
        if (start < 0 || end < 0) {
          continue;
        }
        String block = text.substring(start + 1, end);
        Matcher obj = Pattern.compile("\\{([^}]*)\\}").matcher(block);
        var versions = new LinkedHashSet<String>();
        var missingVersions = new LinkedHashSet<String>();
        boolean needsJackson = name.toLowerCase().contains("pathplanner");
        while (obj.find()) {
          String item = obj.group(1);
          String g = find(item, "\"groupId\"\\s*:\\s*\"([^\"]+)\"", "");
          String a = find(item, "\"artifactId\"\\s*:\\s*\"([^\"]+)\"", "");
          String v = find(item, "\"version\"\\s*:\\s*\"([^\"]+)\"", "");
          if (g.isEmpty() || a.isEmpty() || v.isEmpty() || v.equals("wpilib")) {
            continue; // Commands v2/v3 已含在官方 API 裡
          }
          if (g.startsWith("com.pathplanner")) {
            needsJackson = true;
          }
          Path jar = findJar(cache, g, a, v);
          if (jar != null) {
            vendorJars.add(jar.toAbsolutePath().normalize());
            versions.add(v);
          } else {
            missingVersions.add(v);
          }
        }
        if (needsJackson) {
          addCachedJackson(cache);
        }
        for (String v : versions) {
          if (!missingVersions.contains(v)) {
            vendorNotes.add(name + " " + v);
          }
        }
        for (String v : missingVersions) {
          vendorNotes.add(name + " " + v + "（電腦上找不到 JAR，請先執行一次 gradlew build 下載）");
        }
      }
    }

    void addCachedJackson(Path cache) throws IOException {
      Path jacksonGroup = cache.resolve("com.fasterxml.jackson.core");
      if (!Files.isDirectory(jacksonGroup)) {
        return;
      }
      for (String artifact : List.of("jackson-core", "jackson-databind", "jackson-annotations")) {
        Path artDir = jacksonGroup.resolve(artifact);
        if (!Files.isDirectory(artDir)) {
          continue;
        }
        try (var s = Files.walk(artDir, 3)) {
          s.filter(p -> p.getFileName().toString().startsWith(artifact + "-") && p.toString().endsWith(".jar"))
              .filter(p -> !p.toString().matches(".*-(sources|javadoc)\\.jar"))
              .sorted(Comparator.reverseOrder())
              .findFirst()
              .map(p -> p.toAbsolutePath().normalize())
              .ifPresent(transitiveJars::add);
        }
      }
    }

    Path findJar(Path cache, String g, String a, String v) throws IOException {
      String jar = a + "-" + v + ".jar";
      Path dir = cache.resolve(g).resolve(a).resolve(v);
      if (Files.isDirectory(dir)) {
        try (var s = Files.walk(dir, 2)) {
          Optional<Path> hit = s.filter(p -> p.getFileName().toString().equals(jar)).findFirst();
          if (hit.isPresent()) {
            return hit.get();
          }
        }
      }
      for (Path r : mavenRoots()) {
        Path p = r.resolve(g.replace('.', '/')).resolve(a).resolve(v).resolve(jar);
        if (Files.exists(p)) {
          return p;
        }
      }
      return null;
    }

    void checkGradle() throws IOException {
      Path f = root.resolve("build.gradle");
      if (!Files.exists(f)) {
        f = root.resolve("build.gradle.kts");
      }
      if (!Files.exists(f)) {
        return;
      }
      List<String> lines = Files.readAllLines(f);
      boolean inBlockComment = false;
      for (int i = 0; i < lines.size(); i++) {
        String raw = lines.get(i).strip();
        if (inBlockComment) {
          if (raw.contains("*/")) {
            inBlockComment = false;
          }
          continue;
        }
        if (raw.startsWith("/*")) {
          if (!raw.contains("*/")) {
            inBlockComment = true;
          }
          continue;
        }
        if (raw.startsWith("//")) {
          continue;
        }
        String code = raw.replaceAll("//.*", "");
        Matcher m =
            Pattern.compile("GradleRIO[\"']\\)?\\s*version\\s*\\(?[\"']([^\"']+)").matcher(code);
        if (m.find() && !m.group(1).equals("2027.0.0-alpha-7")) {
          configFindings.add(
              new Finding(Level.MUST, "版本", f, i + 1,
                  "GradleRIO 是 " + m.group(1) + "，這份工具只適用 2027.0.0-alpha-7",
                  "要升級請先換用對應版本的工具包；不是刻意升級就改回 2027.0.0-alpha-7"));
        }
      }
      if (!vendordepNames.isEmpty()
          && vendordepNames.stream().noneMatch(n -> n.toLowerCase().contains("commands") && n.contains("3"))) {
        configFindings.add(
            new Finding(Level.ASK, "版本", root.resolve("vendordeps"), 1, "vendordeps 裡沒看到 Commands v3",
                "在 VS Code 的 WPILib Vendor Dependencies 安裝 Commands v3"));
      }
    }

    static String find(String text, String regex, String fallback) {
      Matcher m = Pattern.compile(regex).matcher(text);
      return m.find() ? m.group(1) : fallback;
    }

    String classpath() {
      return Stream.of(Stream.of(apiJar), vendorJars.stream(), transitiveJars.stream())
          .flatMap(s -> s)
          .map(Path::toString)
          .collect(Collectors.joining(File.pathSeparator));
    }

    List<Path> sources() throws IOException {
      Path src = root.resolve("src/main/java");
      Path base = Files.isDirectory(src) ? src : root;
      try (var s = Files.walk(base)) {
        return s.filter(p -> p.toString().endsWith(".java"))
            .filter(p -> {
              String rel = base.relativize(p).toString().replace('\\', '/');
              return Files.isDirectory(src)
                  || !(rel.startsWith(".") || rel.contains("/.") || rel.startsWith("build/") || rel.contains("src/test/"));
            })
            .sorted()
            .toList();
      }
    }
  }

  // ------------------------------------------------------------------ 主流程

  final Project project;
  final List<Finding> findings = new ArrayList<>();
  final Map<CompilationUnitTree, String> text = new HashMap<>();
  final Set<String> thirdPartyMissing = new TreeSet<>();
  final Set<String> missingSimpleNames = new HashSet<>();
  final Set<Path> filesWithMissing = new HashSet<>();
  int skippedErrors = 0;
  JavacTask task;
  Trees trees;
  Names names;
  List<CompilationUnitTree> units = new ArrayList<>();

  V3Check(Project project) {
    this.project = project;
  }

  int run() throws Exception {
    List<Path> sources = project.sources();
    if (sources.isEmpty()) {
      OUT.println("在 " + project.root + " 找不到 Java 檔。請在含 build.gradle 的專案資料夾執行。");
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
                  List.of("-proc:none", "-parameters", "-Xlint:none", "-Xmaxerrs", "5000", "-classpath", project.classpath()),
                  null, fm.getJavaFileObjectsFromPaths(sources));
      task.setLocale(Locale.ENGLISH);
      new WPILibJavacPlugin().init(task);
      trees = Trees.instance(task);
      for (var u : task.parse()) {
        units.add(u);
        text.put(u, u.getSourceFile().getCharContent(true).toString());
      }
      boolean syntaxOk = diagnostics.getDiagnostics().stream().noneMatch(d -> d.getKind() == Diagnostic.Kind.ERROR);
      if (syntaxOk) {
        task.analyze();
      }

      var compileErrors =
          diagnostics.getDiagnostics().stream().filter(d -> d.getKind() == Diagnostic.Kind.ERROR).toList();
      findV2Imports();
      collectMissing(compileErrors);
      for (var d : compileErrors) {
        explain(d);
      }
      if (syntaxOk) {
        new Rules().check();
      } else {
        OUT.println("有語法錯誤，這次只列出語法問題。修好後再執行一次，才會檢查名稱和 v3 架構。\n");
      }
      return report(sources.size());
    }
  }

  static Path pathOf(JavaFileObject f) {
    URI u = f.toUri();
    return u.getScheme().equals("file") ? Path.of(u) : Path.of(f.getName());
  }

  void add(Level level, String rule, CompilationUnitTree cu, Tree at, String problem, String fix) {
    long pos = trees.getSourcePositions().getStartPosition(cu, at);
    long line = pos < 0 ? 1 : cu.getLineMap().getLineNumber(pos);
    if (level != Level.MUST) {
      String[] lines = text.get(cu).split("\n", -1);
      int idx = (int) line - 1;
      if (idx >= 0 && idx < lines.length && lines[idx].contains("v3ok:")) {
        return;
      }
      if (idx - 1 >= 0 && idx - 1 < lines.length) {
        String prev = lines[idx - 1].strip();
        if (prev.startsWith("//") && prev.contains("v3ok:")) {
          return;
        }
      }
    }
    Path file = pathOf(cu.getSourceFile());
    if (findings.stream().noneMatch(f -> f.rule.equals(rule) && f.line == line && f.file.equals(file))) {
      findings.add(new Finding(level, rule, file, line, problem, fix));
    }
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
        missingSimpleNames.add(simple);
        boolean command = q.contains(".command2") || q.contains("wpilibj2.command");
        String advice = names.v2Class(simple);
        if (advice == null || (!command && !names.locations(simple).isEmpty())) {
          var where = names.locations(simple).stream().filter(n -> !n.contains(".command2.")).toList();
          advice =
              !where.isEmpty()
                  ? "2027 的正確匯入：import " + String.join("; 或 import ", where) + ";"
                  : advice != null ? advice : "2027 沒有同名類別，用 check api " + simple + " 查相近名稱";
        }
        add(Level.MUST, "V2", cu, imp,
            (command ? "使用 Commands v2：" : "使用 2026 以前的舊套件：") + q, advice);
      }
    }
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
          boolean ownRoot = own.stream().anyMatch(o -> !o.isEmpty() && p.split("\\.")[0].equals(o.split("\\.")[0]));
          if (q.startsWith(p + ".") && !ownRoot) {
            thirdPartyMissing.add(vendorName(p));
            filesWithMissing.add(pathOf(cu.getSourceFile()));
            String[] parts = q.substring(p.length() + 1).split("\\.");
            missingSimpleNames.addAll(List.of(parts));
          }
        }
      }
    }
  }

  static String vendorName(String pkg) {
    if (pkg.startsWith("com.ctre")) {
      return "CTRE Phoenix 6";
    }
    if (pkg.startsWith("com.revrobotics")) {
      return "REVLib";
    }
    String[] p = pkg.split("\\.");
    return p.length > 1 ? p[0] + "." + p[1] : pkg;
  }

  void explain(Diagnostic<? extends JavaFileObject> d) {
    String msg = d.getMessage(Locale.ENGLISH);
    String code = d.getCode();
    Path file = d.getSource() == null ? project.root : pathOf(d.getSource());
    CompilationUnitTree cu =
        units.stream().filter(u -> u.getSourceFile().equals(d.getSource())).findFirst().orElse(null);
    long line = d.getLineNumber();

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
          if (!missingSimpleNames.contains(p)) {
            missingSimpleNames.add(p);
            push(Level.MUST, "找不到", file, line, "找不到類別 " + p, classHint(p));
          }
          return;
        }
        if (p.startsWith("edu.wpi.first")) {
          return; // 已由 V2 規則回報
        }
        if (!isWpilib(p) && thirdPartyMissing.contains(vendorName(p))) {
          skippedErrors++;
          return;
        }
        String imported = importAt(cu, line);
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
    for (var u : units) {
      for (var t : u.getTypeDecls()) {
        if (t instanceof ClassTree c && c.getSimpleName().contentEquals(simple) && u.getPackageName() != null) {
          return "這個類別在你的專案裡：import " + u.getPackageName() + "." + simple + ";";
        }
      }
    }
    return isWpilib(p) ? "2027 Alpha 7 沒有這個套件，用 check api " + simple + " 查正確位置" : "確認名稱和套件。專案根套件要跟現有檔案一致；真的沒有這個檔案就先建立它";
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
    var f = new Finding(level, rule, file, line, problem, fix);
    if (!findings.contains(f)) {
      findings.add(f);
    }
  }

  void explainPlugin(String msg, Path file, long line) {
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
    if (missingSimpleNames.contains(name)) {
      if (!thirdPartyMissing.isEmpty() && names.locations(name).isEmpty() && names.v2Class(name) == null) {
        skippedErrors++;
      }
      return; // 匯入那一行已經回報過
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
    if (filesWithMissing.contains(file) && !kind.equals("method")) {
      skippedErrors++;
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

  // ------------------------------------------------------------------ v3 架構規則

  record CommandInfo(boolean never, boolean needsThis) {}

  final class Rules {
    final Map<Element, CommandInfo> commands = new HashMap<>();
    final Map<Element, MethodTree> methods = new HashMap<>();
    final Map<Element, CompilationUnitTree> methodUnits = new HashMap<>();
    final Map<Element, ClassTree> classes = new LinkedHashMap<>();
    final Map<Element, CompilationUnitTree> classUnits = new HashMap<>();
    final Set<Element> resolving = new HashSet<>();
    final Set<Element> hasDefault = new HashSet<>();
    final Set<Element> idleDefault = new HashSet<>();

    void check() {
      for (var cu : units) {
        checkPackage(cu);
        new TreePathScanner<Void, Void>() {
          @Override
          public Void visitClass(ClassTree n, Void p) {
            Element e = trees.getElement(getCurrentPath());
            if (e != null) {
              classes.put(e, n);
              classUnits.put(e, cu);
            }
            return super.visitClass(n, p);
          }

          @Override
          public Void visitMethod(MethodTree n, Void p) {
            Element e = trees.getElement(getCurrentPath());
            if (e != null) {
              methods.put(e, n);
              methodUnits.put(e, cu);
            }
            return super.visitMethod(n, p);
          }
        }.scan(new TreePath(cu), null);
      }
      for (var cu : units) {
        new DefaultCommandScanner(cu).scan(new TreePath(cu), null);
      }
      for (var cu : units) {
        new BodyScanner(cu).scan(new TreePath(cu), null);
      }
      checkMechanisms();
      checkScheduler();
      checkDuplicates();
      checkOpModes();
    }

    // ---- 型別工具

    boolean isType(TypeMirror t, String name) {
      if (t == null || t.getKind() != TypeKind.DECLARED) {
        return false;
      }
      TypeElement target = task.getElements().getTypeElement(name);
      return target != null
          && task.getTypes().isAssignable(task.getTypes().erasure(t), task.getTypes().erasure(target.asType()));
    }

    boolean isType(CompilationUnitTree cu, Tree t, String name) {
      TreePath p = trees.getPath(cu, t);
      return p != null && isType(trees.getTypeMirror(p), name);
    }

    Element element(CompilationUnitTree cu, Tree t) {
      TreePath p = trees.getPath(cu, t);
      return p == null ? null : trees.getElement(p);
    }

    String owner(Element e) {
      return e != null && e.getEnclosingElement() instanceof TypeElement t ? t.getQualifiedName().toString() : "";
    }

    static String methodName(MethodInvocationTree n) {
      return n.getMethodSelect() instanceof MemberSelectTree ms
          ? ms.getIdentifier().toString()
          : n.getMethodSelect().toString();
    }

    static ExpressionTree receiver(MethodInvocationTree n) {
      return n.getMethodSelect() instanceof MemberSelectTree ms ? ms.getExpression() : null;
    }

    boolean implicitThis(MethodInvocationTree n) {
      var r = receiver(n);
      return r == null || r.toString().equals("this") || r.toString().endsWith("super");
    }

    // ---- 命令性質推導

    boolean requiringHasThis(ExpressionTree e) {
      while (e instanceof MethodInvocationTree m && methodName(m).equals("requiring")) {
        if (m.getArguments().stream().anyMatch(a -> a.toString().equals("this"))) {
          return true;
        }
        e = receiver(m);
      }
      return false;
    }

    CommandInfo info(CompilationUnitTree cu, ExpressionTree e) {
      if (e instanceof ParenthesizedTree p) {
        return info(cu, p.getExpression());
      }
      if (e instanceof IdentifierTree || e instanceof MemberSelectTree) {
        Element el = element(cu, e);
        if (el != null && (el.getKind() == ElementKind.LOCAL_VARIABLE || el.getKind() == ElementKind.FIELD)) {
          TreePath p = trees.getPath(el);
          if (p != null && p.getLeaf() instanceof VariableTree v && v.getInitializer() != null && resolving.add(el)) {
            var r = info(p.getCompilationUnit(), v.getInitializer());
            resolving.remove(el);
            return r;
          }
        }
        return new CommandInfo(false, false);
      }
      if (!(e instanceof MethodInvocationTree call)) {
        return new CommandInfo(false, false);
      }
      String n = methodName(call);
      var r = receiver(call);
      if (r != null) {
        switch (n) {
          case "named", "withAutomaticName", "whenCanceled", "withPriority" -> {
            return info(cu, r);
          }
          case "until", "withTimeout" -> {
            var base = info(cu, r);
            return new CommandInfo(false, base.needsThis);
          }
          case "andThen", "alongWith" -> {
            var base = info(cu, r);
            boolean argNever = call.getArguments().stream().anyMatch(a -> isType(cu, a, CMD) && info(cu, a).never);
            return new CommandInfo(base.never || argNever, base.needsThis);
          }
          case "raceWith" -> {
            var base = info(cu, r);
            boolean allArgsNever =
                !call.getArguments().isEmpty()
                    && call.getArguments().stream().allMatch(a -> isType(cu, a, CMD) && info(cu, a).never);
            return new CommandInfo(base.never && allArgsNever, base.needsThis);
          }
          case "executing" -> {
            if (!call.getArguments().isEmpty()) {
              return new CommandInfo(neverEnds(cu, call.getArguments().get(0)), requiringHasThis(r));
            }
          }
          default -> {}
        }
      }
      Element m = element(cu, call);
      String own = owner(m);
      boolean mine = implicitThis(call);
      if (own.equals(MECH)) {
        return switch (n) {
          case "runRepeatedly", "idle" -> new CommandInfo(true, mine);
          case "run" -> new CommandInfo(!call.getArguments().isEmpty() && neverEnds(cu, call.getArguments().get(0)), mine);
          default -> new CommandInfo(false, mine);
        };
      }
      if (own.equals(CMD)) {
        List<Boolean> each = new ArrayList<>();
        for (var a : call.getArguments()) {
          each.add(isType(cu, a, CMD) && info(cu, a).never);
        }
        return switch (n) {
          case "noRequirements" -> new CommandInfo(!call.getArguments().isEmpty() && neverEnds(cu, call.getArguments().get(0)), false);
          case "parallel", "sequence" -> new CommandInfo(each.contains(true), false);
          case "race" -> new CommandInfo(!each.isEmpty() && !each.contains(false), false);
          default -> new CommandInfo(false, false);
        };
      }
      return methodInfo(m);
    }

    CommandInfo methodInfo(Element m) {
      if (m == null) {
        return new CommandInfo(false, false);
      }
      if (commands.containsKey(m)) {
        return commands.get(m);
      }
      MethodTree tree = methods.get(m);
      if (tree == null || tree.getBody() == null || !resolving.add(m)) {
        return new CommandInfo(false, false);
      }
      var cu = methodUnits.get(m);
      var returns = new ArrayList<ExpressionTree>();
      new TreeScanner<Void, Void>() {
        @Override
        public Void visitReturn(ReturnTree n, Void p) {
          if (n.getExpression() != null) {
            returns.add(n.getExpression());
          }
          return null;
        }

        @Override
        public Void visitLambdaExpression(LambdaExpressionTree n, Void p) {
          return null;
        }

        @Override
        public Void visitClass(ClassTree n, Void p) {
          return null;
        }
      }.scan(tree.getBody(), null);
      boolean never = !returns.isEmpty(), mine = false;
      for (var r : returns) {
        var i = info(cu, r);
        never &= i.never;
        mine |= i.needsThis;
      }
      resolving.remove(m);
      var result = new CommandInfo(never, mine);
      commands.put(m, result);
      return result;
    }

    boolean neverEnds(CompilationUnitTree cu, ExpressionTree body) {
      if (body instanceof MemberReferenceTree r) {
        return r.getName().contentEquals("park");
      }
      if (!(body instanceof LambdaExpressionTree l)) {
        return false;
      }
      if (l.getBody() instanceof StatementTree s) {
        return !completes(cu, s) && !hasReturn(s);
      }
      return l.getBody() instanceof ExpressionTree e && blocksForever(cu, e);
    }

    static boolean hasReturn(Tree s) {
      var hit = new boolean[1];
      new TreeScanner<Void, Void>() {
        @Override
        public Void visitReturn(ReturnTree n, Void p) {
          hit[0] = true;
          return null;
        }

        @Override
        public Void visitLambdaExpression(LambdaExpressionTree n, Void p) {
          return null;
        }
      }.scan(s, null);
      return hit[0];
    }

    boolean blocksForever(CompilationUnitTree cu, ExpressionTree e) {
      if (!(e instanceof MethodInvocationTree m) || receiver(m) == null || !isType(cu, receiver(m), CORO)) {
        return false;
      }
      var args = m.getArguments();
      return switch (methodName(m)) {
        case "park" -> true;
        case "await" -> args.size() == 1 && info(cu, args.get(0)).never;
        case "awaitAll" -> args.stream().anyMatch(a -> isType(cu, a, CMD) && info(cu, a).never);
        case "awaitAny" -> !args.isEmpty() && args.stream().allMatch(a -> isType(cu, a, CMD) && info(cu, a).never);
        default -> false;
      };
    }

    /** 這段程式有沒有可能跑到結尾。 */
    boolean completes(CompilationUnitTree cu, StatementTree s) {
      return switch (s) {
        case BlockTree b -> {
          for (var x : b.getStatements()) {
            if (!completes(cu, x)) {
              yield false;
            }
          }
          yield true;
        }
        case ExpressionStatementTree x -> !blocksForever(cu, x.getExpression());
        case IfTree i -> i.getElseStatement() == null || completes(cu, i.getThenStatement()) || completes(cu, i.getElseStatement());
        case WhileLoopTree w -> !isTrue(w.getCondition()) || hasBreak(w.getStatement());
        case DoWhileLoopTree w -> !isTrue(w.getCondition()) || hasBreak(w.getStatement());
        case ForLoopTree f -> f.getCondition() != null && !isTrue(f.getCondition()) || hasBreak(f.getStatement());
        case TryTree t -> completes(cu, t.getBlock()) || t.getCatches().stream().anyMatch(c -> completes(cu, c.getBlock()));
        case LabeledStatementTree l -> completes(cu, l.getStatement());
        case ReturnTree r -> false;
        case ThrowTree r -> false;
        default -> true;
      };
    }

    static boolean isTrue(ExpressionTree e) {
      while (e instanceof ParenthesizedTree p) {
        e = p.getExpression();
      }
      return e instanceof LiteralTree l && Boolean.TRUE.equals(l.getValue());
    }

    static boolean hasBreak(StatementTree body) {
      var hit = new boolean[1];
      new TreeScanner<Void, Integer>() {
        @Override
        public Void visitBreak(BreakTree n, Integer d) {
          if (d == 0 || n.getLabel() != null) {
            hit[0] = true;
          }
          return null;
        }

        @Override
        public Void visitWhileLoop(WhileLoopTree n, Integer d) {
          return super.visitWhileLoop(n, d + 1);
        }

        @Override
        public Void visitForLoop(ForLoopTree n, Integer d) {
          return super.visitForLoop(n, d + 1);
        }

        @Override
        public Void visitEnhancedForLoop(EnhancedForLoopTree n, Integer d) {
          return super.visitEnhancedForLoop(n, d + 1);
        }

        @Override
        public Void visitDoWhileLoop(DoWhileLoopTree n, Integer d) {
          return super.visitDoWhileLoop(n, d + 1);
        }

        @Override
        public Void visitSwitch(SwitchTree n, Integer d) {
          return super.visitSwitch(n, d + 1);
        }

        @Override
        public Void visitLambdaExpression(LambdaExpressionTree n, Integer d) {
          return null;
        }
      }.scan(body, 0);
      return hit[0];
    }

    // ---- 迴圈是否每一圈都讓出

    final class YieldFlow {
      final CompilationUnitTree cu;
      final Set<String> kinds;

      static final class Frame {
        final String label;
        final boolean isLoop;
        int breakMask;
        int continueMask;

        Frame(String label, boolean isLoop) {
          this.label = label;
          this.isLoop = isLoop;
        }
      }

      final Deque<Frame> frames = new ArrayDeque<>();
      String pendingLabel = null;

      YieldFlow(CompilationUnitTree cu, Set<String> kinds) {
        this.cu = cu;
        this.kinds = kinds;
      }

      Frame target(String label, boolean wantLoop) {
        for (Frame f : frames) {
          if (label != null) {
            if (label.equals(f.label)) {
              return f;
            }
          } else if (!wantLoop || f.isLoop) {
            return f;
          }
        }
        return null;
      }

      boolean yields(Tree t) {
        if (t == null) {
          return false;
        }
        var hit = new boolean[1];
        new TreeScanner<Void, Void>() {
          @Override
          public Void visitMethodInvocation(MethodInvocationTree n, Void p) {
            var r = receiver(n);
            if (r != null && kinds.contains(methodName(n)) && isType(cu, r, CORO)) {
              hit[0] = true;
            }
            for (var a : n.getArguments()) { // 把 coroutine 交給別的方法，當作會讓出
              if (a instanceof IdentifierTree && isType(cu, a, CORO)) {
                hit[0] = true;
              }
            }
            return super.visitMethodInvocation(n, p);
          }

          @Override
          public Void visitLambdaExpression(LambdaExpressionTree n, Void p) {
            return null;
          }
        }.scan(t, null);
        return hit[0];
      }

      // 位元 1：走到這裡但還沒讓出；位元 2：已經讓出
      int exec(StatementTree s, int in) {
        if (s == null || in == 0) {
          return in;
        }
        String lbl = pendingLabel;
        pendingLabel = null;
        switch (s) {
          case LabeledStatementTree l -> {
            String prev = pendingLabel;
            pendingLabel = l.getLabel().toString();
            int r = exec(l.getStatement(), in);
            pendingLabel = prev;
            return r;
          }
          case BlockTree b -> {
            Frame f = lbl != null ? new Frame(lbl, false) : null;
            if (f != null) {
              frames.push(f);
            }
            for (var x : b.getStatements()) {
              in = exec(x, in);
            }
            if (f != null) {
              frames.pop();
              in |= f.breakMask;
            }
            return in;
          }
          case IfTree i -> {
            if (yields(i.getCondition())) {
              in = 2;
            }
            return exec(i.getThenStatement(), in) | exec(i.getElseStatement(), in);
          }
          case ReturnTree r -> {
            return 0;
          }
          case ThrowTree r -> {
            return 0;
          }
          case BreakTree b -> {
            Frame t = target(b.getLabel() == null ? null : b.getLabel().toString(), false);
            if (t != null) {
              t.breakMask |= in;
            }
            return 0;
          }
          case ContinueTree c -> {
            Frame t = target(c.getLabel() == null ? null : c.getLabel().toString(), true);
            if (t != null) {
              t.continueMask |= in;
            }
            return 0;
          }
          case WhileLoopTree w -> {
            return yields(w.getCondition()) ? 2 : nested(w.getStatement(), in, isTrue(w.getCondition()), lbl);
          }
          case DoWhileLoopTree w -> {
            Frame f = new Frame(lbl, true);
            frames.push(f);
            int bodyOut = exec(w.getStatement(), in) | f.continueMask;
            frames.pop();
            if (yields(w.getCondition())) {
              return 2 | f.breakMask;
            }
            return isTrue(w.getCondition()) ? f.breakMask : (bodyOut | f.breakMask);
          }
          case ForLoopTree f -> {
            return nested(f.getStatement(), in, f.getCondition() == null || isTrue(f.getCondition()), lbl);
          }
          case EnhancedForLoopTree f -> {
            return nested(f.getStatement(), in, false, lbl);
          }
          case TryTree t -> {
            int r = exec(t.getBlock(), in);
            for (var c : t.getCatches()) {
              r |= exec(c.getBlock(), in);
            }
            return t.getFinallyBlock() == null ? r : exec(t.getFinallyBlock(), r);
          }
          case SwitchTree sw -> {
            Frame f = new Frame(lbl, false);
            frames.push(f);
            boolean hasDefault =
                sw.getCases().stream()
                    .anyMatch(
                        c ->
                            c.getLabels().stream().anyMatch(l -> l instanceof DefaultCaseLabelTree)
                                || (c.getCaseKind() == CaseTree.CaseKind.STATEMENT && c.getLabels().isEmpty()));
            int r = hasDefault ? 0 : in;
            int fall = 0;
            for (var c : sw.getCases()) {
              if (c.getStatements() != null) {
                int k = in | fall;
                for (var x : c.getStatements()) {
                  k = exec(x, k);
                }
                fall = k;
              } else if (c.getBody() instanceof StatementTree x) {
                r |= exec(x, in);
                fall = 0;
              }
            }
            frames.pop();
            return r | fall | f.breakMask;
          }
          default -> {
            return yields(s) ? 2 : in;
          }
        }
      }

      int nested(StatementTree body, int in, boolean endless, String lbl) {
        Frame f = new Frame(lbl, true);
        frames.push(f);
        int r = exec(body, in) | f.breakMask;
        frames.pop();
        return endless ? f.breakMask : (in | r);
      }

      boolean everyRound(StatementTree body, String outerLabel) {
        Frame root = new Frame(outerLabel, true);
        frames.push(root);
        int out = exec(body, 1);
        frames.pop();
        return (out & 1) == 0 && (root.continueMask & 1) == 0;
      }
    }

    // ---- 逐一走訪程式本體

    final class BodyScanner extends TreePathScanner<Void, Void> {
      final CompilationUnitTree cu;
      final Deque<Boolean> inCoroutine = new ArrayDeque<>();

      BodyScanner(CompilationUnitTree cu) {
        this.cu = cu;
        inCoroutine.push(false);
      }

      boolean takesCoroutine(List<? extends VariableTree> params) {
        for (var v : params) {
          Element e = element(cu, v);
          if (e != null && isType(e.asType(), CORO)) {
            return true;
          }
        }
        return false;
      }

      @Override
      public Void visitLambdaExpression(LambdaExpressionTree n, Void p) {
        boolean c = takesCoroutine(n.getParameters());
        inCoroutine.push(c);
        if (c && n.getBody() instanceof BlockTree b) {
          checkOrder(b);
        }
        super.visitLambdaExpression(n, p);
        inCoroutine.pop();
        return null;
      }

      @Override
      public Void visitMethod(MethodTree n, Void p) {
        boolean c = takesCoroutine(n.getParameters());
        inCoroutine.push(c);
        if (c && n.getBody() != null) {
          checkOrder(n.getBody());
        }
        super.visitMethod(n, p);
        inCoroutine.pop();
        return null;
      }

      @Override
      public Void visitAnnotation(AnnotationTree n, Void p) {
        String ann = n.getAnnotationType().toString();
        if (ann.equals("SuppressWarnings") || ann.endsWith(".SuppressWarnings")) {
          var bad = new String[1];
          new TreeScanner<Void, Void>() {
            @Override
            public Void visitLiteral(LiteralTree l, Void q) {
              if (l.getValue() instanceof String s && (s.equals("all") || s.startsWith("WPILib."))) {
                bad[0] = s;
              }
              return super.visitLiteral(l, q);
            }
          }.scan(n, null);
          if (bad[0] != null) {
            add(Level.MUST, "官方檢查", cu, n,
                "禁止用 @SuppressWarnings(\"" + bad[0] + "\") 關掉 WPILib 檢查（會讓無窮迴圈或漏用命令的錯誤溜過去）",
                "移除這個 @SuppressWarnings，直接修正原本的程式碼問題");
          }
        }
        return super.visitAnnotation(n, p);
      }

      void loop(StatementTree loop, StatementTree body, ExpressionTree cond, boolean pluginCovers) {
        if (!inCoroutine.peek()) {
          return;
        }
        String outerLabel = null;
        TreePath parent = getCurrentPath().getParentPath();
        if (parent != null && parent.getLeaf() instanceof LabeledStatementTree lt) {
          outerLabel = lt.getLabel().toString();
        }
        Set<String> any = new HashSet<>(STRONG);
        any.addAll(WEAK);
        var all = new YieldFlow(cu, any);
        if (cond != null && all.yields(cond)) {
          return;
        }
        if (!all.yields(body)) {
          if (!pluginCovers) {
            add(Level.MUST, "迴圈", cu, loop, "迴圈裡沒有讓出控制權，機器人會卡死（官方編譯器只檢查 while，這裡不會報錯）",
                "在迴圈裡每一圈都會執行到的地方加 coroutine.yield();");
          }
          return;
        }
        if (!all.everyRound(body, outerLabel)) {
          add(Level.MUST, "迴圈", cu, loop, "有一條路徑整圈都沒有讓出控制權（例如 yield 只寫在 if 裡，或 continue 跳過了它），會卡死",
              "把 coroutine.yield(); 移到迴圈最後一行，並確認 continue 之前也有讓出");
          return;
        }
        if (!new YieldFlow(cu, STRONG).everyRound(body, outerLabel)) {
          add(Level.TIP, "迴圈", cu, loop, "這一圈只靠 await／waitUntil 讓出。如果條件已經成立、或命令瞬間完成，就完全不會讓出而卡死",
              "不確定時在迴圈最後加一行 coroutine.yield(); 最多多等 20 毫秒");
        }
      }

      @Override
      public Void visitWhileLoop(WhileLoopTree n, Void p) {
        loop(n, n.getStatement(), n.getCondition(), true);
        return super.visitWhileLoop(n, p);
      }

      @Override
      public Void visitDoWhileLoop(DoWhileLoopTree n, Void p) {
        loop(n, n.getStatement(), n.getCondition(), false);
        return super.visitDoWhileLoop(n, p);
      }

      @Override
      public Void visitForLoop(ForLoopTree n, Void p) {
        boolean counted = n.getCondition() != null && !n.getUpdate().isEmpty() && !isTrue(n.getCondition());
        if (!counted) {
          loop(n, n.getStatement(), n.getCondition(), false);
        }
        return super.visitForLoop(n, p);
      }

      @Override
      public Void visitTry(TryTree n, Void p) {
        if (inCoroutine.peek() && n.getFinallyBlock() != null) {
          add(Level.ASK, "收尾", cu, n.getFinallyBlock(),
              "命令被取消時，協程裡的 finally 區塊不會執行，放在裡面的收尾動作會漏掉",
              "取消收尾改寫在 .whenCanceled(...)，自然結束的收尾寫在命令本體最後一行");
        }
        return super.visitTry(n, p);
      }

      /** await 永不結束的命令、fork 之後又搶同一個機構。 */
      void checkOrder(BlockTree body) {
        new TreePathScanner<Void, Boolean>() {
          Map<String, String> forked = new LinkedHashMap<>();

          @Override
          public Void visitBlock(BlockTree b, Boolean more) {
            var list = b.getStatements();
            for (int i = 0; i < list.size(); i++) {
              scan(list.get(i), more || i + 1 < list.size());
            }
            return null;
          }

          @Override
          public Void visitIf(IfTree n, Boolean more) {
            scan(n.getCondition(), true);
            var before = new LinkedHashMap<>(forked);
            scan(n.getThenStatement(), more);
            var afterThen = new LinkedHashMap<>(forked);
            boolean thenCompletes = completes(cu, n.getThenStatement());
            forked = new LinkedHashMap<>(before);
            boolean elseCompletes = true;
            if (n.getElseStatement() != null) {
              scan(n.getElseStatement(), more);
              elseCompletes = completes(cu, n.getElseStatement());
            }
            if (!elseCompletes) {
              forked = thenCompletes ? afterThen : new LinkedHashMap<>();
            } else if (thenCompletes) {
              afterThen.forEach(forked::putIfAbsent);
            }
            return null;
          }

          @Override
          public Void visitSwitch(SwitchTree n, Boolean more) {
            scan(n.getExpression(), true);
            var before = new LinkedHashMap<>(forked);
            var merged = new LinkedHashMap<String, String>();
            for (var c : n.getCases()) {
              forked = new LinkedHashMap<>(before);
              if (c.getStatements() != null) {
                var stmts = c.getStatements();
                for (int i = 0; i < stmts.size(); i++) {
                  scan(stmts.get(i), more || i + 1 < stmts.size());
                }
              } else if (c.getBody() != null) {
                scan(c.getBody(), more);
              }
              forked.forEach(merged::putIfAbsent);
            }
            forked = merged;
            return null;
          }

          @Override
          public Void visitWhileLoop(WhileLoopTree n, Boolean more) {
            scan(n.getStatement(), true);
            return null;
          }

          @Override
          public Void visitDoWhileLoop(DoWhileLoopTree n, Boolean more) {
            scan(n.getStatement(), true);
            return null;
          }

          @Override
          public Void visitForLoop(ForLoopTree n, Boolean more) {
            scan(n.getStatement(), true);
            return null;
          }

          @Override
          public Void visitEnhancedForLoop(EnhancedForLoopTree n, Boolean more) {
            scan(n.getStatement(), true);
            return null;
          }

          @Override
          public Void visitLambdaExpression(LambdaExpressionTree n, Boolean more) {
            return null;
          }

          @Override
          public Void visitMethodInvocation(MethodInvocationTree n, Boolean more) {
            var r = receiver(n);
            if (r != null && isType(cu, r, CORO)) {
              String name = methodName(n);
              if (Boolean.TRUE.equals(more) && blocksForever(cu, n) && !name.equals("park")) {
                add(Level.MUST, "await", cu, n, "await 了一個永遠不會結束的命令，後面的程式永遠不會執行",
                    "持續動作改用 coroutine.fork(...) 放背景；或加上 .withTimeout(...)、.until(...) 讓它會結束");
              }
              if (name.equals("fork") || name.startsWith("await")) {
                for (var a : n.getArguments()) {
                  if (!(a instanceof MethodInvocationTree call) || !isType(cu, a, CMD)) {
                    continue;
                  }
                  var i = info(cu, call);
                  if (!i.needsThis) {
                    continue;
                  }
                  var owner = rootCall(call);
                  String key = implicitThis(owner) ? "this" : receiver(owner).toString();
                  String previous = forked.get(key);
                  if (previous != null) {
                    add(Level.ASK, "搶機構", cu, n,
                        "前面 fork 的 " + previous + " 跟這裡用同一個機構，會被這一行取消",
                        "只是要等條件的話，改用 coroutine.waitUntil(() -> 條件, Seconds.of(秒數))，不要寫成占用機構的命令。刻意要取代的話，在這行加註解 // v3ok: 原因");
                    forked.remove(key);
                  }
                  if (name.equals("fork") && i.never) {
                    forked.put(key, call.toString());
                  }
                }
              }
            }
            return super.visitMethodInvocation(n, more);
          }
        }.scan(trees.getPath(cu, body), false);
      }

      static MethodInvocationTree rootCall(MethodInvocationTree n) {
        while (Set.of("withTimeout", "until", "named", "withAutomaticName", "whenCanceled", "withPriority", "andThen", "alongWith", "raceWith").contains(methodName(n))
            && receiver(n) instanceof MethodInvocationTree next) {
          n = next;
        }
        return n;
      }

      boolean inBackgroundThread() {
        for (TreePath p = getCurrentPath().getParentPath(); p != null; p = p.getParentPath()) {
          Tree leaf = p.getLeaf();
          if (leaf instanceof LambdaExpressionTree) {
            TreePath parent = p.getParentPath();
            if (parent != null) {
              Tree parentLeaf = parent.getLeaf();
              if (parentLeaf instanceof NewClassTree nc) {
                TypeMirror t = trees.getTypeMirror(parent);
                return isType(t, "java.lang.Thread") || isType(t, "org.wpilib.system.Notifier");
              }
              if (parentLeaf instanceof MethodInvocationTree call) {
                String o = owner(element(cu, call));
                String mn = methodName(call);
                if (o.equals("java.lang.Thread") || o.startsWith("java.lang.Thread.Builder")
                    || o.startsWith("java.util.concurrent.Executor")
                    || o.equals("java.util.concurrent.CompletableFuture")
                    || mn.equals("startPeriodic")) {
                  return true;
                }
              }
            }
            return false;
          }
          if (leaf instanceof MethodTree mt) {
            if (mt.getName().contentEquals("run") && mt.getParameters().isEmpty()) {
              TreePath clsPath = p.getParentPath();
              if (clsPath != null && clsPath.getLeaf() instanceof ClassTree) {
                Element cls = trees.getElement(clsPath);
                if (cls != null
                    && (isType(cls.asType(), "java.lang.Thread") || isType(cls.asType(), "java.lang.Runnable"))
                    && !isType(cls.asType(), MECH)
                    && !isType(cls.asType(), "org.wpilib.opmode.OpMode")
                    && !isType(cls.asType(), "org.wpilib.framework.RobotBase")) {
                  return true;
                }
              }
            }
            return false;
          }
        }
        return false;
      }

      @Override
      public Void visitMethodInvocation(MethodInvocationTree n, Void p) {
        Element m = element(cu, n);
        String own = owner(m);
        String name = methodName(n);
        if ((own.equals("java.lang.Thread") && name.equals("sleep")
                || own.equals("org.wpilib.system.Timer") && name.equals("delay"))
            && !inBackgroundThread()) {
          add(Level.MUST, "卡住", cu, n, name + " 會讓整台機器人停住，其他機構和按鍵都不會動",
              "在命令裡改用 coroutine.wait(Seconds.of(秒數))");
        }
        if (receiver(n) != null && isType(cu, receiver(n), CORO) && name.equals("waitUntil") && n.getArguments().size() == 1) {
          add(Level.TIP, "逾時", cu, n, "waitUntil 沒有設定逾時，感測器故障或機構卡住時流程會永遠停在這裡",
              "加上逾時參數：coroutine.waitUntil(() -> 條件, Seconds.of(秒數))，並檢查 .timedOut()");
        }
        if (own.equals("org.wpilib.driverstation.MatchState") && name.equals("getAlliance")) {
          checkEarlyAlliance(n);
        }
        if (own.equals("org.wpilib.command3.Coroutine.ForkResult") && name.equals("awaitCompletion")) {
          add(Level.MUST, "await", cu, n, "Alpha 7 的 awaitCompletion() 有缺陷：只等一個週期就會繼續，不會等到命令結束",
              "改用 coroutine.await(...) 或 coroutine.awaitAll(...)");
        }
        if (own.equals("org.wpilib.command3.Scheduler") && name.equals("schedule")) {
          checkScheduleInOpModeCtor(n);
        }
        if (own.equals(CMD) && name.equals("andThen") && receiver(n) != null && info(cu, receiver(n)).never) {
          add(Level.MUST, "await", cu, receiver(n), "前面的命令永遠不會結束，andThen 後面的命令永遠不會執行",
              "加上 .withTimeout(...)，或改用協程：fork 持續動作，再 await 其他動作");
        }
        if (own.equals(CMD) && name.equals("sequence")) {
          var args = n.getArguments();
          for (int i = 0; i + 1 < args.size(); i++) {
            if (isType(cu, args.get(i), CMD) && info(cu, args.get(i)).never) {
              add(Level.MUST, "await", cu, args.get(i), "sequence 裡的這個命令永遠不會結束，後面的都不會執行",
                  "加上 .withTimeout(...)，或改用協程：fork 持續動作，再 await 其他動作");
            }
          }
        }
        checkSuppliers(n, m);
        checkBindingPlace(n, own, name);
        checkCancelOnly(n, own, name);
        return super.visitMethodInvocation(n, p);
      }

      void checkEarlyAlliance(MethodInvocationTree n) {
        for (TreePath p = getCurrentPath().getParentPath(); p != null; p = p.getParentPath()) {
          Tree leaf = p.getLeaf();
          if (leaf instanceof LambdaExpressionTree) {
            return;
          }
          if (leaf instanceof MethodTree mt) {
            if (mt.getReturnType() == null) {
              add(Level.ASK, "聯盟", cu, n,
                  "在建構子裡讀 MatchState.getAlliance()，此時可能還沒連上 Driver Station，容易讀到空值",
                  "改在 start() 或命令執行當下再呼叫 MatchState.getAlliance()");
            }
            return;
          }
          if (leaf instanceof ClassTree) {
            add(Level.ASK, "聯盟", cu, n,
                "在欄位初始化或 static 區塊讀 MatchState.getAlliance()，開機時尚未連上 Driver Station",
                "改在 start() 或命令執行當下再呼叫 MatchState.getAlliance()");
            return;
          }
        }
      }

      void checkScheduleInOpModeCtor(MethodInvocationTree n) {
        Element cls = enclosingClass();
        if (cls == null || !isType(cls.asType(), "org.wpilib.opmode.OpMode")) {
          return;
        }
        for (TreePath p = getCurrentPath(); p != null; p = p.getParentPath()) {
          if (p.getLeaf() instanceof LambdaExpressionTree) {
            return;
          }
          if (p.getLeaf() instanceof MethodTree mt) {
            if (mt.getReturnType() == null) {
              add(Level.MUST, "排程器", cu, n,
                  "在 OpMode 建構子裡排程，Driver Station 選到模式時就會開始跑，那時機器人還沒啟用",
                  "移到 start() 裡排程，並在 end() 呼叫 Scheduler.getDefault().cancel(...) 取消");
            }
            return;
          }
        }
      }

      /** 把搖桿的「當下數值」傳進命令，只會讀到一次。 */
      void checkSuppliers(MethodInvocationTree n, Element m) {
        if (!(m instanceof ExecutableElement ex) || !isType(ex.getReturnType(), CMD) || insideRepeating()) {
          return;
        }
        for (int i = 0; i < n.getArguments().size() && i < ex.getParameters().size(); i++) {
          if (!ex.getParameters().get(i).asType().getKind().isPrimitive()) {
            continue;
          }
          var arg = n.getArguments().get(i);
          var hit = new boolean[1];
          new TreeScanner<Void, Void>() {
            @Override
            public Void visitMethodInvocation(MethodInvocationTree x, Void p) {
              String o = owner(element(cu, x));
              if (AXES.contains(methodName(x)) && (o.startsWith("org.wpilib.command3.button") || o.startsWith("org.wpilib.driverstation"))) {
                hit[0] = true;
              }
              return super.visitMethodInvocation(x, p);
            }
          }.scan(arg, null);
          if (hit[0]) {
            add(Level.MUST, "搖桿", cu, arg, "搖桿數值只在建立命令時讀一次，之後推搖桿不會有反應",
                "參數型別改成 DoubleSupplier，呼叫時寫 () -> " + arg + "，在命令裡每次用 getAsDouble() 讀");
          }
        }
      }

      boolean insideRepeating() {
        for (TreePath p = getCurrentPath().getParentPath(); p != null; p = p.getParentPath()) {
          if (p.getLeaf() instanceof LambdaExpressionTree) {
            return true;
          }
        }
        return false;
      }

      void checkBindingPlace(MethodInvocationTree n, String own, String name) {
        boolean binding = own.equals(TRIG) && BINDERS.contains(name) || own.equals(MECH) && name.equals("setDefaultCommand");
        if (!binding) {
          return;
        }
        for (TreePath p = getCurrentPath(); p != null; p = p.getParentPath()) {
          if (p.getLeaf() instanceof MethodTree mt) {
            String where = mt.getName().toString();
            if (where.toLowerCase().endsWith("periodic")) {
              add(Level.MUST, "綁定", cu, n, "在 " + where + "() 裡綁定，每 20 毫秒就會多綁一次",
                  "按鍵綁定和預設指令寫在 OpMode 或 Robot 的建構子，只執行一次");
            } else if (Set.of("teleopInit", "autonomousInit", "disabledInit", "start").contains(where)) {
              add(Level.ASK, "綁定", cu, n, "在 " + where + "() 裡綁定，每次啟用都會重複綁一次",
                  "移到建構子，只執行一次");
            }
            return;
          }
          if (p.getLeaf() instanceof LambdaExpressionTree) {
            return;
          }
        }
      }

      /** 有寫 whenCanceled 收尾，但命令自然結束時沒有收尾，而且機構沒有會停的預設指令。 */
      void checkCancelOnly(MethodInvocationTree n, String own, String name) {
        if (!name.equals("whenCanceled") || n.getArguments().size() != 1) {
          return;
        }
        MethodInvocationTree cur = n;
        while (receiver(cur) instanceof MethodInvocationTree next && !Set.of("run", "executing").contains(methodName(cur))) {
          cur = next;
        }
        if (!Set.of("run", "executing").contains(methodName(cur)) || cur.getArguments().isEmpty()
            || !(cur.getArguments().get(0) instanceof LambdaExpressionTree l) || neverEnds(cu, l)) {
          return;
        }
        String stop = lastCallName(n.getArguments().get(0));
        if (stop == null || Set.of("println", "print", "printf", "log").contains(stop)) {
          return;
        }
        long lastBlock = -1, lastStop = -1;
        var sp = trees.getSourcePositions();
        var pos = new long[] {lastBlock, lastStop};
        new TreeScanner<Void, Void>() {
          @Override
          public Void visitMethodInvocation(MethodInvocationTree x, Void p) {
            long at = sp.getStartPosition(cu, x);
            if (receiver(x) != null && isType(cu, receiver(x), CORO)) {
              pos[0] = Math.max(pos[0], at);
            } else if (methodName(x).equals(stop)) {
              pos[1] = Math.max(pos[1], at);
            }
            return super.visitMethodInvocation(x, p);
          }
        }.scan(l.getBody(), null);
        if (pos[0] >= 0 && pos[1] < pos[0] && !(enclosingClass() != null && hasDefault.contains(enclosingClass()))) {
          add(Level.MUST, "收尾", cu, n, "whenCanceled 只在被取消時執行。命令自然結束時不會執行 " + stop + "，馬達會繼續轉",
              "在命令本體最後一行也呼叫 " + stop + "，兩邊都要有");
        }
      }

      Element enclosingClass() {
        for (TreePath p = getCurrentPath(); p != null; p = p.getParentPath()) {
          if (p.getLeaf() instanceof ClassTree) {
            return trees.getElement(p);
          }
        }
        return null;
      }

      static String lastCallName(ExpressionTree e) {
        if (e instanceof MemberReferenceTree r) {
          return r.getName().toString();
        }
        var hit = new String[1];
        new TreeScanner<Void, Void>() {
          @Override
          public Void visitMethodInvocation(MethodInvocationTree x, Void p) {
            hit[0] = methodName(x);
            return super.visitMethodInvocation(x, p);
          }
        }.scan(e, null);
        return hit[0];
      }
    }

    final class DefaultCommandScanner extends TreePathScanner<Void, Void> {
      final CompilationUnitTree cu;

      DefaultCommandScanner(CompilationUnitTree cu) {
        this.cu = cu;
      }

      @Override
      public Void visitMethodInvocation(MethodInvocationTree n, Void p) {
        if (methodName(n).equals("setDefaultCommand") && n.getArguments().size() == 1) {
          Element target = null;
          if (implicitThis(n)) {
            for (TreePath q = getCurrentPath(); q != null && target == null; q = q.getParentPath()) {
              if (q.getLeaf() instanceof ClassTree) {
                target = trees.getElement(q);
              }
            }
          } else if (trees.getTypeMirror(new TreePath(getCurrentPath(), receiver(n))) instanceof DeclaredType d) {
            target = d.asElement();
          }
          if (target != null) {
            boolean idle =
                n.getArguments().get(0) instanceof MethodInvocationTree c
                    && methodName(c).equals("idle")
                    && owner(element(cu, c)).equals(MECH);
            (idle ? idleDefault : hasDefault).add(target);
          }
        }
        return super.visitMethodInvocation(n, p);
      }
    }

    // ---- 整個專案層級

    void checkPackage(CompilationUnitTree cu) {
      Path src = project.root.resolve("src/main/java");
      Path file = pathOf(cu.getSourceFile());
      if (!Files.isDirectory(src) || !file.startsWith(src)) {
        return;
      }
      Path parent = src.relativize(file).getParent();
      String expected = parent == null ? "" : parent.toString().replace('\\', '/').replace('/', '.');
      String actual = cu.getPackageName() == null ? "" : cu.getPackageName().toString();
      if (!expected.equals(actual)) {
        push(Level.MUST, "套件", file, 1, "第一行是 package " + (actual.isEmpty() ? "（沒寫）" : actual) + "，但檔案放在 " + expected,
            "改成 package " + expected + ";，或把檔案移到對應資料夾");
      }
    }

    void checkMechanisms() {
      var calledPeriodic = new HashSet<Element>();
      for (var cu : units) {
        new TreePathScanner<Void, Void>() {
          @Override
          public Void visitMethodInvocation(MethodInvocationTree n, Void p) {
            if (methodName(n).equals("periodic") && n.getArguments().isEmpty()) {
              Element e = element(cu, n);
              if (e != null && e.getEnclosingElement() != null) {
                calledPeriodic.add(e.getEnclosingElement());
              }
            }
            return super.visitMethodInvocation(n, p);
          }

          @Override
          public Void visitMemberReference(MemberReferenceTree n, Void p) {
            if (n.getName().contentEquals("periodic")) {
              Element e = trees.getElement(getCurrentPath());
              if (e != null && e.getEnclosingElement() != null) {
                calledPeriodic.add(e.getEnclosingElement());
              }
            }
            return super.visitMemberReference(n, p);
          }
        }.scan(new TreePath(cu), null);
      }
      for (var e : classes.entrySet()) {
        Element el = e.getKey();
        ClassTree c = e.getValue();
        var cu = classUnits.get(el);
        if (el.getKind() == ElementKind.INTERFACE || el.getModifiers().contains(Modifier.ABSTRACT) || !isType(el.asType(), MECH)) {
          continue;
        }
        boolean output = false;
        for (var member : c.getMembers()) {
          if (member instanceof VariableTree v) {
            Element f = element(cu, v);
            if (f != null && isType(f.asType(), "org.wpilib.system.Timer")) {
              add(Level.TIP, "狀態機", cu, v, "機構裡放了 Timer，通常是 v2 的手寫計時",
                  "等待時間用 coroutine.wait(...)，等待條件用 coroutine.waitUntil(..., 逾時)");
            }
          } else if (member instanceof MethodTree mt
              && mt.getName().contentEquals("periodic")
              && mt.getParameters().isEmpty()
              && !calledPeriodic.contains(el)) {
            add(Level.ASK, "V2", cu, mt,
                c.getSimpleName() + " 寫了 periodic()，但 v3 的 Mechanism 沒有 periodic()，不會自動執行",
                "把需要定期執行的程式搬到 Robot.robotPeriodic() 呼叫，或改成命令；確定已由外部呼叫時加 // v3ok: 原因");
          }
        }
        var hit = new boolean[1];
        new TreeScanner<Void, Void>() {
          @Override
          public Void visitMethodInvocation(MethodInvocationTree x, Void p) {
            hit[0] |= receiver(x) != null && OUTPUT.contains(methodName(x));
            return super.visitMethodInvocation(x, p);
          }

          @Override
          public Void visitMemberReference(MemberReferenceTree x, Void p) {
            hit[0] |= OUTPUT.contains(x.getName().toString());
            return super.visitMemberReference(x, p);
          }
        }.scan(c, null);
        output = hit[0];
        boolean overridesIdle =
            c.getMembers().stream()
                .anyMatch(m -> m instanceof MethodTree t && t.getName().contentEquals("idle") && t.getParameters().isEmpty());
        if (output && !hasDefaultInHierarchy(el) && !(idleDefault.contains(el) && overridesIdle)) {
          add(Level.ASK, "預設指令", cu, c,
              c.getSimpleName() + (idleDefault.contains(el) ? " 的預設指令是內建 idle()，它只占住機構，不會停馬達" : " 沒有設定預設指令，命令結束後馬達會停在最後的輸出"),
              "寫一個 stop() 命令並在建構子 setDefaultCommand(stop());，重力機構改成維持位置。子機構由上層統一管理時，在 class 那行加 // v3ok: 原因");
        }
      }
    }

    boolean hasDefaultInHierarchy(Element el) {
      for (Element t = el; t instanceof TypeElement te; ) {
        if (hasDefault.contains(t)) {
          return true;
        }
        t = te.getSuperclass() instanceof DeclaredType d ? d.asElement() : null;
      }
      return false;
    }

    void checkScheduler() {
      var runs = new ArrayList<Map.Entry<CompilationUnitTree, Tree>>();
      for (var cu : units) {
        new TreePathScanner<Void, Void>() {
          @Override
          public Void visitMethodInvocation(MethodInvocationTree n, Void p) {
            if (methodName(n).equals("run") && owner(element(cu, n)).equals("org.wpilib.command3.Scheduler")) {
              runs.add(Map.entry(cu, n));
            }
            return super.visitMethodInvocation(n, p);
          }

          @Override
          public Void visitMemberReference(MemberReferenceTree n, Void p) {
            Element e = trees.getElement(getCurrentPath());
            if (n.getName().contentEquals("run") && owner(e).equals("org.wpilib.command3.Scheduler")) {
              runs.add(Map.entry(cu, n));
            }
            return super.visitMemberReference(n, p);
          }
        }.scan(new TreePath(cu), null);
      }
      for (int i = 1; i < runs.size(); i++) {
        add(Level.MUST, "排程器", runs.get(i).getKey(), runs.get(i).getValue(), "Scheduler.run() 出現第 " + (i + 1) + " 次，所有命令每個週期會跑多次",
            "整個專案只留 Robot.robotPeriodic() 裡的那一次");
      }
      if (runs.isEmpty()) {
        for (var e : classes.entrySet()) {
          if (isType(e.getKey().asType(), "org.wpilib.framework.RobotBase") && !e.getKey().getModifiers().contains(Modifier.ABSTRACT)) {
            add(Level.MUST, "排程器", classUnits.get(e.getKey()), e.getValue(), "沒有呼叫 Scheduler.run()，所有命令和按鍵都不會動",
                "在 robotPeriodic() 裡加 Scheduler.getDefault().run();");
          }
        }
      }
    }

    record NewSite(CompilationUnitTree cu, TreePath path, NewClassTree node, String where) {}

    void checkDuplicates() {
      var sites = new HashMap<String, List<NewSite>>();
      for (var cu : units) {
        new TreePathScanner<Void, Void>() {
          @Override
          public Void visitNewClass(NewClassTree n, Void p) {
            TypeMirror t = trees.getTypeMirror(getCurrentPath());
            if (n.getClassBody() == null && isType(t, MECH) && !usesLocalOrParam(cu, n.getArguments())) {
              String key = t + n.getArguments().toString();
              String here = pathOf(cu.getSourceFile()).getFileName() + " 第 " + cu.getLineMap().getLineNumber(trees.getSourcePositions().getStartPosition(cu, n)) + " 行";
              var list = sites.computeIfAbsent(key, k -> new ArrayList<>());
              var curPath = getCurrentPath();
              for (var prev : list) {
                if (prev.cu != cu || !mutuallyExclusive(prev.path, curPath)) {
                  add(Level.MUST, "重複建立", cu, n, "同一個機構建立了兩次（另一個在 " + prev.where + "），CAN ID 會衝突，而且兩個物件不會互斥",
                      "只在 Robot 裡 new 一次，其他地方從 robot 物件取用");
                  break;
                }
              }
              list.add(new NewSite(cu, curPath, n, here));
            }
            return super.visitNewClass(n, p);
          }
        }.scan(new TreePath(cu), null);
      }
    }

    boolean usesLocalOrParam(CompilationUnitTree cu, List<? extends ExpressionTree> args) {
      var hit = new boolean[1];
      for (var a : args) {
        new TreeScanner<Void, Void>() {
          @Override
          public Void visitIdentifier(IdentifierTree id, Void p) {
            Element e = element(cu, id);
            if (e != null && (e.getKind() == ElementKind.LOCAL_VARIABLE || e.getKind() == ElementKind.PARAMETER)) {
              hit[0] = true;
            }
            return super.visitIdentifier(id, p);
          }
        }.scan(a, null);
      }
      return hit[0];
    }

    static boolean mutuallyExclusive(TreePath a, TreePath b) {
      List<Tree> pa = pathList(a), pb = pathList(b);
      int common = 0;
      while (common < pa.size() && common < pb.size() && pa.get(common) == pb.get(common)) {
        common++;
      }
      if (common == 0 || common >= pa.size() || common >= pb.size()) {
        return false;
      }
      Tree lca = pa.get(common - 1);
      Tree ca = pa.get(common), cb = pb.get(common);
      if (lca instanceof IfTree it) {
        return (ca == it.getThenStatement() && cb == it.getElseStatement())
            || (cb == it.getThenStatement() && ca == it.getElseStatement());
      }
      if (lca instanceof ConditionalExpressionTree ct) {
        return (ca == ct.getTrueExpression() && cb == ct.getFalseExpression())
            || (cb == ct.getTrueExpression() && ca == ct.getFalseExpression());
      }
      if (lca instanceof SwitchTree sw && ca instanceof CaseTree caseA && cb instanceof CaseTree caseB && caseA != caseB) {
        int ia = sw.getCases().indexOf(caseA);
        int ib = sw.getCases().indexOf(caseB);
        if (ia >= 0 && ib >= 0) {
          int lo = Math.min(ia, ib), hi = Math.max(ia, ib);
          for (int i = lo; i < hi; i++) {
            CaseTree c = sw.getCases().get(i);
            if (c.getStatements() == null) {
              return true; // arrow case 絕不會 fall-through
            }
            var stmts = c.getStatements();
            if (!stmts.isEmpty()) {
              StatementTree last = stmts.get(stmts.size() - 1);
              if (last instanceof BreakTree || last instanceof ReturnTree || last instanceof ThrowTree) {
                return true;
              }
            }
          }
        }
      }
      return false;
    }

    static List<Tree> pathList(TreePath p) {
      var list = new ArrayList<Tree>();
      for (TreePath cur = p; cur != null; cur = cur.getParentPath()) {
        list.add(cur.getLeaf());
      }
      Collections.reverse(list);
      return list;
    }

    void checkOpModes() {
      for (var e : classes.entrySet()) {
        Element el = e.getKey();
        if (!isType(el.asType(), "org.wpilib.opmode.OpMode")) {
          continue;
        }
        var cu = classUnits.get(el);
        ClassTree c = e.getValue();
        boolean managesUnbind = unbinds(el);
        boolean definesUnbind = c.toString().contains("unbind");

        if (managesUnbind && !definesUnbind) {
          for (var m : c.getMembers()) {
            if (m instanceof MethodTree mt
                && mt.getName().contentEquals("close")
                && mt.getParameters().isEmpty()
                && mt.getBody() != null
                && !mt.getBody().toString().contains("super.close()")) {
              add(Level.ASK, "重複綁定", cu, mt,
                  "覆寫了 close() 卻沒有呼叫 super.close()，離開模式時按鍵綁定和預設指令不會解除",
                  "在 close() 裡加上 super.close();");
            }
          }
        }

        for (var m : c.getMembers()) {
          if (!(m instanceof MethodTree mt) || mt.getBody() == null) {
            continue;
          }
          String mName = mt.getName().toString();
          if (mName.toLowerCase().endsWith("periodic")
              || Set.of("teleopInit", "autonomousInit", "disabledInit", "start").contains(mName)) {
            continue; // 已由 checkBindingPlace 回報
          }
          if (!managesUnbind) {
            var hit = new Tree[1];
            new TreeScanner<Void, Void>() {
              @Override
              public Void visitLambdaExpression(LambdaExpressionTree n, Void p) {
                return isCoroutineLambda(cu, n) ? null : super.visitLambdaExpression(n, p);
              }

              @Override
              public Void visitMethodInvocation(MethodInvocationTree n, Void p) {
                if (hit[0] == null && BINDERS.contains(methodName(n)) && owner(element(cu, n)).equals(TRIG)) {
                  hit[0] = n;
                }
                return super.visitMethodInvocation(n, p);
              }
            }.scan(mt.getBody(), null);
            if (hit[0] != null) {
              add(Level.ASK, "重複綁定", cu, hit[0],
                  "Alpha 7 停用再啟用同一個模式時，舊綁定不會消失：一個按鍵會觸發兩次，toggle 會關不掉馬達",
                  "改成繼承 CommandOpMode（見 .frc-v3/templates），綁定寫成 on(按鍵).onTrue(...)");
            }
          } else if (!definesUnbind) {
            var registeredVars = collectOnRegisteredVars(cu, mt.getBody());
            new TreeScanner<Void, Void>() {
              @Override
              public Void visitLambdaExpression(LambdaExpressionTree n, Void p) {
                return isCoroutineLambda(cu, n) ? null : super.visitLambdaExpression(n, p);
              }

              @Override
              public Void visitMethodInvocation(MethodInvocationTree n, Void p) {
                String mn = methodName(n);
                String own = owner(element(cu, n));
                if (BINDERS.contains(mn)
                    && own.equals(TRIG)
                    && !registeredByOn(cu, receiver(n), registeredVars)) {
                  add(Level.ASK, "重複綁定", cu, n,
                      "這個按鍵綁定沒有經過 on(...) 登記（或把 debounce／and 寫在 on(...) 外面），停用再啟用時不會解除",
                      "把最終的 Trigger 包進 on(...)，例如 on(按鍵)." + mn + "(...)；蓄意全域綁定請加 // v3ok: 原因");
                }
                if (mn.equals("setDefaultCommand") && own.equals(MECH) && !implicitThis(n)) {
                  add(Level.ASK, "預設指令", cu, n,
                      "在 OpMode 裡直接呼叫機構的 setDefaultCommand()，切換到其他模式時不會還原原本的預設指令",
                      "改用 CommandOpMode 提供的 setDefaultCommand(機構, 命令)，關閉模式時會自動還原");
                }
                return super.visitMethodInvocation(n, p);
              }
            }.scan(mt.getBody(), null);
          }
        }
      }
    }

    boolean isCoroutineLambda(CompilationUnitTree cu, LambdaExpressionTree l) {
      for (var v : l.getParameters()) {
        Element e = element(cu, v);
        if (e != null && isType(e.asType(), CORO)) {
          return true;
        }
      }
      return false;
    }

    Set<Element> collectOnRegisteredVars(CompilationUnitTree cu, BlockTree body) {
      var vars = new HashSet<Element>();
      new TreeScanner<Void, Void>() {
        @Override
        public Void visitMethodInvocation(MethodInvocationTree n, Void p) {
          if (methodName(n).equals("on") && implicitThis(n) && n.getArguments().size() == 1) {
            Element e = element(cu, n.getArguments().get(0));
            if (e != null) {
              vars.add(e);
            }
          }
          return super.visitMethodInvocation(n, p);
        }
      }.scan(body, null);
      return vars;
    }

    boolean registeredByOn(CompilationUnitTree cu, ExpressionTree expr, Set<Element> registeredVars) {
      while (expr instanceof ParenthesizedTree p) {
        expr = p.getExpression();
      }
      if (expr instanceof MethodInvocationTree m) {
        String name = methodName(m);
        if (name.equals("on") && implicitThis(m)) {
          return true;
        }
        if (BINDERS.contains(name)) {
          return registeredByOn(cu, receiver(m), registeredVars);
        }
        return false;
      }
      if (expr instanceof IdentifierTree || expr instanceof MemberSelectTree) {
        Element el = element(cu, expr);
        if (el != null && registeredVars.contains(el)) {
          return true;
        }
        if (el != null && (el.getKind() == ElementKind.LOCAL_VARIABLE || el.getKind() == ElementKind.FIELD)) {
          TreePath p = trees.getPath(el);
          if (p != null && p.getLeaf() instanceof VariableTree v && v.getInitializer() != null) {
            return registeredByOn(p.getCompilationUnit(), v.getInitializer(), registeredVars);
          }
        }
      }
      return false;
    }

    boolean unbinds(Element type) {
      for (Element t = type; t instanceof TypeElement te && te.getSuperclass() != null; ) {
        ClassTree c = classes.get(t);
        if (c != null && c.toString().contains("unbind")) {
          return true;
        }
        t = te.getSuperclass() instanceof DeclaredType d ? d.asElement() : null;
        if (t == null) {
          return false;
        }
      }
      return false;
    }
  }

  // ------------------------------------------------------------------ 報告

  int report(int count) {
    findings.sort(Comparator.comparing((Finding f) -> f.level).thenComparing(f -> f.file.toString()).thenComparing(f -> f.line));
    OUT.println("FRC Commands v3 檢查（WPILib 2027.0.0-alpha-7，JDK " + Runtime.version().feature() + "），共 " + count + " 個 Java 檔");
    if (!project.vendorNotes.isEmpty()) {
      OUT.println("廠商函式庫：" + String.join("、", project.vendorNotes));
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
    if (!thirdPartyMissing.isEmpty()) {
      OUT.println("\n" + Level.SKIP.label);
      OUT.println("- 找不到這些廠商函式庫，相關程式沒有檢查：" + String.join("、", thirdPartyMissing) + "（略過 " + skippedErrors + " 個連鎖錯誤）");
      OUT.println("  補救：先執行一次 gradlew build 讓 Gradle 下載，或把 JAR 放進 .frc-v3/lib/vendor");
    }
    long must = findings.stream().filter(f -> f.level == Level.MUST).count();
    long ask = findings.stream().filter(f -> f.level == Level.ASK).count();
    long tip = findings.stream().filter(f -> f.level == Level.TIP).count();
    OUT.println("\n結論：必改 " + must + "、請確認 " + ask + "、提醒 " + tip
            + (thirdPartyMissing.isEmpty() ? "" : "，廠商部分未驗證"));
    OUT.println(must > 0
            ? "先修「必改」，每次只改出錯的那幾行，改完再執行一次。"
            : "這代表語法和已知的 v3 陷阱沒有問題。還沒驗證的：Gradle 正式建置、模擬、實機。");
    return must > 0 ? 1 : 0;
  }
}
