package v3check;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.jar.JarFile;
import java.util.regex.*;
import java.util.stream.*;
import v3check.V3Check.Finding;
import v3check.V3Check.Level;

/**
 * 專案環境：判斷 WPILib 版本、挑選對應的官方 API、找出廠商 JAR。
 *
 * <p>原則：任何「沒辦法檢查」的情況都要記到 {@link #gaps}，報告會列出來，而且結束碼不會是 0。
 */
final class Project {
  static final String DEFAULT_VERSION = "2027.0.0-alpha-7";

  final Path root;
  final Path home;
  /** 專案寫的 WPILib 版本；讀不到時是 null。 */
  String wanted;
  /** 實際拿來比對的 API 版本。 */
  String version;
  final List<Path> apiJars = new ArrayList<>();
  final Set<Path> vendorJars = new LinkedHashSet<>();
  final Set<Path> transitiveJars = new LinkedHashSet<>();
  final List<String> vendorNotes = new ArrayList<>();
  final Set<String> vendordepNames = new LinkedHashSet<>();
  /** vendordeps 宣告的 Maven 群組，例如 com.revrobotics.frc。 */
  final Set<String> vendorGroups = new LinkedHashSet<>();
  final List<Finding> configFindings = new ArrayList<>();
  /** 用相近版本代替：名稱類的錯誤不一定是真的。 */
  boolean approximate;
  /** 沒檢查到的事：原因 → 補救方式。 */
  final Map<String, String> gaps = new LinkedHashMap<>();
  String gradleText = "";
  Path gradleFile;
  Path cache;

  Project(Path root, Path home, List<Path> extraLibs, String forced) throws IOException {
    this.root = root;
    this.home = home;
    String gradleHome = System.getenv("GRADLE_USER_HOME");
    cache =
        (gradleHome != null && !gradleHome.isBlank() ? Path.of(gradleHome) : Path.of(System.getProperty("user.home"), ".gradle"))
            .resolve("caches/modules-2/files-2.1");
    readGradle();
    if (forced != null) {
      wanted = forced;
    }
    pickApi();
    for (Path lib : extraLibs) {
      if (!Files.exists(lib)) {
        gaps.put("--lib 指定的 " + lib + " 不存在", "確認路徑");
      }
      addJars(lib);
    }
    addJars(home.resolve("lib/vendor"));
    loadVendordeps();
  }

  boolean alpha7() {
    return version.equals(DEFAULT_VERSION);
  }

  boolean beta() {
    return version.startsWith("2027.1") || version.matches("202[7-9]\\.[1-9].*");
  }

  /** 給報告看的短名稱。 */
  String versionName() {
    return alpha7() ? "Alpha 7" : version;
  }

  // ---------------------------------------------------------------- WPILib 版本

  void readGradle() throws IOException {
    for (String n : List.of("build.gradle", "build.gradle.kts")) {
      if (Files.exists(root.resolve(n))) {
        gradleFile = root.resolve(n);
        break;
      }
    }
    if (gradleFile == null) {
      gaps.put("找不到 build.gradle，沒有核對 WPILib 版本和廠商函式庫是否安裝", "在機器人專案根目錄執行，或加 --root 專案資料夾");
      return;
    }
    gradleText = stripComments(read(gradleFile));
    Matcher m = Pattern.compile("GradleRIO[\"']\\s*\\)?\\s*version\\s*\\(?\\s*[\"']([^\"']+)").matcher(gradleText);
    if (m.find()) {
      wanted = m.group(1);
    } else {
      gaps.put("build.gradle 裡讀不到 GradleRIO 版本，先當成 " + DEFAULT_VERSION + " 檢查", "確認版本後加 --wpilib 版本，例如 --wpilib " + DEFAULT_VERSION);
    }
  }

  static String read(Path f) throws IOException {
    return new String(Files.readAllBytes(f), StandardCharsets.UTF_8);
  }

