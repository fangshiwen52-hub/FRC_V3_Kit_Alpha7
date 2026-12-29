package v3check;

import java.util.*;

/** 夠用的 JSON 讀取器，用來讀 vendordeps/*.json（官方允許註解與結尾逗號，所以這裡也容許）。 */
final class Json {
  private final String s;
  private int i = 0;

  private Json(String s) {
    this.s = s;
  }

  /** 回傳 Map、List、String、Double、Boolean 或 null；格式錯誤時丟 IllegalArgumentException。 */
  static Object parse(String text) {
    var j = new Json(text.startsWith("\uFEFF") ? text.substring(1) : text);
    Object v = j.value();
    j.space();
    if (j.i < j.s.length()) {
      throw j.bad();
    }
    return v;
  }

  static String text(Object map, String key) {
    return map instanceof Map<?, ?> m && m.get(key) instanceof String t ? t : "";
  }

  static List<?> list(Object map, String key) {
    return map instanceof Map<?, ?> m && m.get(key) instanceof List<?> l ? l : List.of();
  }

  private IllegalArgumentException bad() {
    return new IllegalArgumentException("第 " + (1 + s.substring(0, Math.min(i, s.length())).chars().filter(c -> c == '\n').count()) + " 行附近格式錯誤");
  }

  private void space() {
    while (i < s.length()) {
      char c = s.charAt(i);
      if (Character.isWhitespace(c)) {
        i++;
      } else if (s.startsWith("//", i)) {
        int n = s.indexOf('\n', i);
        i = n < 0 ? s.length() : n;
      } else if (s.startsWith("/*", i)) {
        int n = s.indexOf("*/", i);
        i = n < 0 ? s.length() : n + 2;
      } else {
        return;
      }
    }
  }

  private Object value() {
    space();
    if (i >= s.length()) {
      throw bad();
    }
    char c = s.charAt(i);
    if (c == '{') {
      i++;
      var m = new LinkedHashMap<String, Object>();
      for (space(); i < s.length() && s.charAt(i) != '}'; space()) {
        if (!(value() instanceof String k)) {
          throw bad();
        }
        space();
        if (i >= s.length() || s.charAt(i++) != ':') {
          throw bad();
        }
        m.put(k, value());
        comma('}');
      }
      close();
      return m;
    }
    if (c == '[') {
      i++;
      var l = new ArrayList<Object>();
      for (space(); i < s.length() && s.charAt(i) != ']'; space()) {
        l.add(value());
        comma(']');
      }
      close();
      return l;
    }
    if (c == '"') {
      return string();
    }
    int from = i;
    while (i < s.length() && "+-.0123456789eEtrufalsn".indexOf(s.charAt(i)) >= 0) {
      i++;
    }
    String w = s.substring(from, i);
    return switch (w) {
      case "true" -> true;
      case "false" -> false;
      case "null" -> null;
      default -> {
        try {
          yield Double.valueOf(w);
        } catch (NumberFormatException e) {
          throw bad();
        }
      }
    };
  }

  private void comma(char end) {
    space();
    if (i < s.length() && s.charAt(i) == ',') {
      i++;
    } else if (i >= s.length() || s.charAt(i) != end) {
      throw bad();
    }
  }

  private void close() {
    if (i >= s.length()) {
      throw bad();
    }
    i++;
  }

  private String string() {
    var b = new StringBuilder();
    for (i++; i < s.length(); i++) {
      char c = s.charAt(i);
      if (c == '"') {
        i++;
        return b.toString();
      }
      if (c == '\\' && i + 1 < s.length()) {
        char n = s.charAt(++i);
        switch (n) {
          case 'n' -> b.append('\n');
          case 't' -> b.append('\t');
          case 'u' -> {
            if (i + 4 >= s.length()) {
              throw bad();
            }
            b.append((char) Integer.parseInt(s.substring(i + 1, i + 5), 16));
            i += 4;
          }
          default -> b.append(n);
        }
      } else {
        b.append(c);
      }
    }
    throw bad();
  }
}
