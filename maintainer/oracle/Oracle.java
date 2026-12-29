package org.wpilib.command3;

import fuzz.rt.*;
import java.lang.reflect.*;
import java.util.*;
import org.wpilib.system.RobotController;

/**
 * 考官：用官方排程器實際執行隨機程式，判斷它有沒有出事。完全不看檢查器的規則。
 *
 * <p>輸出每題一行：題號、分號分隔的事故（沒有事故就是 ok）。
 */
public final class Oracle {
  static long now = 0;

  public static void main(String[] a) throws Exception {
    FakeRobot.install();
    RobotController.setTimeSource(() -> now);
    int from = Integer.parseInt(a[0]), to = Integer.parseInt(a[1]);
    for (int i = from; i < to; i++) {
      String id = String.format("p%05d", i);
      System.out.println(id + "\t" + String.join(";", run(id)));
    }
    System.exit(0);
  }

  static Set<String> run(String id) throws Exception {
    var bad = new TreeSet<String>();
    Env.s = Scheduler.createIndependentScheduler();
    Env.reached = 0;
    Env.left = false;
    var mounts = new HashMap<Command, Integer>();
    Env.s.addEventListener(
        e -> {
          if (e instanceof SchedulerEvent.Mounted m) {
            mounts.merge(m.command(), 1, Integer::sum);
          } else if (e instanceof SchedulerEvent.Interrupted x && !x.command().name().matches("halt|.*[Ii]dle.*") && mounts.getOrDefault(x.command(), 0) <= 1) {
            bad.add("剛啟動就被取代");
          }
        });
    var motors = new ArrayList<Motor>();
    try {
      var mechs = new Object[3];
      for (int k = 0; k < 3; k++) {
        Class<?> c = Class.forName("fuzz." + id + ".M" + k);
        mechs[k] = c.getConstructor().newInstance();
        motors.add((Motor) c.getField("motor").get(mechs[k]));
      }
      Class<?> flow = Class.forName("fuzz." + id + ".Flow");
      int total = flow.getField("STEPS").getInt(null);
      tick(motors, 3, bad, null);
      Method make = Arrays.stream(flow.getMethods()).filter(m -> m.getName().equals("main")).findFirst().orElseThrow();
      Command cmd = (Command) make.invoke(null, mechs);
      Env.s.schedule(cmd);
      tick(motors, 1500, bad, cmd);
      if (Env.reached < total && !Env.left) {
        bad.add("後面的程式跑不到");
      }
      if (motors.stream().anyMatch(m -> m.overwritten > 3)) {
        bad.add("輸出被蓋掉");
      }
      motors.forEach(m -> m.want = 0);
      Env.s.cancel(cmd);
      tick(motors, 4, bad, null);
      if (motors.stream().anyMatch(m -> m.output != 0)) {
        bad.add("結束後馬達還在轉");
      }
    } catch (InvocationTargetException e) {
      bad.add(name(e.getCause()));
    } catch (Env.Frozen | RuntimeException e) {
      bad.add(name(e));
    }
    if (bad.isEmpty()) {
      bad.add("ok");
    }
    return bad;
  }

  static String name(Throwable e) {
    for (Throwable t = e; t != null; t = t.getCause()) {
      if (t instanceof Env.Frozen) {
        return "整台卡死";
      }
    }
    return "丟例外";
  }

  static void tick(List<Motor> motors, int n, Set<String> bad, Command flow) {
    for (int i = 0; i < n; i++) {
      Env.tick++;
      Env.s.run();
      motors.forEach(Motor::step);
      now += 20_000_000L;
      if (flow != null && !Env.s.isRunning(flow) && i > 5) {
        break;
      }
    }
  }

  private Oracle() {}
}
