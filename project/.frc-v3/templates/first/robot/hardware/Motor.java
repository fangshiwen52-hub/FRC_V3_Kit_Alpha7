package first.robot.hardware;

/**
 * 馬達的共同介面。機構只認得這個介面，換 REV 或 CTRE 時只要換掉 Robot.java 裡 new 的那一行。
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

  double getVelocity();

  double getPosition();
}
