package org.wpilib.command3;

import org.wpilib.hardware.hal.RobotMode;

/** 測試用的假 Driver Station（Alpha 8 與 Beta 的介面）。 */
final class FakeRobot {
  static long mode = 0;
  static boolean enabled = true;

  static void install() {
    RobotStateFetcher.setFetcher(
        new RobotStateFetcher() {
          @Override
          long getOpModeId() {
            return mode;
          }

          @Override
          String getOpModeName() {
            return "" + mode;
          }

          @Override
          RobotMode getRobotMode() {
            return RobotMode.TELEOPERATED;
          }

          @Override
          boolean isEnabled() {
            return enabled;
          }
        });
  }
}
