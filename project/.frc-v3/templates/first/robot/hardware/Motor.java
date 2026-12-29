package first.robot.hardware;

/**
 * 馬達的共同介面。機構只認得這個介面，換 REV 或 CTRE 時機構程式不用動，只要改 Robot.java 裡 new 的那一行。
 *
 * <p>但 kP、kV 要重新調：兩家的單位不同，數值不能直接沿用。
 *
 * <p>單位固定：電壓用伏特、轉速用「每秒轉數」、位置用「轉數」，都以馬達軸為準（未含齒輪比）。
 */
public interface Motor {
  void setVoltage(double volts);

  /** 閉迴路轉速控制，單位：每秒轉數。 */
  void setVelocity(double rotationsPerSecond);

  /** 閉迴路位置控制，單位：轉數。 */
  void setPosition(double rotations);

  /** 停止輸出。會不會煞車由馬達設定（Brake／Coast）決定。 */
  void stop();

  /** 讀不到感測器時回傳 NaN。NaN 跟任何數字比較都是 false，所以不會被誤判成「已到速」。 */
  double getVelocity();

  /** 讀不到感測器時回傳 NaN。 */
  double getPosition();
}
