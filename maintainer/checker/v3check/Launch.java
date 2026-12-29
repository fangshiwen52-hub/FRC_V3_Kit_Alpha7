package v3check;

import java.io.PrintStream;

/**
 * {@code v3check.jar} 的啟動入口（刻意以 Java 8 位元組碼編譯）。
 *
 * <p>檔案用途：如果使用者誤用舊版 Java（小於 JDK 25）執行 JAR，這個類別仍能正常載入並印出清楚的中文提醒，
 * 告訴使用者去哪裡找 WPILib 內建的 JDK 25，而不是直接噴出難懂的 {@code UnsupportedClassVersionError}。
 */
public final class Launch {
  public static void main(String[] args) throws Exception {
    String v = System.getProperty("java.specification.version");
    if (v.startsWith("1.") || Integer.parseInt(v) < 25) {
      new PrintStream(System.out, true, "UTF-8").println("需要 JDK 25，目前是 Java " + v + "，這次沒有檢查。\nWPILib 2027 安裝時就有附：Windows 在 C:\\Users\\Public\\wpilib\\年份\\jdk，Mac／Linux 在 ~/wpilib/年份/jdk。\n請用 .frc-v3 裡的 check.bat 或 check.sh 執行，它們會自動找；裝在別的地方就把 JAVA_HOME 設成那個 jdk 資料夾。");
      System.exit(3);
    }
    Class.forName("v3check.V3Check").getMethod("main", String[].class).invoke(null, (Object) args);
  }
}
