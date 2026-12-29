package v3check;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * {@code check install 機器人專案}：把工具包裝進專案，或更新舊版。
 *
 * <p>只動三樣東西：{@code .frc-v3} 資料夾（保留自己放的廠商 JAR）、AI 規則檔（原本就有內容的話，只在最前面加一段有標記的規則，其他內容不動）、
 * 不碰任何 Java 程式。舊的 {@code .frc-v3} 會先改名備份。
 */
final class Install {
  static final String BEGIN = "<!-- frc-v3 規則開始（由工具包產生，更新時會整段換掉） -->";
  static final String END = "<!-- frc-v3 規則結束 -->";
  static final List<String> RULES = List.of("CLAUDE.md", "AGENTS.md", "GEMINI.md", ".github/copilot-instructions.md", ".cursor/rules/frc-v3.mdc");

  static int run(Path home, List<String> args) throws IOException {
    if (args.isEmpty()) {
      V3Check.OUT.println("用法：check install 機器人專案資料夾 [claude|agents|gemini|copilot|cursor ...]（省略 AI 名稱就全部安裝）");
      return 3;
    }
    Path target = Path.of(args.get(0)).toAbsolutePath().normalize();
    if (!Files.exists(target.resolve("build.gradle")) && !Files.exists(target.resolve("build.gradle.kts"))) {
      V3Check.OUT.println(target + " 裡沒有 build.gradle，看起來不是機器人專案，沒有安裝。");
      return 3;
    }
    Path kit = home.getParent();
    if (kit == null || target.equals(kit.toAbsolutePath().normalize())) {
      V3Check.OUT.println("請從工具包的 project 資料夾執行安裝，目標是另外的機器人專案。");
      return 3;
    }
    var want = args.subList(1, args.size()).stream().map(s -> s.toLowerCase(Locale.ROOT)).toList();
    List<String> picked = RULES.stream().filter(r -> want.isEmpty() || want.stream().anyMatch(w -> r.toLowerCase(Locale.ROOT).contains(w))).toList();
    if (picked.isEmpty()) {
      V3Check.OUT.println("看不懂 AI 名稱：" + String.join("、", want));
      return 3;
    }
    Path dest = target.resolve(".frc-v3");
    Path backup = null;
    if (Files.exists(dest)) {
      backup = target.resolve(".frc-v3-舊版備份");
      for (int i = 2; Files.exists(backup); i++) {
        backup = target.resolve(".frc-v3-舊版備份" + i);
      }
      Files.move(dest, backup);
    }
    if (backup != null && want.isEmpty()) { // 更新時沒指定 AI，就只更新已經在用的規則檔
      var using = RULES.stream().filter(r -> Files.exists(target.resolve(r))).toList();
      picked = using.isEmpty() ? picked : using;
    }
    copy(home, dest);
    if (backup != null && Files.isDirectory(backup.resolve("lib/vendor"))) {
      copy(backup.resolve("lib/vendor"), dest.resolve("lib/vendor"));
    }
    for (String r : picked) {
      Path from = kit.resolve(r), to = target.resolve(r);
      if (!Files.exists(from)) {
        continue;
      }
      Files.createDirectories(to.getParent());
      String ours = Files.readString(from).strip();
      if (r.endsWith(".mdc") || !Files.exists(to)) {
        Files.writeString(to, r.endsWith(".mdc") ? ours + "\n" : BEGIN + "\n" + ours + "\n" + END + "\n");
        V3Check.OUT.println("已寫入 " + r);
        continue;
      }
      String old = new String(Files.readAllBytes(to), StandardCharsets.UTF_8);
      int a = old.indexOf(BEGIN), b = old.indexOf(END);
      String block = BEGIN + "\n" + ours + "\n" + END;
      if (a >= 0 && b > a) {
        Files.writeString(to, old.substring(0, a) + block + old.substring(b + END.length()));
        V3Check.OUT.println("已更新 " + r + "（只換工具包那一段）");
      } else if (old.strip().equals(ours) || old.strip().startsWith("# FRC 機器人專案規則（WPILib 2027")) {
        Files.writeString(to, block + "\n");
        V3Check.OUT.println("已更新 " + r);
      } else {
        Files.writeString(to, block + "\n\n" + old);
        V3Check.OUT.println("已把規則加在 " + r + " 最前面，原本的內容保留在後面。請看一下有沒有互相矛盾的舊規則（例如 v2 範例）");
      }
    }
    V3Check.OUT.println("\n安裝完成（工具包 " + V3Check.kitVersion(home) + "）。" + (backup == null ? "" : "舊版在 " + backup.getFileName() + "，確認沒問題後可以刪掉。"));
    V3Check.OUT.println("接著在專案的終端機執行：Windows 用 .frc-v3\\check.bat，Mac／Linux 用 sh .frc-v3/check.sh");
    return 0;
  }

  static void copy(Path from, Path to) throws IOException {
    try (var s = Files.walk(from)) {
      for (Path p : s.toList()) {
        Path q = to.resolve(from.relativize(p).toString());
        if (Files.isDirectory(p)) {
          Files.createDirectories(q);
        } else {
          Files.copy(p, q, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
        }
      }
    }
  }

  private Install() {}
}
