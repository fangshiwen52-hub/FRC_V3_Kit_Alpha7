#!/bin/bash
# 重新產生 .frc-v3/v3check.jar。需要 JDK 25。
# 用法：build.sh [官方 javacPlugin 編譯後的目錄]（省略時沿用現有 JAR 內的副本）
set -e
cd "$(dirname "$0")"
O=$(mktemp -d)
trap 'rm -rf "$O" "$O.mf"' EXIT
if [ -n "$1" ]; then
  P="$1"
  cp -r "$P"/org "$O"/
else
  (cd "$O" && jar xf "$(cd .. && pwd)/project/.frc-v3/v3check.jar" org)
  P="$O"
fi
javac --add-exports jdk.compiler/com.sun.tools.javac.tree=ALL-UNNAMED -encoding UTF-8 -cp "$P" -d "$O" checker/v3check/{V3Check,Names,ApiLookup}.java
javac --release 8 -Xlint:-options -encoding UTF-8 -d "$O" checker/v3check/Launch.java
printf 'Main-Class: v3check.Launch\nAdd-Exports: jdk.compiler/com.sun.tools.javac.tree\n' > "$O.mf"
jar cfm ../project/.frc-v3/v3check.jar "$O.mf" -C "$O" .
