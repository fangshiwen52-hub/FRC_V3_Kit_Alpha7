#!/bin/sh
# 自動找 JDK 25。用法：.frc-v3/check.sh 或 .frc-v3/check.sh api CommandGamepad
D=$(cd "$(dirname "$0")" && pwd)
W=$(cygpath -u "$PUBLIC" 2>/dev/null || true)
for J in \
  ${W:+"$W/wpilib/2027_alpha7/jdk"} \
  "$HOME/wpilib/2027_alpha7/jdk" \
  "$JAVA_HOME" \
  /Library/Java/JavaVirtualMachines/*25*/Contents/Home \
  /opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home \
  /usr/local/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home \
  /usr/lib/jvm/java-25-openjdk-* \
  /usr/lib/jvm/*25*; do
  if [ -n "$J" ] && [ -x "$J/bin/javac" ] && "$J/bin/javac" -version 2>&1 | grep -q 'javac 25'; then
    exec "$J/bin/java" -jar "$D/v3check.jar" "$@"
  fi
done
exec java -jar "$D/v3check.jar" "$@"
