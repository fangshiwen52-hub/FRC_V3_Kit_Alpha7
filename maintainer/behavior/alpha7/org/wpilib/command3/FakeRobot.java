package org.wpilib.command3;

/** 測試用的假 Driver Station（Alpha 7 的介面）。 */
final class FakeRobot {
  static long mode = 0;
  static boolean enabled = true;

  static void install() {
    OpModeFetcher.setFetcher(
        new OpModeFetcher() {
          @Override
          long getOpModeId() {
            return mode;
          }

          @Override
          String getOpModeName() {
            return "" + mode;
          }
        });
  }
}
