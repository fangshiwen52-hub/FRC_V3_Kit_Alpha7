package fuzz.rt;

/** 假馬達：持續有輸出 15 個週期之後，ready() 才會是 true（像飛輪到速）。 */
public final class Motor {
  public double output;
  /** 流程直接要求的輸出；跟實際輸出不同，代表被別的命令蓋掉了。 */
  public double want;
  public int overwritten;
  private int warm;

  public void setVoltage(double v) {
    Env.spinGuard();
    output = v;
  }

  public void stop() {
    output = 0;
  }

  public boolean ready() {
    Env.spinGuard();
    return warm >= 15;
  }

  public void step() {
    warm = output != 0 ? warm + 1 : 0;
    overwritten += want != 0 && output != want ? 1 : 0;
  }
}
