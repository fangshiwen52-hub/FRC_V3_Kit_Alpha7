package fuzz.rt;

import org.wpilib.command3.Scheduler;

/** 隨機程式的執行環境：假馬達、假感測器，以及「走到哪裡」的記號。 */
public final class Env {
  public static Scheduler s = Scheduler.getDefault();
  public static long tick;
  public static int reached;
  public static boolean left;
  private static long asks;
  private static long askedAt = -1;

  /** 執行到第 n 段。 */
  public static void mark(int n) {
    reached = Math.max(reached, n);
  }

  /** 程式自己決定提早離開，後面沒走到是正常的。 */
  public static void leave() {
    left = true;
  }

  /** 同一個週期裡問太多次，代表卡在迴圈裡出不來。 */
  static void spinGuard() {
    if (askedAt != tick) {
      askedAt = tick;
      asks = 0;
    }
    if (++asks > 20000) {
      throw new Frozen();
    }
  }

  public static final class Frozen extends Error {}

  private Env() {}
}
