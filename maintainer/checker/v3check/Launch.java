package v3check;

import java.io.PrintStream;

/** 用舊版位元組碼編譯，Java 太舊時才能印出看得懂的訊息。 */
public final class Launch {
  public static void main(String[] args) throws Exception {
    String v = System.getProperty("java.specification.version");
    if (v.startsWith("1.") || Integer.parseInt(v) < 25) {
      new PrintStream(System.out, true, "UTF-8").println("需要 JDK 25，目前是 Java " + v + "。WPILib 2027 Alpha 7 內建的在 C:\\Users\\Public\\wpilib\\2027_alpha7\\jdk，請確認已安裝。");
      System.exit(3);
    }
    Class.forName("v3check.V3Check").getMethod("main", String[].class).invoke(null, (Object) args);
  }
}
