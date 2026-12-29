package v3check;

import com.sun.source.util.JavacTask;
import java.io.Writer;
import java.util.*;
import java.util.stream.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.tools.*;

/**
 * 官方與廠商 API 即時查詢工具（對應 {@code check api 類別名稱 [方法關鍵字]}）。
 *
 * <p>檔案用途：直接從官方 API JAR 與專案已載入的廠商 JAR 讀取真實的建構子、列舉常數與公開方法簽名，
 * 讓隊員與 AI 在不確定方法名稱或參數型別時可以直接查證，不要靠記憶猜測。
 */
final class ApiLookup {
  final Project project;

  ApiLookup(Project project) {
    this.project = project;
  }

  static JavacTask task(Project project) {
    var c = ToolProvider.getSystemJavaCompiler();
    return (JavacTask)
        c.getTask(Writer.nullWriter(), null, d -> {}, List.of("-proc:none", "-parameters", "-classpath", project.classpath()),
            List.of("java.lang.Object"), null);
  }

  int run(List<String> args) throws Exception {
    if (args.isEmpty()) {
      V3Check.OUT.println("用法：check api 類別名稱 [方法關鍵字]，例如 check api CommandGamepad trigger");
      return 3;
    }
    var names = Names.load(project);
    String want = args.get(0);
    String simple = want.substring(want.lastIndexOf('.') + 1);
    var types = names.allTypes(simple).stream().filter(t -> !want.contains(".") || t.equals(want)).toList();
    var v3Types = types.stream().filter(t -> !t.contains(".command2.")).toList();
    if (!types.isEmpty() && v3Types.isEmpty()) {
      String how = names.v2Class(simple);
      V3Check.OUT.println(want + " 是 Commands v2 的類別，禁止使用。");
      V3Check.OUT.println("v3 做法：" + (how == null ? "先用 check api Command、check api Mechanism、check api Coroutine 查對應方法" : how));
      return 1;
    }
    types = v3Types;
    if (types.isEmpty()) {
      var probe = task(project);
      probe.analyze();
      if (isUnit(probe, simple)) {
        V3Check.OUT.println("import static org.wpilib.units.Units." + simple + ";\n  用法：" + simple + ".of(數字)，取出數值用 .in(" + simple + ")");
        return 0;
      }
      V3Check.OUT.println("WPILib " + project.version + " 和已載入的廠商函式庫沒有叫做 " + want + " 的類別。");
      String v2 = names.v2Class(simple);
      if (v2 != null) {
        V3Check.OUT.println("這是舊寫法，改用：" + v2);
      }
      var near = names.simpleNames().stream().map(n -> Map.entry(n, Names.score(simple, n))).filter(e -> e.getValue() > 0.55)
          .sorted((a, b) -> Double.compare(b.getValue(), a.getValue())).limit(6).map(Map.Entry::getKey).toList();
      if (!near.isEmpty()) {
        V3Check.OUT.println("相近的類別：" + String.join("、", near));
      }
      // 也許問的是方法名稱
      var t = task(project);
      t.analyze();
      for (String core : List.of(V3Check.CMD, V3Check.CORO, V3Check.MECH, V3Check.TRIG, "org.wpilib.command3.Scheduler", "org.wpilib.command3.button.CommandGamepad")) {
        var e = t.getElements().getTypeElement(core);
        members(t, e).stream().filter(m -> Names.bare(m).equalsIgnoreCase(simple)).forEach(m -> V3Check.OUT.println("方法在 " + core + "：" + m));
      }
      return 1;
    }
    var t = task(project);
    t.analyze();
    for (String type : types) {
      TypeElement e = t.getElements().getTypeElement(type);
      if (e == null || !e.getModifiers().contains(Modifier.PUBLIC)) {
        continue;
      }
      V3Check.OUT.println("import " + type + ";");
      for (var c : e.getEnclosedElements()) {
        if (c.getKind() == ElementKind.CONSTRUCTOR && c.getModifiers().contains(Modifier.PUBLIC)) {
          V3Check.OUT.println("  new " + V3Check.signature((ExecutableElement) c, e.getSimpleName().toString()));
        }
        if (c.getKind() == ElementKind.ENUM_CONSTANT) {
          V3Check.OUT.println("  " + c.getSimpleName());
        }
      }
      String key = args.size() > 1 ? args.get(1).toLowerCase() : "";
      for (Element f : t.getElements().getAllMembers(e)) {
        if (f.getKind() == ElementKind.FIELD && f.getModifiers().contains(Modifier.PUBLIC) && f.getSimpleName().toString().toLowerCase().contains(key)) {
          V3Check.OUT.println("  欄位 " + (f.getModifiers().contains(Modifier.STATIC) ? "static " : "") + V3Check.simplify(f.asType().toString()) + " " + f.getSimpleName());
        }
      }
      members(t, e).stream().filter(m -> Names.bare(m).toLowerCase().contains(key)).filter(m -> !m.contains("EventLoop loop")).forEach(m -> V3Check.OUT.println("  " + m));
    }
    return 0;
  }

  static boolean isUnit(JavacTask task, String name) {
    var units = task.getElements().getTypeElement("org.wpilib.units.Units");
    return units != null && units.getEnclosedElements().stream()
        .anyMatch(e -> e.getKind() == ElementKind.FIELD && e.getSimpleName().contentEquals(name));
  }

  static List<String> members(JavacTask task, TypeElement t) {
    var out = new LinkedHashSet<String>();
    var decl = t.asType() instanceof DeclaredType d ? d : null;
    for (Element m : task.getElements().getAllMembers(t)) {
      if (!m.getModifiers().contains(Modifier.PUBLIC) || m.getEnclosingElement().toString().equals("java.lang.Object")) {
        continue;
      }
      if (m instanceof ExecutableElement x && m.getKind() == ElementKind.METHOD) {
        TypeMirror ret = x.getReturnType();
        if (decl != null && task.getTypes().asMemberOf(decl, x) instanceof ExecutableType et) {
          ret = et.getReturnType();
        }
        out.add((m.getModifiers().contains(Modifier.STATIC) ? "static " : "")
            + V3Check.simplify(ret.toString()) + " " + V3Check.signature(x, x.getSimpleName().toString()));
      }
    }
    return out.stream().sorted(Comparator.comparing(Names::bare)).toList();
  }
}