  /** 去掉註解但保留換行，行號才不會跑掉；字串裡的 // 不算註解。 */
  static String stripComments(String s) {
    var b = new StringBuilder(s.length());
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if (c == '"' || c == '\'') {
        b.append(c);
        for (i++; i < s.length() && s.charAt(i) != c && s.charAt(i) != '\n'; i++) {
          b.append(s.charAt(i));
          if (s.charAt(i) == '\\' && i + 1 < s.length()) {
            b.append(s.charAt(++i));
          }
        }
        if (i < s.length()) {
          b.append(s.charAt(i));
        }
      } else if (s.startsWith("//", i)) {
        while (i + 1 < s.length() && s.charAt(i + 1) != '\n') {
          i++;
        }
      } else if (s.startsWith("/*", i)) {
        int end = s.indexOf("*/", i + 2);
        end = end < 0 ? s.length() : end + 2;
        s.substring(i, end).chars().filter(x -> x == '\n').forEach(x -> b.append('\n'));
        i = end - 1;
      } else {
        b.append(c);
      }
    }
    return b.toString();
  }

  int gradleLine(String needle) {
    int at = gradleText.indexOf(needle);
    return at < 0 ? 1 : 1 + (int) gradleText.substring(0, at).chars().filter(c -> c == '\n').count();
  }

  /** 工具包內附的 API：版本 → JAR。 */
  Map<String, Path> bundled() throws IOException {
    var out = new TreeMap<String, Path>();
    Path lib = home.resolve("lib");
    if (Files.isDirectory(lib)) {
      try (var s = Files.list(lib)) {
        s.forEach(p -> {
          Matcher m = Pattern.compile("wpilib-(.+)-api\\.jar").matcher(p.getFileName().toString());
          if (m.matches()) {
            out.put(m.group(1), p);
          }
        });
      }
    }
    return out;
  }

  void pickApi() throws IOException {
    var kits = bundled();
    String v = wanted == null ? DEFAULT_VERSION : wanted;
    if (v.matches("20(1\\d|2[0-6])\\..*")) {
      configFindings.add(new Finding(Level.MUST, "版本", gradleFile == null ? root : gradleFile, gradleLine(v),
          "這是 WPILib " + v + " 專案，沒有 Commands v3，也沒有 org.wpilib 套件",
          "先用官方匯入工具把專案轉成 2027，再使用這份工具"));
      v = DEFAULT_VERSION;
    }
    Path exact = kits.get(v);
    if (exact != null) {
      version = v;
      apiJars.add(exact);
      return;
    }
    // 2027.1-1.0-beta 與 1.1-beta 是同一份官方原始碼
    if (v.matches("2027\\.1-1\\.[01]-beta") && kits.containsKey("2027.1-1.1-beta")) {
      version = "2027.1-1.1-beta";
      apiJars.add(kits.get(version));
      return;
    }
    // 沒有內附：改用電腦上安裝的那一版
    var local = installed(v);
    if (!local.isEmpty()) {
      version = v;
      apiJars.addAll(local);
      vendorNotes.add("WPILib " + v + "（使用這台電腦安裝的版本）");
      return;
    }
    if (kits.isEmpty()) {
      V3Check.OUT.println("找不到 " + home.resolve("lib") + " 裡的 wpilib-*-api.jar，工具包不完整，請重新解壓縮。");
      System.exit(3);
    }
    approximate = true;
    String near = v.contains("alpha") ? DEFAULT_VERSION : kits.keySet().stream().filter(k -> k.contains("beta")).reduce((a, b) -> b).orElse(DEFAULT_VERSION);
    near = kits.containsKey(near) ? near : kits.keySet().iterator().next();
    version = near;
    apiJars.add(kits.get(near));
    gaps.put("專案用 WPILib " + v + "，工具包沒有這一版，電腦上也找不到。暫時用 " + near + " 比對，結果只能參考",
        "先執行一次 gradlew build 讓電腦下載 " + v + "，再重新檢查。不要為了通過檢查去更改專案版本");
  }

  /** 從 Gradle 快取與 WPILib 安裝資料夾找出某一版的全部官方 JAR。 */
  List<Path> installed(String v) throws IOException {
    var out = new LinkedHashMap<String, Path>();
    var roots = new ArrayList<Path>();
    roots.add(cache.resolve("org.wpilib"));
    for (Path r : mavenRoots()) {
      roots.add(r.resolve("org/wpilib"));
    }
    if (Files.isDirectory(cache)) {
      try (var s = Files.list(cache)) {
        s.filter(p -> p.getFileName().toString().startsWith("org.wpilib.")).forEach(roots::add);
      }
    }
    for (Path r : roots) {
      if (!Files.isDirectory(r)) {
        continue;
      }
      try (var s = Files.walk(r, 8)) {
        s.filter(p -> p.getFileName().toString().endsWith("-" + v + ".jar")).sorted().forEach(p -> out.putIfAbsent(p.getFileName().toString(), p));
      }
    }
    boolean v3 = false;
    boolean core = false;
    for (Path p : out.values()) {
      try (var jf = new JarFile(p.toFile())) {
        v3 |= jf.getEntry("org/wpilib/command3/Command.class") != null;
        core |= jf.getEntry("org/wpilib/framework/RobotBase.class") != null;
      }
    }
    if (!v3 || !core) {
      return List.of();
    }
    var list = new ArrayList<>(out.values());
    for (String g : List.of("us.hebi.quickbuf", "org.ejml")) { // 官方 API 會用到的外部型別
      if (Files.isDirectory(cache.resolve(g))) {
        try (var s = Files.walk(cache.resolve(g))) {
          s.filter(p -> p.toString().endsWith(".jar") && !p.toString().matches(".*-(sources|javadoc)\\.jar")).forEach(list::add);
        }
      }
    }
    return list;
  }

  List<Path> mavenRoots() throws IOException {
    var out = new LinkedHashSet<Path>();
    var bases = new ArrayList<Path>();
    bases.add(Path.of(System.getenv().getOrDefault("PUBLIC", "C:\\Users\\Public"), "wpilib"));
    bases.add(Path.of(System.getProperty("user.home"), "wpilib"));
    for (Path b : bases) {
      if (Files.isDirectory(b)) {
        try (var s = Files.list(b)) {
          s.map(p -> p.resolve("maven")).filter(Files::isDirectory).sorted(Comparator.reverseOrder()).forEach(out::add);
        }
      }
    }
    return List.copyOf(out);
  }

  // ---------------------------------------------------------------- 廠商函式庫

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

  String expectedVendorTag() {
    String v = wanted == null ? version : wanted;
    Matcher a = Pattern.compile("2027\\.0\\.0-alpha-(\\d+)").matcher(v);
    if (a.matches()) {
      return a.group(1).equals("8") ? "2027_alpha7" : "2027_alpha" + a.group(1); // 官方 Alpha 8 仍沿用 alpha7 標示
    }
    Matcher b = Pattern.compile("(202\\d\\.\\d+-\\d+)\\..*").matcher(v);
    return b.matches() ? b.group(1) : null;
  }

  void loadVendordeps() throws IOException {
    Path dir = root.resolve("vendordeps");
    List<Path> files = List.of();
    if (Files.isDirectory(dir)) {
      try (var s = Files.list(dir)) {
        files = s.filter(p -> p.toString().endsWith(".json")).sorted().toList();
      }
    }
    String tag = expectedVendorTag();
    boolean v3 = false;
    for (Path f : files) {
      Object j;
      try {
        j = Json.parse(read(f));
      } catch (IllegalArgumentException e) {
        configFindings.add(new Finding(Level.MUST, "版本", f, 1, f.getFileName() + " 不是正確的 JSON：" + e.getMessage(), "在 VS Code 重新安裝這個廠商函式庫，不要手動改檔案"));
        continue;
      }
      String name = Json.text(j, "name").isEmpty() ? f.getFileName().toString() : Json.text(j, "name");
      vendordepNames.add(name);
      var tags = new LinkedHashSet<String>();
      for (String k : List.of("wpilibVersion", "wpilibYear", "frcYear")) {
        if (!Json.text(j, k).isEmpty()) {
          tags.add(Json.text(j, k));
        }
      }
      Json.list(j, "wpilibYears").forEach(y -> tags.add(String.valueOf(y)));
      if (tag != null && !tags.contains(tag)) {
        configFindings.add(new Finding(Level.MUST, "版本", f, 1,
            name + " 是給 WPILib「" + (tags.isEmpty() ? "未標示" : String.join("、", tags)) + "」用的，專案是 " + tag,
            "在 VS Code 的 WPILib Vendor Dependencies 安裝標示 " + tag + " 的版本"));
      }
      String uuid = Json.text(j, "uuid");
      if (uuid.equals("111e20f7-815e-48f8-9dd6-e675ce75b266")) {
        configFindings.add(new Finding(Level.MUST, "V2", f, 1, "專案裝了 Commands v2 函式庫。官方規定不能跟 v3 同時安裝，而且 AI 誤用 v2 時會照樣編譯通過",
            "確定沒有程式使用 org.wpilib.command2 後，移除這個 vendordep，只留 CommandsV3.json"));
      }
      v3 |= uuid.equals("4decdc05-a056-46cf-9561-39449bbb0130");
      var found = new LinkedHashSet<String>();
      var missing = new LinkedHashSet<String>();
      boolean jackson = name.toLowerCase(Locale.ROOT).contains("pathplanner");
      for (Object d : Json.list(j, "javaDependencies")) {
        String g = Json.text(d, "groupId"), a = Json.text(d, "artifactId"), v = Json.text(d, "version");
        if (g.isEmpty() || a.isEmpty() || v.isEmpty()) {
          continue;
        }
        vendorGroups.add(g);
        if (v.equals("wpilib")) {
          continue; // Commands v2／v3 已含在官方 API 裡
        }
        Path jar = findJar(g, a, v);
        if (jar != null) {
          vendorJars.add(jar.toAbsolutePath().normalize());
          found.add(v);
        } else {
          missing.add(v);
        }
      }
      if (jackson) {
        addCachedJackson();
      }
      found.stream().filter(v -> !missing.contains(v)).forEach(v -> vendorNotes.add(name + " " + v));
      missing.forEach(v -> vendorNotes.add(name + " " + v + "（電腦上找不到 JAR）"));
    }
    if (gradleFile != null && !v3 && !gradleText.contains("commandsv3")) {
      configFindings.add(new Finding(Level.MUST, "版本", Files.isDirectory(dir) ? dir : gradleFile, 1,
          "vendordeps 裡沒有 Commands v3，gradlew build 會找不到 org.wpilib.command3",
          "在 VS Code 的 WPILib Vendor Dependencies 安裝 Commands v3"));
    }
  }

  void addCachedJackson() throws IOException {
    for (String artifact : List.of("jackson-core", "jackson-databind", "jackson-annotations")) {
      Path dir = cache.resolve("com.fasterxml.jackson.core").resolve(artifact);
      if (!Files.isDirectory(dir)) {
        continue;
      }
      try (var s = Files.walk(dir, 3)) {
        s.filter(p -> p.getFileName().toString().startsWith(artifact + "-") && p.toString().endsWith(".jar"))
            .filter(p -> !p.toString().matches(".*-(sources|javadoc)\\.jar"))
            .max(Comparator.comparing((Path p) -> p.getFileName().toString(), Project::compareVersions))
            .map(p -> p.toAbsolutePath().normalize())
            .ifPresent(transitiveJars::add);
      }
    }
  }

  /** 2.19 要大於 2.9，所以數字段落用數值比較。 */
  static int compareVersions(String a, String b) {
    String[] x = a.split("(?<=\\d)(?=\\D)|(?<=\\D)(?=\\d)"), y = b.split("(?<=\\d)(?=\\D)|(?<=\\D)(?=\\d)");
    for (int i = 0; i < Math.min(x.length, y.length); i++) {
      boolean n = x[i].matches("\\d{1,9}") && y[i].matches("\\d{1,9}");
      int c = n ? Integer.compare(Integer.parseInt(x[i]), Integer.parseInt(y[i])) : x[i].compareTo(y[i]);
      if (c != 0) {
        return c;
      }
    }
    return Integer.compare(x.length, y.length);
  }

  Path findJar(String g, String a, String v) throws IOException {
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

  String classpath() {
    return Stream.of(apiJars.stream(), vendorJars.stream(), transitiveJars.stream())
        .flatMap(s -> s)
        .map(Path::toString)
        .collect(Collectors.joining(File.pathSeparator));
  }

  /** 註解處理器產生的程式（AdvantageKit @AutoLog、Epilogue 等），要先建置過才有。 */
  Path generated() {
    Path p = root.resolve("build/generated/sources/annotationProcessor/java/main");
    return Files.isDirectory(p) ? p : null;
  }

  List<Path> sources() throws IOException {
    Path src = root.resolve("src/main/java");
    boolean std = Files.isDirectory(src);
    Path base = std ? src : root;
    if (std) {
      long other;
      try (var s = Files.walk(root.resolve("src/main"))) {
        other = s.filter(p -> p.toString().matches(".*\\.(kt|scala|groovy|cpp|py)")).count();
      }
      if (other > 0) {
        gaps.put("src/main 裡有 " + other + " 個不是 Java 的程式檔（Kotlin 等），這個工具看不懂", "這些檔案要自己檢查");
      }
    }
    try (var s = Files.walk(base)) {
      return s.filter(p -> p.toString().endsWith(".java"))
          .filter(p -> {
            String rel = base.relativize(p).toString().replace('\\', '/');
            return std || !(rel.startsWith(".") || rel.contains("/.") || rel.startsWith("build/") || rel.contains("/build/") || rel.contains("src/test/"));
          })
          .sorted()
          .toList();
    }
  }
}
