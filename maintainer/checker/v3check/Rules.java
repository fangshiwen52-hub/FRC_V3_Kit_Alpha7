package v3check;

import static v3check.V3Check.*;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.nio.file.*;
import java.util.*;
import java.util.stream.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;

/**
 * v3 架構規則：編譯會過，但機器人會出事的寫法。
 *
 * <p>核心概念是「機構的身分」：把 {@code this}、{@code robot.arm}、參數、區域變數都換算成同一種鍵值，
 * 才能判斷兩個命令是不是在搶同一個機構，而不是只比對程式碼的字面。
 */
final class Rules {
  /** 某個變數被指定的值，以及它出現在哪個檔案。 */
  record Val(CompilationUnitTree cu, ExpressionTree expr) {}

  /** 命令本體。 */
  record Body(CompilationUnitTree cu, Tree tree) {}

  /**
   * 一個命令的性質。
   *
   * @param never 永遠不會自己結束
   * @param known req 是完整的（看得懂全部來源）
   * @param req 一定會占用的機構
   * @param uses 本體裡的子命令會占用的機構
   * @param waitsOnly 只是在等待，沒有實際動作
   */
  record Info(boolean never, boolean known, Set<String> req, Set<String> uses, boolean waitsOnly) {
    static final Info UNKNOWN = new Info(false, false, Set.of(), Set.of(), false);

    Info never(boolean n) {
      return new Info(n, known, req, uses, waitsOnly);
    }
  }

  final V3Check checker;
  final Project project;
  final Trees trees;
  final JavacTask task;
  final List<CompilationUnitTree> units;

  final Map<Element, Info> commands = new HashMap<>();
  final Map<Element, Set<String>> drives = new HashMap<>();
  final Map<Element, MethodTree> methods = new HashMap<>();
  final Map<Element, CompilationUnitTree> methodUnits = new HashMap<>();
  final Map<Element, ClassTree> classes = new LinkedHashMap<>();
  final Map<Element, CompilationUnitTree> classUnits = new HashMap<>();
  final Map<Element, List<Val>> assigned = new HashMap<>();
  final Set<Element> mutated = new HashSet<>();
  final Map<Element, Integer> ids = new HashMap<>();
  final Set<Object> resolving = new HashSet<>();
  final Set<Element> hasDefault = new HashSet<>();
  final Set<Element> idleDefault = new HashSet<>();

  Rules(V3Check checker) {
    this.checker = checker;
    this.project = checker.project;
    this.trees = checker.trees;
    this.task = checker.task;
    this.units = checker.units;
  }

  void add(Level level, String rule, CompilationUnitTree cu, Tree at, String problem, String fix) {
    checker.add(level, rule, cu, at, problem, fix);
  }

  void push(Level level, String rule, Path file, long line, String problem, String fix) {
    checker.push(level, rule, file, line, problem, fix);
  }
  void check() {
    for (var cu : units) {
      checkPackage(cu);
      new TreePathScanner<Void, Void>() {
        @Override
        public Void visitClass(ClassTree n, Void p) {
          Element e = trees.getElement(getCurrentPath());
          if (e != null) {
            classes.put(e, n);
            classUnits.put(e, cu);
          }
          return super.visitClass(n, p);
        }

        @Override
        public Void visitMethod(MethodTree n, Void p) {
          Element e = trees.getElement(getCurrentPath());
          if (e != null) {
            methods.put(e, n);
            methodUnits.put(e, cu);
          }
          return super.visitMethod(n, p);
        }

        @Override
        public Void visitVariable(VariableTree n, Void p) {
          Element e = trees.getElement(getCurrentPath());
          if (e != null && n.getInitializer() != null) {
            assigned.computeIfAbsent(e, k -> new ArrayList<>()).add(new Val(cu, n.getInitializer()));
          }
          return super.visitVariable(n, p);
        }

        @Override
        public Void visitAssignment(AssignmentTree n, Void p) {
          Element e = trees.getElement(new TreePath(getCurrentPath(), n.getVariable()));
          if (e != null) {
            assigned.computeIfAbsent(e, k -> new ArrayList<>()).add(new Val(cu, n.getExpression()));
          }
          return super.visitAssignment(n, p);
        }

        @Override
        public Void visitCompoundAssignment(CompoundAssignmentTree n, Void p) {
          mutated.add(trees.getElement(new TreePath(getCurrentPath(), n.getVariable())));
          return super.visitCompoundAssignment(n, p);
        }

        @Override
        public Void visitUnary(UnaryTree n, Void p) {
          if (n.getKind().name().contains("CREMENT")) {
            mutated.add(trees.getElement(new TreePath(getCurrentPath(), n.getExpression())));
          }
          return super.visitUnary(n, p);
        }
      }.scan(new TreePath(cu), null);
    }
    for (var cu : units) {
      new DefaultCommandScanner(cu).scan(new TreePath(cu), null);
    }
    for (var cu : units) {
      new BodyScanner(cu).scan(new TreePath(cu), null);
    }
    checkMechanisms();
    checkScheduler();
    checkDuplicates();
    checkDevices();
    checkDoubleBinding();
    checkOpModes();
  }

  // ---- 型別工具

  boolean isType(TypeMirror t, String name) {
    if (t == null || t.getKind() != TypeKind.DECLARED) {
      return false;
    }
    TypeElement target = task.getElements().getTypeElement(name);
    return target != null
        && task.getTypes().isAssignable(task.getTypes().erasure(t), task.getTypes().erasure(target.asType()));
  }

  boolean isType(CompilationUnitTree cu, Tree t, String name) {
    TreePath p = trees.getPath(cu, t);
    return p != null && isType(trees.getTypeMirror(p), name);
  }

  Element element(CompilationUnitTree cu, Tree t) {
    TreePath p = trees.getPath(cu, t);
    return p == null ? null : trees.getElement(p);
  }

  String owner(Element e) {
    return e != null && e.getEnclosingElement() instanceof TypeElement t ? t.getQualifiedName().toString() : "";
  }

  static String methodName(MethodInvocationTree n) {
    return n.getMethodSelect() instanceof MemberSelectTree ms
        ? ms.getIdentifier().toString()
        : n.getMethodSelect().toString();
  }

  static ExpressionTree receiver(MethodInvocationTree n) {
    return n.getMethodSelect() instanceof MemberSelectTree ms ? ms.getExpression() : null;
  }

  boolean implicitThis(MethodInvocationTree n) {
    var r = receiver(n);
    return r == null || r.toString().equals("this") || r.toString().endsWith("super");
  }

  // ---- 變數與機構的身分

  static ExpressionTree strip(ExpressionTree e) {
    while (true) {
      if (e instanceof ParenthesizedTree p) {
        e = p.getExpression();
      } else if (e instanceof TypeCastTree c) {
        e = c.getExpression();
      } else {
        return e;
      }
    }
  }

  /** 變數從頭到尾只被指定過一個值時，回傳那個值。 */
  Val single(Element el) {
    if (el == null || mutated.contains(el) || (el.getKind() != ElementKind.LOCAL_VARIABLE && el.getKind() != ElementKind.FIELD)) {
      return null;
    }
    var v = assigned.get(el);
    return v != null && v.size() == 1 ? v.get(0) : null;
  }

  /** 看得出來的數字（常數、final 欄位、負號、四則運算）；看不出來是 null。 */
  Double number(CompilationUnitTree cu, ExpressionTree e) {
    e = strip(e);
    if (e instanceof LiteralTree l) {
      return l.getValue() instanceof Number n ? Double.valueOf(n.doubleValue()) : null;
    }
    if (e instanceof UnaryTree u && u.getKind() == Tree.Kind.UNARY_MINUS) {
      Double v = number(cu, u.getExpression());
      return v == null ? null : -v;
    }
    if (e instanceof BinaryTree b) {
      Double x = number(cu, b.getLeftOperand()), y = number(cu, b.getRightOperand());
      if (x == null || y == null) {
        return null;
      }
      return switch (b.getKind()) {
        case PLUS -> x + y;
        case MINUS -> x - y;
        case MULTIPLY -> x * y;
        case DIVIDE -> y == 0 ? null : x / y;
        default -> null;
      };
    }
    if (e instanceof IdentifierTree || e instanceof MemberSelectTree) {
      Element el = element(cu, e);
      if (el instanceof VariableElement ve && ve.getConstantValue() instanceof Number n) {
        return n.doubleValue();
      }
      Val v = single(el);
      if (v != null && resolving.add(el)) {
        Double r = number(v.cu, v.expr);
        resolving.remove(el);
        return r;
      }
    }
    return null;
  }

  String id(Element e) {
    return "" + ids.computeIfAbsent(e, k -> ids.size() + 1);
  }

  /** 運算式指的是哪個物件。同一個物件會得到同一個字串；看不出來回傳 null。 */
  String key(CompilationUnitTree cu, ExpressionTree e) {
    e = strip(e);
    if (e instanceof IdentifierTree i) {
      if (i.getName().contentEquals("this") || i.getName().contentEquals("super")) {
        return "this";
      }
      Element el = element(cu, e);
      if (el == null) {
        return null;
      }
      return switch (el.getKind()) {
        case PARAMETER -> "P@" + id(el);
        case FIELD -> fieldKey(el, "this");
        case LOCAL_VARIABLE -> {
          Val v = single(el);
          if (v != null && !(strip(v.expr) instanceof NewClassTree) && resolving.add(el)) {
            String k = key(v.cu, v.expr);
            resolving.remove(el);
            if (k != null) {
              yield k;
            }
          }
          yield "L@" + id(el);
        }
        default -> null;
      };
    }
    if (e instanceof MemberSelectTree m) {
      if (m.getIdentifier().contentEquals("this")) {
        return "this";
      }
      Element el = element(cu, e);
      if (el == null || el.getKind() != ElementKind.FIELD) {
        return null;
      }
      return fieldKey(el, el.getModifiers().contains(Modifier.STATIC) ? "" : key(cu, m.getExpression()));
    }
    if (e instanceof MethodInvocationTree c && c.getArguments().isEmpty() && element(cu, e) instanceof ExecutableElement m) {
      String base = m.getModifiers().contains(Modifier.STATIC) ? "S:" + owner(m) : implicitThis(c) ? "this" : key(cu, receiver(c));
      if (base == null) {
        return null;
      }
      MethodTree t = methods.get(m);
      if (t != null && t.getBody() != null && t.getBody().getStatements().size() == 1
          && t.getBody().getStatements().get(0) instanceof ReturnTree r && r.getExpression() != null && resolving.add(m)) {
        String k = key(methodUnits.get(m), r.getExpression());
        resolving.remove(m);
        if (k != null) {
          return subst(k, base, Map.of());
        }
      }
      return isType(m.getReturnType(), MECH) ? base + "/" + m.getSimpleName() + "()" : null;
    }
    return null;
  }

  String fieldKey(Element field, String base) {
    if (field.getModifiers().contains(Modifier.STATIC)) {
      return "S:" + owner(field) + "/" + field.getSimpleName();
    }
    return base == null ? null : base + "/" + field.getSimpleName();
  }

  /** 把「方法裡看到的身分」換成「呼叫的地方看到的身分」。 */
  static String subst(String k, String recv, Map<String, String> args) {
    int cut = k.indexOf('/');
    String head = cut < 0 ? k : k.substring(0, cut), rest = cut < 0 ? "" : k.substring(cut);
    if (head.equals("this")) {
      return recv == null ? null : recv + rest;
    }
    if (head.startsWith("P@")) {
      String a = args.get(head);
      return a == null ? null : a + rest;
    }
    return head.startsWith("L@") ? null : k;
  }

  /** 給人看的機構名稱。 */
  static String shown(String k) {
    String n = k.substring(k.lastIndexOf('/') + 1);
    return n.equals("this") || n.contains("@") || n.startsWith("S:") ? "同一個機構" : n;
  }

  Map<String, String> argKeys(CompilationUnitTree cu, MethodInvocationTree call, ExecutableElement m) {
    var out = new HashMap<String, String>();
    for (int i = 0; i < m.getParameters().size() && i < call.getArguments().size(); i++) {
      String k = key(cu, call.getArguments().get(i));
      if (k != null) {
        out.put("P@" + id(m.getParameters().get(i)), k);
      }
    }
    return out;
  }

  String recvKey(CompilationUnitTree cu, MethodInvocationTree call) {
    return implicitThis(call) ? "this" : key(cu, receiver(call));
  }

  // ---- 命令性質推導

  /** 參數裡的命令；List.of(a, b) 會展開。 */
  List<ExpressionTree> flat(CompilationUnitTree cu, List<? extends ExpressionTree> args) {
    var out = new ArrayList<ExpressionTree>();
    for (var a : args) {
      if (isType(cu, a, CMD)) {
        out.add(a);
      } else if (strip(a) instanceof MethodInvocationTree m && Set.of("of", "asList").contains(methodName(m)) && owner(element(cu, m)).startsWith("java.util.")) {
        out.addAll(flat(cu, m.getArguments()));
      }
    }
    return out;
  }

  static Set<String> union(Set<String> a, Set<String> b) {
    var s = new LinkedHashSet<>(a);
    s.addAll(b);
    return s;
  }

  Info group(CompilationUnitTree cu, ExpressionTree base, List<? extends ExpressionTree> args) {
    Info r = base == null ? new Info(false, true, Set.of(), Set.of(), false) : info(cu, base);
    for (var a : flat(cu, args)) {
      Info i = info(cu, a);
      r = new Info(r.never || i.never, r.known && i.known, union(r.req, i.req), union(r.uses, i.uses), false);
    }
    return args.size() == flat(cu, args).size() ? r : new Info(r.never, false, r.req, r.uses, false);
  }

  Info requires(CompilationUnitTree cu, List<? extends ExpressionTree> mechs, boolean known) {
    var req = new LinkedHashSet<String>();
    for (var m : mechs) {
      String k = isType(cu, m, MECH) ? key(cu, m) : null;
      if (k == null) {
        known = false;
      } else {
        req.add(k);
      }
    }
    return new Info(false, known, req, Set.of(), false);
  }

  /** 加上本體的資訊。 */
  Info withBody(CompilationUnitTree cu, Info req, ExpressionTree fn, boolean repeats) {
    Body b = body(cu, fn);
    var uses = new LinkedHashSet<String>();
    boolean waits = false;
    if (b != null && !repeats) {
      new TreeScanner<Void, Void>() {
        @Override
        public Void visitMethodInvocation(MethodInvocationTree n, Void p) {
          if (receiver(n) != null && isType(b.cu, receiver(n), CORO) && (methodName(n).equals("fork") || methodName(n).startsWith("await"))) {
            for (var a : flat(b.cu, n.getArguments())) {
              var i = info(b.cu, a);
              uses.addAll(i.req);
              uses.addAll(i.uses);
            }
          }
          return super.visitMethodInvocation(n, p);
        }
      }.scan(b.tree, null);
      waits = onlyWaits(b);
    }
    boolean sameContext = b != null && !(strip(fn) instanceof MemberReferenceTree r && !r.getQualifierExpression().toString().equals("this"));
    return new Info(repeats || neverEnds(cu, fn), req.known, req.req, sameContext ? uses : Set.of(), waits);
  }

  /** 本體除了等待和讓出，什麼都沒做。 */
  boolean onlyWaits(Body b) {
    var other = new boolean[1];
    var waits = new boolean[1];
    new TreeScanner<Void, Void>() {
      void call(ExpressionTree e) {
        if (strip(e) instanceof MethodInvocationTree m && receiver(m) != null && isType(b.cu, receiver(m), CORO) && !methodName(m).equals("fork") && !methodName(m).startsWith("await")) {
          waits[0] = true;
        } else {
          other[0] = true;
        }
      }

      @Override
      public Void visitExpressionStatement(ExpressionStatementTree n, Void p) {
        call(n.getExpression());
        return null;
      }

      @Override
      public Void visitVariable(VariableTree n, Void p) {
        other[0] = true;
        return null;
      }
    }.scan(b.tree, null);
    if (b.tree instanceof ExpressionTree e) {
      waits[0] = strip(e) instanceof MethodInvocationTree m && receiver(m) != null && isType(b.cu, receiver(m), CORO) && !methodName(m).equals("fork") && !methodName(m).startsWith("await");
      other[0] = !waits[0];
    }
    return waits[0] && !other[0];
  }

  Info info(CompilationUnitTree cu, ExpressionTree e) {
    e = strip(e);
    if (e instanceof ConditionalExpressionTree c) {
      Info a = info(cu, c.getTrueExpression()), b = info(cu, c.getFalseExpression());
      var both = new LinkedHashSet<>(a.req);
      both.retainAll(b.req);
      return new Info(a.never && b.never, a.known && b.known && a.req.equals(b.req), both, union(a.uses, b.uses), false);
    }
    if (e instanceof IdentifierTree || e instanceof MemberSelectTree) {
      Element el = element(cu, e);
      Val v = single(el);
      if (v != null && resolving.add(el)) {
        Info r = info(v.cu, v.expr);
        resolving.remove(el);
        String base = el.getKind() != ElementKind.FIELD ? "this" : e instanceof MemberSelectTree m ? key(cu, m.getExpression()) : "this";
        return el.getKind() == ElementKind.FIELD && !"this".equals(base) ? relocate(r, base, Map.of()) : r;
      }
      return Info.UNKNOWN;
    }
    if (!(e instanceof MethodInvocationTree call)) {
      return Info.UNKNOWN;
    }
    String n = methodName(call);
    var r = receiver(call);
    var args = call.getArguments();
    Element m = element(cu, call);
    String own = owner(m);
    if (own.startsWith("org.wpilib.command3.") && !own.equals(MECH) && r != null && !(m != null && m.getModifiers().contains(Modifier.STATIC))) {
      switch (n) {
        case "named", "withAutomaticName", "whenCanceled", "whenExited", "withPriority" -> {
          return info(cu, r);
        }
        case "until", "withTimeout" -> {
          return info(cu, r).never(false);
        }
        case "andThen", "alongWith", "optional" -> {
          return group(cu, r, args);
        }
        case "requiring" -> {
          return own.endsWith("ParallelGroupBuilder") ? group(cu, r, args) : merge(info(cu, r), requires(cu, args, true));
        }
        case "raceWith" -> {
          Info g = group(cu, r, args);
          return g.never(info(cu, r).never && !args.isEmpty() && args.stream().allMatch(a -> isType(cu, a, CMD) && info(cu, a).never));
        }
        case "noRequirements" -> {
          return new Info(false, true, Set.of(), Set.of(), false);
        }
        case "executing" -> {
          return args.isEmpty() ? Info.UNKNOWN : withBody(cu, info(cu, r), args.get(0), false);
        }
        default -> {}
      }
    }
    if (own.equals(MECH)) {
      String k = recvKey(cu, call);
      Info base = new Info(false, k != null, k == null ? Set.of() : Set.of(k), Set.of(), false);
      return switch (n) {
        case "runRepeatedly" -> args.isEmpty() ? base.never(true) : withBody(cu, base, args.get(0), true);
        case "idle" -> base.never(true);
        case "run" -> args.isEmpty() ? base : withBody(cu, base, args.get(0), false);
        case "idleFor", "idleUntil" -> new Info(false, base.known, base.req, Set.of(), true);
        default -> Info.UNKNOWN;
      };
    }
    if (own.equals(CMD)) {
      return switch (n) {
        case "noRequirements" -> withBody(cu, new Info(false, true, Set.of(), Set.of(), false), args.get(0), false);
        case "requiring" -> requires(cu, args, true);
        case "parallel", "sequence" -> group(cu, null, args);
        case "race" -> group(cu, null, args).never(!args.isEmpty() && args.stream().allMatch(a -> isType(cu, a, CMD) && info(cu, a).never));
        case "waitUntil", "waitFor" -> new Info(false, true, Set.of(), Set.of(), true);
        default -> Info.UNKNOWN;
      };
    }
    if (!(m instanceof ExecutableElement ex)) {
      return Info.UNKNOWN;
    }
    Info raw = methodInfo(m);
    boolean isStatic = m.getModifiers().contains(Modifier.STATIC);
    return relocate(raw, isStatic ? null : recvKey(cu, call), argKeys(cu, call, ex));
  }

  static Info merge(Info a, Info b) {
    return new Info(a.never || b.never, a.known && b.known, union(a.req, b.req), union(a.uses, b.uses), false);
  }

  static Info relocate(Info i, String recv, Map<String, String> args) {
    boolean known = i.known;
    var req = new LinkedHashSet<String>();
    for (String k : i.req) {
      String t = subst(k, recv, args);
      if (t == null) {
        known = false;
      } else {
        req.add(t);
      }
    }
    var uses = new LinkedHashSet<String>();
    for (String k : i.uses) {
      String t = subst(k, recv, args);
      if (t != null) {
        uses.add(t);
      }
    }
    return new Info(i.never, known, req, uses, i.waitsOnly);
  }

  /** 方法回傳的命令。多個 return 時，只有每一個都占用的機構才算「一定占用」。 */
  Info methodInfo(Element m) {
    if (m == null) {
      return Info.UNKNOWN;
    }
    if (commands.containsKey(m)) {
      return commands.get(m);
    }
    MethodTree tree = methods.get(m);
    if (tree == null || tree.getBody() == null || !resolving.add(m)) {
      return Info.UNKNOWN;
    }
    var cu = methodUnits.get(m);
    var returns = new ArrayList<ExpressionTree>();
    new TreeScanner<Void, Void>() {
      @Override
      public Void visitReturn(ReturnTree n, Void p) {
        if (n.getExpression() != null) {
          returns.add(n.getExpression());
        }
        return null;
      }

      @Override
      public Void visitLambdaExpression(LambdaExpressionTree n, Void p) {
        return null;
      }

      @Override
      public Void visitClass(ClassTree n, Void p) {
        return null;
      }
    }.scan(tree.getBody(), null);
    Info result = null;
    for (var r : returns) {
      Info i = info(cu, r);
      if (result == null) {
        result = i;
      } else {
        var both = new LinkedHashSet<>(result.req);
        both.retainAll(i.req);
        result = new Info(result.never && i.never, result.known && i.known && result.req.equals(i.req), both, union(result.uses, i.uses), result.waitsOnly && i.waitsOnly);
      }
    }
    resolving.remove(m);
    result = result == null ? Info.UNKNOWN : result;
    commands.put(m, result);
    return result;
  }

  // ---- 哪些方法會直接讓馬達動

  /** 這個呼叫會不會直接輸出到馬達（不是建立命令，也不是重設編碼器）。 */
  boolean isOutput(CompilationUnitTree cu, MethodInvocationTree n) {
    if (!OUTPUT.contains(methodName(n)) || receiver(n) == null) {
      return false;
    }
    Element m = element(cu, n);
    if (m instanceof ExecutableElement ex && isType(ex.getReturnType(), CMD)) {
      return false;
    }
    String type = String.valueOf(trees.getTypeMirror(trees.getPath(cu, receiver(n))));
    if (methodName(n).equals("setPosition") && (type.contains("Encoder") || type.contains("CANcoder") || type.contains("ctre"))) {
      return false;
    }
    return true;
  }

  boolean isZero(CompilationUnitTree cu, MethodInvocationTree n) {
    return !n.getArguments().isEmpty() && n.getArguments().stream().filter(a -> number(cu, a) != null).count() == n.getArguments().size()
        && n.getArguments().stream().allMatch(a -> number(cu, a) == 0);
  }

  /** 呼叫這個方法會直接輸出到哪些機構的馬達（this 或參數、欄位）。命令 lambda 裡的不算。 */
  Set<String> drives(Element m) {
    if (drives.containsKey(m)) {
      return drives.get(m);
    }
    MethodTree t = methods.get(m);
    if (t == null || t.getBody() == null || !resolving.add(t)) {
      return Set.of();
    }
    var out = driven(methodUnits.get(m), t.getBody(), m.getEnclosingElement());
    resolving.remove(t);
    drives.put(m, out);
    return out;
  }

  Set<String> driven(CompilationUnitTree cu, Tree body, Element cls) {
    var out = new LinkedHashSet<String>();
    new TreeScanner<Void, Void>() {
      @Override
      public Void visitLambdaExpression(LambdaExpressionTree n, Void p) {
        return null;
      }

      @Override
      public Void visitClass(ClassTree n, Void p) {
        return null;
      }

      @Override
      public Void visitMethodInvocation(MethodInvocationTree n, Void p) {
        out.addAll(drivenBy(cu, n, cls));
        return super.visitMethodInvocation(n, p);
      }
    }.scan(body, null);
    return out;
  }

  Set<String> drivenBy(CompilationUnitTree cu, MethodInvocationTree n, Element cls) {
    Element m = element(cu, n);
    if (isOutput(cu, n) && !isZero(cu, n) && !(m != null && isType(m.getEnclosingElement().asType(), MECH))) {
      // 找出馬達屬於哪個機構：robot.arm.motor.setVoltage() → robot.arm；motor.setVoltage() → this
      for (ExpressionTree r = strip(receiver(n)); r != null; ) {
        if (isType(cu, r, MECH)) {
          String k = key(cu, r);
          return k == null ? Set.of() : Set.of(k);
        }
        if (r instanceof MemberSelectTree s) {
          r = strip(s.getExpression());
        } else if (r instanceof MethodInvocationTree c) {
          r = receiver(c);
        } else if (r instanceof ArrayAccessTree a) {
          r = strip(a.getExpression());
        } else {
          break;
        }
      }
      String k = receiver(n) == null ? null : key(cu, receiver(n));
      boolean own = k != null && k.startsWith("this/");
      return own && cls != null && isType(cls.asType(), MECH) ? Set.of("this") : Set.of();
    }
    if (!(m instanceof ExecutableElement ex) || isType(ex.getReturnType(), CMD) || !methods.containsKey(m)) {
      return Set.of();
    }
    var args = argKeys(cu, n, ex);
    String recv = m.getModifiers().contains(Modifier.STATIC) ? null : recvKey(cu, n);
    return drives(m).stream().map(k -> subst(k, recv, args)).filter(Objects::nonNull).collect(Collectors.toCollection(LinkedHashSet::new));
  }
  /** 命令本體：協程 lambda 或方法參考。回傳 null 代表看不到內容。 */
  Body body(CompilationUnitTree cu, ExpressionTree e) {
    e = strip(e);
    if (e instanceof LambdaExpressionTree l) {
      return new Body(cu, l.getBody());
    }
    if (e instanceof MemberReferenceTree r) {
      MethodTree m = methods.get(element(cu, e));
      return m == null || m.getBody() == null ? null : new Body(methodUnits.get(element(cu, e)), m.getBody());
    }
    if (e instanceof IdentifierTree || e instanceof MemberSelectTree) {
      Val v = single(element(cu, e));
      return v == null || v.expr instanceof IdentifierTree ? null : body(v.cu, v.expr);
    }
    return null;
  }

  boolean neverEnds(CompilationUnitTree cu, ExpressionTree e) {
    if (e instanceof MemberReferenceTree r && r.getName().contentEquals("park")) {
      return true;
    }
    Body b = body(cu, e);
    if (b == null) {
      return false;
    }
    if (b.tree instanceof StatementTree s) {
      return !completes(b.cu, s) && !hasReturn(s);
    }
    return b.tree instanceof ExpressionTree x && blocksForever(b.cu, x);
  }

  static boolean hasReturn(Tree s) {
    var hit = new boolean[1];
    new TreeScanner<Void, Void>() {
      @Override
      public Void visitReturn(ReturnTree n, Void p) {
        hit[0] = true;
        return null;
      }

      @Override
      public Void visitLambdaExpression(LambdaExpressionTree n, Void p) {
        return null;
      }
    }.scan(s, null);
    return hit[0];
  }

  boolean blocksForever(CompilationUnitTree cu, ExpressionTree e) {
    if (!(e instanceof MethodInvocationTree m) || receiver(m) == null || !isType(cu, receiver(m), CORO)) {
      return false;
    }
    var args = m.getArguments();
    return switch (methodName(m)) {
      case "park" -> true;
      case "await" -> args.size() == 1 && info(cu, args.get(0)).never;
      case "awaitAll" -> flat(cu, args).stream().anyMatch(a -> info(cu, a).never);
      case "awaitAny" -> !flat(cu, args).isEmpty() && flat(cu, args).stream().allMatch(a -> info(cu, a).never);
      default -> false;
    };
  }

  /** 這段程式有沒有可能跑到結尾。 */
  boolean completes(CompilationUnitTree cu, StatementTree s) {
    return switch (s) {
      case BlockTree b -> {
        for (var x : b.getStatements()) {
          if (!completes(cu, x)) {
            yield false;
          }
        }
        yield true;
      }
      case ExpressionStatementTree x -> !blocksForever(cu, x.getExpression());
      case IfTree i -> i.getElseStatement() == null || completes(cu, i.getThenStatement()) || completes(cu, i.getElseStatement());
      case WhileLoopTree w -> !isTrue(w.getCondition()) || hasBreak(w.getStatement());
      case DoWhileLoopTree w -> !isTrue(w.getCondition()) || hasBreak(w.getStatement());
      case ForLoopTree f -> f.getCondition() != null && !isTrue(f.getCondition()) || hasBreak(f.getStatement());
      case TryTree t -> completes(cu, t.getBlock()) || t.getCatches().stream().anyMatch(c -> completes(cu, c.getBlock()));
      case LabeledStatementTree l -> completes(cu, l.getStatement());
      case ReturnTree r -> false;
      case ThrowTree r -> false;
      default -> true;
    };
  }

  static boolean isTrue(ExpressionTree e) {
    while (e instanceof ParenthesizedTree p) {
      e = p.getExpression();
    }
    return e instanceof LiteralTree l && Boolean.TRUE.equals(l.getValue());
  }

  static boolean hasBreak(StatementTree body) {
    var hit = new boolean[1];
    new TreeScanner<Void, Integer>() {
      @Override
      public Void visitBreak(BreakTree n, Integer d) {
        if (d == 0 || n.getLabel() != null) {
          hit[0] = true;
        }
        return null;
      }

      @Override
      public Void visitWhileLoop(WhileLoopTree n, Integer d) {
        return super.visitWhileLoop(n, d + 1);
      }

      @Override
      public Void visitForLoop(ForLoopTree n, Integer d) {
        return super.visitForLoop(n, d + 1);
      }

      @Override
      public Void visitEnhancedForLoop(EnhancedForLoopTree n, Integer d) {
        return super.visitEnhancedForLoop(n, d + 1);
      }

      @Override
      public Void visitDoWhileLoop(DoWhileLoopTree n, Integer d) {
        return super.visitDoWhileLoop(n, d + 1);
      }

      @Override
      public Void visitSwitch(SwitchTree n, Integer d) {
        return super.visitSwitch(n, d + 1);
      }

      @Override
      public Void visitLambdaExpression(LambdaExpressionTree n, Integer d) {
        return null;
      }
    }.scan(body, 0);
    return hit[0];
  }

  // ---- 迴圈是否每一圈都讓出

  final class YieldFlow {
    final CompilationUnitTree cu;
    final Set<String> kinds;

    static final class Frame {
      final String label;
      final boolean isLoop;
      int breakMask;
      int continueMask;

      Frame(String label, boolean isLoop) {
        this.label = label;
        this.isLoop = isLoop;
      }
    }

    final Deque<Frame> frames = new ArrayDeque<>();
    String pendingLabel = null;
    int returnMask = 0;
    /** true：內層迴圈一律當作至少跑一圈，用來分辨「一定漏」和「可能漏」。 */
    final boolean optimistic;

    YieldFlow(CompilationUnitTree cu, Set<String> kinds, boolean optimistic) {
      this.cu = cu;
      this.kinds = kinds;
      this.optimistic = optimistic;
    }

    /** 把 coroutine 交給自己寫的方法時，看那個方法是不是每條路徑都會讓出。 */
    boolean helperYields(MethodInvocationTree n) {
      Element m = element(cu, n);
      MethodTree t = methods.get(m);
      if (t == null || t.getBody() == null) {
        return true; // 看不到內容（函式庫），當作會讓出
      }
      if (!resolving.add(t)) {
        return true;
      }
      var f = new YieldFlow(methodUnits.get(m), kinds, optimistic);
      int out = f.exec(t.getBody(), 1);
      resolving.remove(t);
      return ((out | f.returnMask) & 1) == 0;
    }

    Frame target(String label, boolean wantLoop) {
      for (Frame f : frames) {
        if (label != null) {
          if (label.equals(f.label)) {
            return f;
          }
        } else if (!wantLoop || f.isLoop) {
          return f;
        }
      }
      return null;
    }

    boolean yields(Tree t) {
      if (t == null) {
        return false;
      }
      var hit = new boolean[1];
      new TreeScanner<Void, Void>() {
        @Override
        public Void visitMethodInvocation(MethodInvocationTree n, Void p) {
          var r = receiver(n);
          if (r != null && kinds.contains(methodName(n)) && isType(cu, r, CORO)) {
            hit[0] = true;
          }
          for (var a : n.getArguments()) { // 把 coroutine 交給別的方法，當作會讓出
            if (a instanceof IdentifierTree && isType(cu, a, CORO) && !hit[0]) {
              hit[0] = helperYields(n);
            }
          }
          return super.visitMethodInvocation(n, p);
        }

        @Override
        public Void visitLambdaExpression(LambdaExpressionTree n, Void p) {
          return null;
        }
      }.scan(t, null);
      return hit[0];
    }

    // 位元 1：走到這裡但還沒讓出；位元 2：已經讓出
    int exec(StatementTree s, int in) {
      if (s == null || in == 0) {
        return in;
      }
      String lbl = pendingLabel;
      pendingLabel = null;
      switch (s) {
        case LabeledStatementTree l -> {
          String prev = pendingLabel;
          pendingLabel = l.getLabel().toString();
          int r = exec(l.getStatement(), in);
          pendingLabel = prev;
          return r;
        }
        case BlockTree b -> {
          Frame f = lbl != null ? new Frame(lbl, false) : null;
          if (f != null) {
            frames.push(f);
          }
          for (var x : b.getStatements()) {
            in = exec(x, in);
          }
          if (f != null) {
            frames.pop();
            in |= f.breakMask;
          }
          return in;
        }
        case IfTree i -> {
          if (yields(i.getCondition())) {
            in = 2;
          }
          return exec(i.getThenStatement(), in) | exec(i.getElseStatement(), in);
        }
        case ReturnTree r -> {
          returnMask |= in;
          return 0;
        }
        case ThrowTree r -> {
          return 0;
        }
        case BreakTree b -> {
          Frame t = target(b.getLabel() == null ? null : b.getLabel().toString(), false);
          if (t != null) {
            t.breakMask |= in;
          }
          return 0;
        }
        case ContinueTree c -> {
          Frame t = target(c.getLabel() == null ? null : c.getLabel().toString(), true);
          if (t != null) {
            t.continueMask |= in;
          }
          return 0;
        }
        case WhileLoopTree w -> {
          if (yields(w.getCondition())) {
            return 2;
          }
          return optimistic && !isTrue(w.getCondition())
              ? once(w.getStatement(), in, lbl)
              : nested(w.getStatement(), in, isTrue(w.getCondition()), lbl);
        }
        case DoWhileLoopTree w -> {
          Frame f = new Frame(lbl, true);
          frames.push(f);
          int bodyOut = exec(w.getStatement(), in) | f.continueMask;
          frames.pop();
          if (yields(w.getCondition())) {
            return 2 | f.breakMask;
          }
          return isTrue(w.getCondition()) ? f.breakMask : (bodyOut | f.breakMask);
        }
        case ForLoopTree f -> {
          boolean endless = f.getCondition() == null || isTrue(f.getCondition());
          if (!endless && (optimistic || runsAtLeastOnce(f))) {
            return once(f.getStatement(), in, lbl);
          }
          return nested(f.getStatement(), in, endless, lbl);
        }
        case EnhancedForLoopTree f -> {
          return optimistic ? once(f.getStatement(), in, lbl) : nested(f.getStatement(), in, false, lbl);
        }
        case TryTree t -> {
          int r = exec(t.getBlock(), in);
          for (var c : t.getCatches()) {
            r |= exec(c.getBlock(), in);
          }
          return t.getFinallyBlock() == null ? r : exec(t.getFinallyBlock(), r);
        }
        case SwitchTree sw -> {
          Frame f = new Frame(lbl, false);
          frames.push(f);
          boolean hasDefault =
              sw.getCases().stream()
                  .anyMatch(
                      c ->
                          c.getLabels().stream().anyMatch(l -> l instanceof DefaultCaseLabelTree)
                              || (c.getCaseKind() == CaseTree.CaseKind.STATEMENT && c.getLabels().isEmpty()));
          int r = hasDefault ? 0 : in;
          int fall = 0;
          for (var c : sw.getCases()) {
            if (c.getStatements() != null) {
              int k = in | fall;
              for (var x : c.getStatements()) {
                k = exec(x, k);
              }
              fall = k;
            } else if (c.getBody() instanceof StatementTree x) {
              r |= exec(x, in);
              fall = 0;
            }
          }
          frames.pop();
          return r | fall | f.breakMask;
        }
        default -> {
          return yields(s) ? 2 : in;
        }
      }
    }

    /** 至少會跑一圈的迴圈：出來時的狀態就是跑完一圈的狀態。 */
    int once(StatementTree body, int in, String lbl) {
      Frame f = new Frame(lbl, true);
      frames.push(f);
      int r = exec(body, in);
      frames.pop();
      return r | f.breakMask | f.continueMask;
    }

    boolean runsAtLeastOnce(ForLoopTree f) {
      if (f.getInitializer().size() != 1 || !(f.getInitializer().get(0) instanceof VariableTree v)
          || !(strip(f.getCondition()) instanceof BinaryTree c) || !strip(c.getLeftOperand()).toString().equals(v.getName().toString())) {
        return false;
      }
      Double from = number(cu, v.getInitializer()), to = number(cu, c.getRightOperand());
      if (from == null || to == null) {
        return false;
      }
      return switch (c.getKind()) {
        case LESS_THAN -> from < to;
        case LESS_THAN_EQUAL -> from <= to;
        case GREATER_THAN -> from > to;
        case GREATER_THAN_EQUAL -> from >= to;
        case NOT_EQUAL_TO -> !from.equals(to);
        default -> false;
      };
    }

    int nested(StatementTree body, int in, boolean endless, String lbl) {
      Frame f = new Frame(lbl, true);
      frames.push(f);
      int r = exec(body, in) | f.breakMask;
      frames.pop();
      return endless ? f.breakMask : (in | r);
    }

    boolean everyRound(StatementTree body, String outerLabel) {
      Frame root = new Frame(outerLabel, true);
      frames.push(root);
      int out = exec(body, 1);
      frames.pop();
      return (out & 1) == 0 && (root.continueMask & 1) == 0;
    }
  }

  // ---- 逐一走訪程式本體

  final class BodyScanner extends TreePathScanner<Void, Void> {
    final CompilationUnitTree cu;
    final Deque<Boolean> inCoroutine = new ArrayDeque<>();

    BodyScanner(CompilationUnitTree cu) {
      this.cu = cu;
      inCoroutine.push(false);
    }

    boolean takesCoroutine(List<? extends VariableTree> params) {
      for (var v : params) {
        Element e = element(cu, v);
        if (e != null && isType(e.asType(), CORO)) {
          return true;
        }
      }
      return false;
    }

    @Override
    public Void visitLambdaExpression(LambdaExpressionTree n, Void p) {
      boolean c = takesCoroutine(n.getParameters());
      inCoroutine.push(c);
      if (c && n.getBody() instanceof BlockTree b) {
        checkOrder(b);
      }
      super.visitLambdaExpression(n, p);
      inCoroutine.pop();
      return null;
    }

    @Override
    public Void visitMethod(MethodTree n, Void p) {
      boolean c = takesCoroutine(n.getParameters());
      inCoroutine.push(c);
      if (c && n.getBody() != null) {
        checkOrder(n.getBody());
      }
      super.visitMethod(n, p);
      inCoroutine.pop();
      return null;
    }

    @Override
    public Void visitAnnotation(AnnotationTree n, Void p) {
      String ann = n.getAnnotationType().toString();
      if (ann.equals("SuppressWarnings") || ann.endsWith(".SuppressWarnings")) {
        var bad = new String[1];
        new TreeScanner<Void, Void>() {
          @Override
          public Void visitLiteral(LiteralTree l, Void q) {
            if (l.getValue() instanceof String s && (s.equals("all") || s.startsWith("WPILib."))) {
              bad[0] = s;
            }
            return super.visitLiteral(l, q);
          }
        }.scan(n, null);
        if (bad[0] != null) {
          add(Level.MUST, "官方檢查", cu, n,
              "禁止用 @SuppressWarnings(\"" + bad[0] + "\") 關掉 WPILib 檢查（會讓無窮迴圈或漏用命令的錯誤溜過去）",
              "移除這個 @SuppressWarnings，直接修正原本的程式碼問題");
        }
      }
      return super.visitAnnotation(n, p);
    }

    /** 條件會不會因為迴圈本體自己的計算而改變。0＝不會（只能等感測器），1＝看不準，2＝會。 */
    int progress(ExpressionTree cond, StatementTree body, List<? extends Tree> updates) {
      var vars = new HashSet<Element>();
      var owners = new HashSet<Element>();
      var ownCall = new boolean[1];
      var inner = new boolean[1];
      var sensor = new boolean[1];
      new TreeScanner<Void, Void>() {
        @Override
        public Void visitAssignment(AssignmentTree n, Void p) {
          inner[0] = true;
          return super.visitAssignment(n, p);
        }

        @Override
        public Void visitUnary(UnaryTree n, Void p) {
          inner[0] |= n.getKind().name().contains("CREMENT");
          return super.visitUnary(n, p);
        }

        @Override
        public Void visitMethodInvocation(MethodInvocationTree n, Void p) {
          Element m = element(cu, n);
          String o = owner(m);
          boolean lib = o.startsWith("java.") && !(o.equals("java.lang.System") && methodName(n).matches("nanoTime|currentTimeMillis")) && !o.startsWith("java.util.function.");
          if (!lib) {
            sensor[0] = true;
          }
          if (receiver(n) == null) {
            ownCall[0] = true;
          } else {
            Element r = element(cu, receiver(n));
            if (r != null) {
              owners.add(r);
            }
          }
          scan(n.getArguments(), p);
          return scan(receiver(n), p);
        }

        @Override
        public Void visitIdentifier(IdentifierTree n, Void p) {
          Element e = element(cu, n);
          if (e != null && (e.getKind().isField() || e.getKind() == ElementKind.LOCAL_VARIABLE || e.getKind() == ElementKind.PARAMETER)) {
            vars.add(e);
          }
          return null;
        }

        @Override
        public Void visitMemberSelect(MemberSelectTree n, Void p) {
          Element e = element(cu, n);
          if (e != null && e.getKind().isField()) {
            vars.add(e);
          }
          return super.visitMemberSelect(n, p);
        }
      }.scan(cond, null);
      if (inner[0]) {
        return 2;
      }
      var best = new int[1];
      var scan = new TreeScanner<Void, Void>() {
        @Override
        public Void visitAssignment(AssignmentTree n, Void p) {
          Element v = element(cu, n.getVariable());
          if (vars.contains(v)) {
            // 只是把感測器的新讀值存進變數，不算自己會前進
            best[0] = Math.max(best[0], mentions(n.getExpression(), v) || !readsRobot(n.getExpression()) ? 2 : 0);
          }
          return super.visitAssignment(n, p);
        }

        @Override
        public Void visitCompoundAssignment(CompoundAssignmentTree n, Void p) {
          if (vars.contains(element(cu, n.getVariable()))) {
            best[0] = 2;
          }
          return super.visitCompoundAssignment(n, p);
        }

        @Override
        public Void visitUnary(UnaryTree n, Void p) {
          if (n.getKind().name().contains("CREMENT") && vars.contains(element(cu, n.getExpression()))) {
            best[0] = 2;
          }
          return super.visitUnary(n, p);
        }

        @Override
        public Void visitMethodInvocation(MethodInvocationTree n, Void p) {
          Element m = element(cu, n);
          Element r = receiver(n) == null ? null : element(cu, receiver(n));
          boolean same = r != null && (owners.contains(r) || vars.contains(r)) || receiver(n) == null && ownCall[0];
          if (same && !cond.toString().contains(n.toString())) {
            if (owner(m).startsWith("java.")) {
              best[0] = 2;
            } else if (methods.containsKey(m) && drives(m).isEmpty() && !isOutput(cu, n)) {
              best[0] = Math.max(best[0], 1);
            }
          }
          return super.visitMethodInvocation(n, p);
        }
      };
      scan.scan(body, null);
      scan.scan(updates, null);
      if (best[0] == 0 && !sensor[0] && !owners.isEmpty() && vars.stream().noneMatch(v -> v.getKind().isField())) {
        return 2; // 條件只用到 Java 標準函式庫的物件（例如 iterator），不是在等機器人
      }
      return best[0];
    }

    boolean mentions(Tree t, Element v) {
      var hit = new boolean[1];
      new TreeScanner<Void, Void>() {
        @Override
        public Void visitIdentifier(IdentifierTree n, Void p) {
          hit[0] |= v.equals(element(cu, n));
          return null;
        }
      }.scan(t, null);
      return hit[0];
    }

    /** 運算式有沒有呼叫 WPILib、廠商或專案自己的方法（可能是讀感測器）。 */
    boolean readsRobot(Tree t) {
      var hit = new boolean[1];
      new TreeScanner<Void, Void>() {
        @Override
        public Void visitMethodInvocation(MethodInvocationTree n, Void p) {
          hit[0] |= !owner(element(cu, n)).startsWith("java.lang.Math");
          return super.visitMethodInvocation(n, p);
        }
      }.scan(t, null);
      return hit[0];
    }

    /** 迴圈裡有沒有別的出口，或本來就會停下來等的呼叫（背景執行緒常見）。 */
    boolean leaves(StatementTree body) {
      var hit = new boolean[1];
      new TreeScanner<Void, Void>() {
        @Override
        public Void visitThrow(ThrowTree n, Void p) {
          hit[0] = true;
          return null;
        }

        @Override
        public Void visitMethodInvocation(MethodInvocationTree n, Void p) {
          hit[0] |= Set.of("sleep", "take", "await", "accept", "readLine", "poll", "park", "parkNanos", "delay", "exit").contains(methodName(n)) && !owner(element(cu, n)).startsWith("first.");
          return super.visitMethodInvocation(n, p);
        }

        @Override
        public Void visitLambdaExpression(LambdaExpressionTree n, Void p) {
          return null;
        }
      }.scan(body, null);
      return hit[0] || hasBreak(body) || hasReturn(body);
    }

    void loop(StatementTree loop, StatementTree body, ExpressionTree cond, List<? extends Tree> updates, boolean pluginCovers) {
      boolean endless = cond == null || isTrue(strip(cond));
      int progress = endless ? 0 : progress(cond, body, updates);
      if (!inCoroutine.peek()) {
        if (progress == 2 || leaves(body) || inBackgroundThread()) {
          return;
        }
        if (progress == 1) {
          add(Level.ASK, "卡住", cu, loop, "這個迴圈不在協程裡，如果條件要等感測器或馬達，整台機器人會停在這裡",
              "等待動作改寫在命令裡：coroutine.waitUntil(() -> 條件, Seconds.of(秒數))。確定是純計算、一定會結束的話加 // v3ok:[卡住] 原因");
        } else {
          add(Level.MUST, "卡住", cu, loop, "這個迴圈在原地等條件成立，但不在協程裡，等待期間整台機器人都不會更新，條件可能永遠不會變",
              "刪掉迴圈，改在命令裡寫 coroutine.waitUntil(() -> 條件, Seconds.of(秒數))；要每圈檢查一次就用 if");
        }
        return;
      }
      if (progress == 2) {
        return; // 純計算的迴圈，會自己跑完（while 沒讓出時官方外掛仍會報）
      }
      String outerLabel = null;
      TreePath parent = getCurrentPath().getParentPath();
      if (parent != null && parent.getLeaf() instanceof LabeledStatementTree lt) {
        outerLabel = lt.getLabel().toString();
      }
      Set<String> any = new HashSet<>(STRONG);
      any.addAll(WEAK);
      var all = new YieldFlow(cu, any, true);
      if (cond != null && all.yields(cond)) {
        return;
      }
      if (!all.yields(body)) {
        if (!pluginCovers || mentionsCoroutine(body)) {
          add(Level.MUST, "迴圈", cu, loop, "迴圈裡沒有讓出控制權，機器人會卡死" + (pluginCovers ? "（coroutine 交給別的方法，但那個方法沒有每次都讓出）" : "（官方編譯器只檢查 while，這裡不會報錯）"),
              "在迴圈裡每一圈都會執行到的地方加 coroutine.yield();");
        }
        return;
      }
      if (!all.everyRound(body, outerLabel)) {
        add(Level.MUST, "迴圈", cu, loop, "有一條路徑整圈都沒有讓出控制權（例如 yield 只寫在 if 裡，或 continue 跳過了它），會卡死",
            "把 coroutine.yield(); 移到迴圈最後一行，並確認 continue 之前也有讓出");
        return;
      }
      if (!endless && !hasReturn(body) && !hasBreak(body) && !mentionsTimer(cond)) {
        add(Level.TIP, "逾時", cu, loop, "迴圈一直等到條件成立，但沒有逾時。感測器故障或機構卡住時流程會永遠停在這裡",
            "只是在等條件就改用 coroutine.waitUntil(() -> 條件, Seconds.of(秒數))；要邊做邊等就在迴圈裡加上時間限制");
      }
      if (!new YieldFlow(cu, any, false).everyRound(body, outerLabel)) {
        add(Level.ASK, "迴圈", cu, loop, "只有內層迴圈會讓出。內層一圈都沒跑的時候（例如次數是 0、條件已成立），外層會卡死",
            "在外層迴圈最後加一行 coroutine.yield();");
        return;
      }
      if (!new YieldFlow(cu, STRONG, true).everyRound(body, outerLabel)) {
        add(Level.TIP, "迴圈", cu, loop, "這一圈只靠 await／waitUntil 讓出。如果條件已經成立、或命令瞬間完成，就完全不會讓出而卡死",
            "不確定時在迴圈最後加一行 coroutine.yield(); 最多多等 20 毫秒");
      }
    }

    /** 條件本身就有看時間，或有計數上限，等於已經有逾時。 */
    boolean mentionsTimer(ExpressionTree cond) {
      String c = cond.toString().toLowerCase(Locale.ROOT);
      if (c.contains("time") || c.contains("elapsed")) {
        return true;
      }
      var hit = new boolean[1];
      new TreeScanner<Void, Void>() {
        @Override
        public Void visitIdentifier(IdentifierTree n, Void p) {
          hit[0] |= mutated.contains(element(cu, n));
          return null;
        }
      }.scan(cond, null);
      return hit[0];
    }

    boolean mentionsCoroutine(Tree t) {
      var hit = new boolean[1];
      new TreeScanner<Void, Void>() {
        @Override
        public Void visitIdentifier(IdentifierTree n, Void p) {
          hit[0] |= isType(cu, n, CORO);
          return null;
        }
      }.scan(t, null);
      return hit[0];
    }
    @Override
    public Void visitWhileLoop(WhileLoopTree n, Void p) {
      loop(n, n.getStatement(), n.getCondition(), List.of(), true);
      return super.visitWhileLoop(n, p);
    }

    @Override
    public Void visitDoWhileLoop(DoWhileLoopTree n, Void p) {
      loop(n, n.getStatement(), n.getCondition(), List.of(), false);
      return super.visitDoWhileLoop(n, p);
    }

    @Override
    public Void visitForLoop(ForLoopTree n, Void p) {
      loop(n, n.getStatement(), n.getCondition(), n.getUpdate(), false);
      return super.visitForLoop(n, p);
    }

    @Override
    public Void visitTry(TryTree n, Void p) {
      if (inCoroutine.peek() && n.getFinallyBlock() != null) {
        add(Level.ASK, "收尾", cu, n.getFinallyBlock(),
            "命令被取消時，協程裡的 finally 區塊不會執行，放在裡面的收尾動作會漏掉",
            "取消收尾改寫在 .whenCanceled(...)，自然結束的收尾寫在命令本體最後一行");
      }
      return super.visitTry(n, p);
    }

    /** fork 出去、還在背景跑的命令。 */
    record Forked(String text, boolean settled) {}

    /** await 永不結束的命令、fork 之後又搶同一個機構。 */
    void checkOrder(BlockTree body) {
      new TreePathScanner<Void, Boolean>() {
        Map<String, Forked> forked = new LinkedHashMap<>();

        @Override
        public Void visitBlock(BlockTree b, Boolean more) {
          var list = b.getStatements();
          for (int i = 0; i < list.size(); i++) {
            scan(list.get(i), more || i + 1 < list.size());
          }
          return null;
        }

        @Override
        public Void visitIf(IfTree n, Boolean more) {
          scan(n.getCondition(), true);
          var before = new LinkedHashMap<>(forked);
          scan(n.getThenStatement(), more);
          var afterThen = new LinkedHashMap<>(forked);
          boolean thenCompletes = completes(cu, n.getThenStatement());
          forked = new LinkedHashMap<>(before);
          boolean elseCompletes = true;
          if (n.getElseStatement() != null) {
            scan(n.getElseStatement(), more);
            elseCompletes = completes(cu, n.getElseStatement());
          }
          if (!elseCompletes) {
            forked = thenCompletes ? afterThen : new LinkedHashMap<>();
          } else if (thenCompletes) {
            afterThen.forEach(forked::putIfAbsent);
          }
          return null;
        }

        @Override
        public Void visitSwitch(SwitchTree n, Boolean more) {
          scan(n.getExpression(), true);
          var before = new LinkedHashMap<>(forked);
          var merged = new LinkedHashMap<String, Forked>();
          for (var c : n.getCases()) {
            forked = new LinkedHashMap<>(before);
            if (c.getStatements() != null) {
              var stmts = c.getStatements();
              for (int i = 0; i < stmts.size(); i++) {
                scan(stmts.get(i), more || i + 1 < stmts.size());
              }
            } else if (c.getBody() != null) {
              scan(c.getBody(), more);
            }
            forked.forEach(merged::putIfAbsent);
          }
          forked = merged;
          return null;
        }

        void loop(StatementTree body) {
          scan(body, true);
          scan(body, true); // 第二圈會不會搶到第一圈剛 fork 的
          settle();
        }

        @Override
        public Void visitWhileLoop(WhileLoopTree n, Boolean more) {
          loop(n.getStatement());
          return null;
        }

        @Override
        public Void visitDoWhileLoop(DoWhileLoopTree n, Boolean more) {
          loop(n.getStatement());
          return null;
        }

        @Override
        public Void visitForLoop(ForLoopTree n, Boolean more) {
          loop(n.getStatement());
          return null;
        }

        @Override
        public Void visitEnhancedForLoop(EnhancedForLoopTree n, Boolean more) {
          loop(n.getStatement());
          return null;
        }

        @Override
        public Void visitLambdaExpression(LambdaExpressionTree n, Boolean more) {
          return null;
        }

        /** 中間有等待過，代表 fork 的動作已經執行了一段時間，之後換動作是正常寫法。 */
        void settle() {
          forked.replaceAll((k, f) -> new Forked(f.text, true));
        }

        @Override
        public Void visitMethodInvocation(MethodInvocationTree n, Boolean more) {
          var r = receiver(n);
          if (r != null && isType(cu, r, CORO)) {
            String name = methodName(n);
            if (Boolean.TRUE.equals(more) && blocksForever(cu, n) && !name.equals("park")) {
              add(Level.MUST, "await", cu, n, "await 了一個永遠不會結束的命令，後面的程式永遠不會執行",
                  "持續動作改用 coroutine.fork(...) 放背景；或加上 .withTimeout(...)、.until(...) 讓它會結束");
            }
            boolean fork = name.equals("fork");
            if (fork || name.startsWith("await")) {
              var add = new LinkedHashMap<String, Forked>();
              for (var a : flat(cu, n.getArguments())) {
                Info i = info(cu, a);
                for (String k : union(i.req, i.uses)) {
                  Forked f = forked.get(k);
                  boolean direct = i.req.contains(k);
                  if (f != null && (!f.settled || !fork && direct && i.waitsOnly)) {
                    add(Level.ASK, "搶機構", cu, n,
                        "前面 fork 的 " + f.text + " 也占用" + (shown(k).startsWith("同") ? "" : " ") + shown(k) + "，會被這一行取消" + (f.settled ? "" : "，等於沒有執行"),
                        i.waitsOnly || !fork
                            ? "只是要等條件的話，改用 coroutine.waitUntil(() -> 條件, Seconds.of(秒數))，不要寫成占用機構的命令。刻意要取代的話，在這行加註解 // v3ok:[搶機構] 原因"
                            : "同一個機構一次只能跑一個命令：刪掉其中一個，或在中間等前一個動作完成（await 或 waitUntil）");
                  }
                  if (fork && direct) {
                    add.put(k, new Forked(a.toString(), false));
                  } else if (direct) {
                    forked.remove(k);
                  }
                }
              }
              forked.putAll(add);
            }
            if (!fork && !name.equals("yield")) { // 只讓出一圈，前面的命令還沒真的做事
              settle();
            }
          }
          return super.visitMethodInvocation(n, more);
        }
      }.scan(trees.getPath(cu, body), false);
    }

    /** 同時執行的命令占用同一個機構：官方排程器會直接丟例外。 */
    void checkParallel(MethodInvocationTree n, String own, String name) {
      var all = new ArrayList<ExpressionTree>();
      if (own.equals(CORO) && Set.of("fork", "awaitAll", "awaitAny").contains(name) || own.equals(CMD) && Set.of("parallel", "race").contains(name)) {
        all.addAll(flat(cu, n.getArguments()));
      } else if (own.startsWith("org.wpilib.command3.") && Set.of("alongWith", "raceWith").contains(name) && receiver(n) != null) {
        all.add(receiver(n));
        all.addAll(flat(cu, n.getArguments()));
      } else {
        return;
      }
      var seen = new LinkedHashMap<String, String>();
      for (var a : all) {
        for (String k : info(cu, a).req) {
          String other = seen.putIfAbsent(k, a.toString());
          if (other != null) {
            add(Level.MUST, "搶機構", cu, n, name + " 裡有兩個命令占用" + (shown(k).startsWith("同") ? "" : "同一個機構 ") + shown(k) + "，執行到這裡會丟例外，機器人程式會中斷",
                "同一個機構的動作要分先後：用兩行 coroutine.await(...)，或合併成一個命令");
            return;
          }
        }
      }
    }

    /** 預設指令一定要剛好占用那個機構，否則開機就丟例外。 */
    void checkDefault(MethodInvocationTree n, String own, String name) {
      if (!name.equals("setDefaultCommand")) {
        return;
      }
      var args = n.getArguments();
      ExpressionTree cmd = args.isEmpty() ? null : args.get(args.size() - 1);
      String target = args.size() == 1 && own.equals(MECH) ? recvKey(cu, n) : args.size() == 2 && isType(cu, args.get(0), MECH) ? key(cu, args.get(0)) : null;
      if (cmd == null || !isType(cu, cmd, CMD)) {
        return;
      }
      Info i = info(cu, cmd);
      if (target != null && i.known && !i.req.equals(Set.of(target))) {
        add(Level.MUST, "預設指令", cu, n,
            i.req.contains(target) ? "預設指令除了這個機構還占用了別的機構，執行時會丟例外" : "預設指令沒有占用這個機構，執行時會丟例外，機器人程式會中斷",
            "預設指令要由機構自己的 run(...) 或 runRepeatedly(...) 建立，而且只占用自己");
      }
      var hit = startsMotor(cu, cmd, Map.of(), 0);
      if (hit != null) {
        add(Level.ASK, "預設指令", cu, n, "預設指令會主動輸出（" + hit + "）。沒有人操作時機構也會一直動",
            "預設指令改成停止（輸出 0）或維持目前位置。刻意要怠速的話加 // v3ok:[預設指令] 原因");
      }
    }

    /** 命令本體有沒有固定、不是 0 的電壓或比例輸出。回傳那一段程式碼。 */
    String startsMotor(CompilationUnitTree at, Tree t, Map<Element, Double> env, int depth) {
      if (t == null || depth > 3) {
        return null;
      }
      var hit = new String[1];
      new TreeScanner<Void, Void>() {
        @Override
        public Void visitMethodInvocation(MethodInvocationTree n, Void p) {
          if (hit[0] == null && Set.of("setVoltage", "setThrottle").contains(methodName(n)) && n.getArguments().size() == 1) {
            var a = n.getArguments().get(0);
            Double v = literal(at, a, env);
            if (v != null && v != 0) {
              hit[0] = n.toString();
            }
          }
          MethodTree m = methods.get(element(at, n));
          if (hit[0] == null && m != null && element(at, n) instanceof ExecutableElement ex) {
            var inner = new HashMap<Element, Double>();
            for (int i = 0; i < ex.getParameters().size() && i < n.getArguments().size(); i++) {
              var a = n.getArguments().get(i);
              Double v = literal(at, a, env);
              if (v != null) {
                inner.put(ex.getParameters().get(i), v);
              }
            }
            hit[0] = startsMotor(methodUnits.get(ex), m.getBody(), inner, depth + 1) == null ? null : n.toString();
          }
          return super.visitMethodInvocation(n, p);
        }

        @Override
        public Void visitMemberReference(MemberReferenceTree n, Void p) {
          MethodTree m = methods.get(element(at, n));
          if (hit[0] == null && m != null) {
            hit[0] = startsMotor(methodUnits.get(element(at, n)), m.getBody(), Map.of(), depth + 1);
          }
          return super.visitMemberReference(n, p);
        }
      }.scan(t, null);
      return hit[0];
    }

    Double literal(CompilationUnitTree at, ExpressionTree a, Map<Element, Double> env) {
      Element e = element(at, strip(a));
      return e != null && env.containsKey(e) ? env.get(e) : number(at, a);
    }

    void checkCanceledStarts(MethodInvocationTree n, String own, String name) {
      if (name.equals("whenCanceled") && own.startsWith("org.wpilib.command3.") && n.getArguments().size() == 1) {
        String hit = startsMotor(cu, n.getArguments().get(0), Map.of(), 0);
        if (hit != null) {
          add(Level.MUST, "收尾", cu, n, "whenCanceled 是取消時的收尾，這裡卻讓馬達轉起來（" + hit + "），取消後會停不下來",
              "whenCanceled 裡改成停止馬達");
        }
      }
    }

    /** 命令直接操作機構，卻沒有占用它：預設指令會同時輸出，互相蓋掉。 */
    void checkUnowned(MethodInvocationTree n, Element m) {
      var hit = drivenBy(cu, n, enclosingClass());
      if (hit.isEmpty()) {
        return;
      }
      var owned = new HashSet<String>();
      boolean inside = false;
      for (TreePath p = getCurrentPath(); p != null && p.getParentPath() != null; p = p.getParentPath()) {
        if (p.getLeaf() instanceof MethodTree || p.getLeaf() instanceof ClassTree) {
          break;
        }
        if (!(p.getLeaf() instanceof LambdaExpressionTree l) || !(p.getParentPath().getLeaf() instanceof MethodInvocationTree call)) {
          continue;
        }
        String own = owner(element(cu, call));
        if (!own.startsWith("org.wpilib.command3.")) {
          continue;
        }
        if (methodName(call).equals("whenCanceled") || methodName(call).equals("whenExited")) {
          return; // 收尾停馬達不算搶
        }
        if (Set.of("run", "runRepeatedly", "noRequirements", "executing").contains(methodName(call))) {
          Info i = info(cu, call);
          if (!i.known) {
            return;
          }
          inside = true;
          owned.addAll(i.req);
        }
      }
      if (!inside) {
        return;
      }
      for (String k : hit) {
        if (owned.contains(k)) {
          continue;
        }
        // 子機構：占用上層機構也算有占用
        if (owned.stream().anyMatch(o -> k.startsWith(o + "/"))) {
          continue;
        }
        Element type = mechanismType(n, k);
        boolean def = type != null && hasDefaultInHierarchy(type);
        add(def ? Level.MUST : Level.ASK, "沒占用", cu, n,
            "命令直接操作" + (shown(k).startsWith("同") ? "機構" : " " + shown(k)) + "，但沒有占用它" + (def ? "，輸出會被它的預設指令蓋掉，馬達不會動" : "，可能跟別的命令同時搶馬達"),
            k.equals("this") ? "把 Command.noRequirements(...) 改成 run(...)，命令才會占用這個機構" : "在機構裡寫一個回傳 Command 的方法，流程中改用 coroutine.await(...) 或 fork(...) 呼叫它");
        return;
      }
    }

    Element mechanismType(MethodInvocationTree n, String k) {
      if (k.equals("this")) {
        return enclosingClass();
      }
      for (ExpressionTree r = receiver(n); r != null; ) {
        r = strip(r);
        if (isType(cu, r, MECH) && trees.getTypeMirror(trees.getPath(cu, r)) instanceof DeclaredType d) {
          return d.asElement();
        }
        r = r instanceof MemberSelectTree s ? s.getExpression() : r instanceof MethodInvocationTree c ? receiver(c) : null;
      }
      return null;
    }
    boolean inBackgroundThread() {
      for (TreePath p = getCurrentPath().getParentPath(); p != null; p = p.getParentPath()) {
        Tree leaf = p.getLeaf();
        if (leaf instanceof LambdaExpressionTree) {
          TreePath parent = p.getParentPath();
          if (parent != null) {
            Tree parentLeaf = parent.getLeaf();
            if (parentLeaf instanceof NewClassTree nc) {
              TypeMirror t = trees.getTypeMirror(parent);
              return isType(t, "java.lang.Thread") || isType(t, "org.wpilib.system.Notifier");
            }
            if (parentLeaf instanceof MethodInvocationTree call) {
              String o = owner(element(cu, call));
              String mn = methodName(call);
              if (o.equals("java.lang.Thread") || o.startsWith("java.lang.Thread.Builder")
                  || o.startsWith("java.util.concurrent.Executor") || o.startsWith("java.util.concurrent.ScheduledExecutor") || o.startsWith("java.util.Timer")
                  || o.equals("java.util.concurrent.CompletableFuture")
                  || mn.equals("startPeriodic")) {
                return true;
              }
            }
          }
          return false;
        }
        if (leaf instanceof MethodTree mt) {
          if (mt.getName().contentEquals("run") && mt.getParameters().isEmpty()) {
            TreePath clsPath = p.getParentPath();
            if (clsPath != null && clsPath.getLeaf() instanceof ClassTree) {
              Element cls = trees.getElement(clsPath);
              if (cls != null
                  && (isType(cls.asType(), "java.lang.Thread") || isType(cls.asType(), "java.lang.Runnable"))
                  && !isType(cls.asType(), MECH)
                  && !isType(cls.asType(), "org.wpilib.opmode.OpMode")
                  && !isType(cls.asType(), "org.wpilib.framework.RobotBase")) {
                return true;
              }
            }
          }
          return false;
        }
      }
      return false;
    }

    @Override
    public Void visitMethodInvocation(MethodInvocationTree n, Void p) {
      Element m = element(cu, n);
      String own = owner(m);
      String name = methodName(n);
      if ((own.equals("java.lang.Thread") && (name.equals("sleep") || name.equals("join"))
              || own.equals("org.wpilib.system.Timer") && name.equals("delay")
              || own.equals("java.util.concurrent.TimeUnit") && name.equals("sleep")
              || own.equals("java.util.concurrent.locks.LockSupport") && name.startsWith("park")
              || own.equals("java.util.concurrent.CountDownLatch") && name.equals("await")
              || own.startsWith("java.util.concurrent.") && own.contains("Future") && (name.equals("get") || name.equals("join")))
          && !inBackgroundThread()) {
        add(Level.MUST, "卡住", cu, n, name + " 會讓整台機器人停住，其他機構和按鍵都不會動",
            "在命令裡改用 coroutine.wait(Seconds.of(秒數))");
      }
      if (receiver(n) != null && isType(cu, receiver(n), CORO) && name.equals("waitUntil") && n.getArguments().size() == 1) {
        add(Level.TIP, "逾時", cu, n, "waitUntil 沒有設定逾時，感測器故障或機構卡住時流程會永遠停在這裡",
            "加上逾時參數：coroutine.waitUntil(() -> 條件, Seconds.of(秒數))，並檢查 .timedOut()");
      }
      if (own.equals("org.wpilib.driverstation.MatchState") && name.equals("getAlliance")) {
        checkEarlyAlliance(n);
      }
      if (project.alpha7() && own.equals("org.wpilib.command3.Coroutine.ForkResult") && name.equals("awaitCompletion")) {
        add(Level.MUST, "await", cu, n, "Alpha 7 的 awaitCompletion() 有缺陷：只等一個週期就會繼續，不會等到命令結束",
            "改用 coroutine.await(...) 或 coroutine.awaitAll(...)");
      }
      if (own.equals("org.wpilib.command3.Scheduler") && name.equals("schedule")) {
        checkScheduleInOpModeCtor(n);
      }
      if (own.equals(CMD) && name.equals("andThen") && receiver(n) != null && info(cu, receiver(n)).never) {
        add(Level.MUST, "await", cu, receiver(n), "前面的命令永遠不會結束，andThen 後面的命令永遠不會執行",
            "加上 .withTimeout(...)，或改用協程：fork 持續動作，再 await 其他動作");
      }
      if (own.equals(CMD) && name.equals("sequence")) {
        var args = n.getArguments();
        for (int i = 0; i + 1 < args.size(); i++) {
          if (isType(cu, args.get(i), CMD) && info(cu, args.get(i)).never) {
            add(Level.MUST, "await", cu, args.get(i), "sequence 裡的這個命令永遠不會結束，後面的都不會執行",
                "加上 .withTimeout(...)，或改用協程：fork 持續動作，再 await 其他動作");
          }
        }
      }
      checkParallel(n, own, name);
      checkDefault(n, own, name);
      checkUnowned(n, m);
      checkCanceledStarts(n, own, name);
      checkSuppliers(n, m);
      checkBindingPlace(n, own, name);
      checkCancelOnly(n, own, name);
      return super.visitMethodInvocation(n, p);
    }

    void checkEarlyAlliance(MethodInvocationTree n) {
      for (TreePath p = getCurrentPath().getParentPath(); p != null; p = p.getParentPath()) {
        Tree leaf = p.getLeaf();
        if (leaf instanceof LambdaExpressionTree) {
          return;
        }
        if (leaf instanceof MethodTree mt) {
          if (mt.getReturnType() == null) {
            add(Level.ASK, "聯盟", cu, n,
                "在建構子裡讀 MatchState.getAlliance()，此時可能還沒連上 Driver Station，容易讀到空值",
                "改在 start() 或命令執行當下再呼叫 MatchState.getAlliance()");
          }
          return;
        }
        if (leaf instanceof ClassTree) {
          add(Level.ASK, "聯盟", cu, n,
              "在欄位初始化或 static 區塊讀 MatchState.getAlliance()，開機時尚未連上 Driver Station",
              "改在 start() 或命令執行當下再呼叫 MatchState.getAlliance()");
          return;
        }
      }
    }

    void checkScheduleInOpModeCtor(MethodInvocationTree n) {
      Element cls = enclosingClass();
      if (cls == null || !isType(cls.asType(), "org.wpilib.opmode.OpMode")) {
        return;
      }
      for (TreePath p = getCurrentPath(); p != null; p = p.getParentPath()) {
        if (p.getLeaf() instanceof LambdaExpressionTree) {
          return;
        }
        if (p.getLeaf() instanceof MethodTree mt) {
          if (mt.getReturnType() == null) {
            add(Level.MUST, "排程器", cu, n,
                "在 OpMode 建構子裡排程，Driver Station 選到模式時就會開始跑，那時機器人還沒啟用",
                "移到 start() 裡排程，並在 end() 呼叫 Scheduler.getDefault().cancel(...) 取消");
          }
          return;
        }
      }
    }

    boolean isAxis(MethodInvocationTree x) {
      String o = owner(element(cu, x));
      return AXES.contains(methodName(x)) && (o.startsWith("org.wpilib.command3.button") || o.startsWith("org.wpilib.driverstation"));
    }

    /** 運算式現在就會讀一次搖桿（直接讀，或透過只指定一次的變數）。 */
    boolean readsAxisNow(ExpressionTree e) {
      var hit = new boolean[1];
      new TreeScanner<Void, Void>() {
        @Override
        public Void visitMethodInvocation(MethodInvocationTree x, Void p) {
          hit[0] |= isAxis(x);
          return super.visitMethodInvocation(x, p);
        }

        @Override
        public Void visitIdentifier(IdentifierTree n, Void p) {
          Element el = element(cu, n);
          Val v = single(el);
          if (v != null && v.cu == cu && el.asType().getKind().isPrimitive() && resolving.add(el)) {
            hit[0] |= readsAxisNow(v.expr);
            resolving.remove(el);
          }
          return null;
        }

        @Override
        public Void visitLambdaExpression(LambdaExpressionTree n, Void p) {
          return null;
        }
      }.scan(e, null);
      return hit[0];
    }

    /** 把搖桿的「當下數值」傳進命令，只會讀到一次。 */
    void checkSuppliers(MethodInvocationTree n, Element m) {
      if (!(m instanceof ExecutableElement ex) || !isType(ex.getReturnType(), CMD)) {
        return;
      }
      int where = readAgain(n);
      if (where == 2) {
        return;
      }
      for (int i = 0; i < n.getArguments().size() && i < ex.getParameters().size(); i++) {
        if (!ex.getParameters().get(i).asType().getKind().isPrimitive()) {
          continue;
        }
        var arg = n.getArguments().get(i);
        if (readsAxisNow(arg) && (where == 0 || info(cu, n).never)) {
          add(Level.MUST, "搖桿", cu, arg, "搖桿數值只在建立命令時讀一次，之後推搖桿不會有反應",
              "參數型別改成 DoubleSupplier，呼叫時寫 () -> " + arg + "，在命令裡每次用 getAsDouble() 讀");
        }
      }
    }

    /** 0＝只執行一次；1＝協程裡執行一次；2＝會反覆重讀。 */
    int readAgain(Tree n) {
      for (TreePath p = getCurrentPath().getParentPath(); p != null; p = p.getParentPath()) {
        Tree t = p.getLeaf();
        if (t instanceof WhileLoopTree || t instanceof DoWhileLoopTree || t instanceof ForLoopTree) {
          return 2;
        }
        if (t instanceof LambdaExpressionTree l) {
          return isCoroutineLambda(cu, l) ? 1 : 2;
        }
        if (t instanceof MethodTree mt) {
          return takesCoroutine(mt.getParameters()) ? 1 : 0;
        }
      }
      return 0;
    }

    /** 在命令外面先把搖桿讀進變數，再拿到會重複執行的 lambda 裡用。 */
    @Override
    public Void visitIdentifier(IdentifierTree n, Void p) {
      Element el = element(cu, n);
      Val v = el != null && el.getKind() == ElementKind.LOCAL_VARIABLE && el.asType().getKind().isPrimitive() ? single(el) : null;
      if (v != null && v.cu == cu && readsAxisNow(v.expr)) {
        TreePath decl = trees.getPath(el);
        for (TreePath q = getCurrentPath(); q != null && decl != null; q = q.getParentPath()) {
          if (q.getLeaf() instanceof LambdaExpressionTree l) {
            boolean outside = true;
            for (TreePath d = decl; d != null; d = d.getParentPath()) {
              outside &= d.getLeaf() != l;
            }
            if (outside) {
              add(Level.MUST, "搖桿", cu, n, "變數 " + n + " 在建立命令前就讀好搖桿了，命令執行時不會再更新",
                  "把讀搖桿的程式移到 lambda 裡面，或改傳 DoubleSupplier：() -> " + v.expr);
              break;
            }
          }
        }
      }
      return super.visitIdentifier(n, p);
    }
    void checkBindingPlace(MethodInvocationTree n, String own, String name) {
      boolean binding = own.equals(TRIG) && BINDERS.contains(name) || own.equals(MECH) && name.equals("setDefaultCommand");
      if (!binding) {
        return;
      }
      for (TreePath p = getCurrentPath(); p != null; p = p.getParentPath()) {
        if (p.getLeaf() instanceof MethodTree mt) {
          String where = mt.getName().toString();
          if (where.toLowerCase().endsWith("periodic")) {
            add(Level.MUST, "綁定", cu, n, "在 " + where + "() 裡綁定，每 20 毫秒就會多綁一次",
                "按鍵綁定和預設指令寫在 OpMode 或 Robot 的建構子，只執行一次");
          } else if (Set.of("teleopInit", "autonomousInit", "disabledInit", "start").contains(where)) {
            add(Level.ASK, "綁定", cu, n, "在 " + where + "() 裡綁定，每次啟用都會重複綁一次",
                "移到建構子，只執行一次");
          }
          return;
        }
        if (p.getLeaf() instanceof LambdaExpressionTree) {
          return;
        }
      }
    }

    /** 看名稱或內容像是「停下來」：stop、neutral、輸出 0，或自己寫的方法裡面有這些。 */
    boolean stops(CompilationUnitTree at, MethodInvocationTree n, String sameAs, int depth) {
      String name = methodName(n);
      if (name.equals(sameAs) || name.toLowerCase(Locale.ROOT).matches(".*(stop|neutral|brake|disable|coast|zero|idle|halt).*|.*off")) {
        return true;
      }
      if (OUTPUT.contains(name) && isZero(at, n)) {
        return true;
      }
      MethodTree m = methods.get(element(at, n));
      if (m == null || m.getBody() == null || depth > 2) {
        return false;
      }
      var hit = new boolean[1];
      var cu2 = methodUnits.get(element(at, n));
      new TreeScanner<Void, Void>() {
        @Override
        public Void visitMethodInvocation(MethodInvocationTree x, Void p) {
          hit[0] |= stops(cu2, x, sameAs, depth + 1);
          return super.visitMethodInvocation(x, p);
        }
      }.scan(m.getBody(), null);
      return hit[0];
    }

    /** 1＝停著或還沒啟動，2＝馬達在轉。走過每條路徑，找出「還在轉就結束」的地方。 */
    final class MotorFlow {
      final String stop;
      final Set<Tree> leaks = new LinkedHashSet<>();
      int broke = 0;

      MotorFlow(String stop) {
        this.stop = stop;
      }

      int expr(Tree t, int in) {
        var s = new int[] {in};
        new TreeScanner<Void, Void>() {
          @Override
          public Void visitMethodInvocation(MethodInvocationTree n, Void p) {
            super.visitMethodInvocation(n, p);
            if (stops(cu, n, stop, 0)) {
              s[0] = 1;
            } else if (OUTPUT.contains(methodName(n)) || !drivenBy(cu, n, enclosingClass()).isEmpty()) {
              s[0] = 2;
            }
            return null;
          }

          @Override
          public Void visitLambdaExpression(LambdaExpressionTree n, Void p) {
            return null;
          }
        }.scan(t, null);
        return s[0];
      }

      int run(StatementTree s, int in) {
        if (s == null || in == 0) {
          return in;
        }
        return switch (s) {
          case BlockTree b -> {
            for (var x : b.getStatements()) {
              in = run(x, in);
            }
            yield in;
          }
          case IfTree i -> {
            int c = expr(i.getCondition(), in);
            yield run(i.getThenStatement(), c) | run(i.getElseStatement(), c);
          }
          case WhileLoopTree w -> cycle(w.getStatement(), in, isTrue(w.getCondition()), false);
          case DoWhileLoopTree w -> cycle(w.getStatement(), in, isTrue(w.getCondition()), true);
          case ForLoopTree f -> cycle(f.getStatement(), in, f.getCondition() == null || isTrue(f.getCondition()), false);
          case EnhancedForLoopTree f -> cycle(f.getStatement(), in, false, false);
          case LabeledStatementTree l -> run(l.getStatement(), in);
          case TryTree t -> {
            int r = run(t.getBlock(), in);
            for (var c : t.getCatches()) {
              r |= run(c.getBlock(), in | r);
            }
            yield run(t.getFinallyBlock(), r);
          }
          case SwitchTree w -> {
            int save = broke, r = in;
            broke = 0;
            for (var c : w.getCases()) {
              int k = in;
              if (c.getStatements() != null) {
                for (var x : c.getStatements()) {
                  k = run(x, k);
                }
              } else if (c.getBody() instanceof StatementTree x) {
                k = run(x, in);
              }
              r |= k;
            }
            r |= broke;
            broke = save;
            yield r;
          }
          case BreakTree b -> {
            broke |= in;
            yield 0;
          }
          case ContinueTree c -> 0;
          case ThrowTree t -> 0;
          case ReturnTree r -> {
            if ((in & 2) != 0) {
              leaks.add(r);
            }
            yield 0;
          }
          default -> expr(s, in);
        };
      }

      int cycle(StatementTree body, int in, boolean endless, boolean atLeastOnce) {
        int save = broke;
        broke = 0;
        int out = run(body, in);
        out |= run(body, in | out);
        int r = (endless ? 0 : atLeastOnce ? out : in | out) | broke;
        broke = save;
        return r;
      }
    }

    /** 有寫 whenCanceled 收尾，但命令自然結束（含中途 return）時馬達還在轉，而且機構沒有會停的預設指令。 */
    void checkCancelOnly(MethodInvocationTree n, String own, String name) {
      if (!name.equals("whenCanceled") || n.getArguments().size() != 1) {
        return;
      }
      MethodInvocationTree cur = n;
      while (receiver(cur) instanceof MethodInvocationTree next && !Set.of("run", "executing").contains(methodName(cur))) {
        cur = next;
      }
      if (!Set.of("run", "executing").contains(methodName(cur)) || cur.getArguments().isEmpty()
          || !(cur.getArguments().get(0) instanceof LambdaExpressionTree l) || neverEnds(cu, l)) {
        return;
      }
      String stop = lastCallName(n.getArguments().get(0));
      if (stop == null || Set.of("println", "print", "printf", "log").contains(stop)) {
        return;
      }
      Element mech = enclosingClass();
      if (receiver(cur) != null && !implicitThis(cur) && isType(cu, receiver(cur), MECH)
          && trees.getTypeMirror(trees.getPath(cu, receiver(cur))) instanceof DeclaredType d) {
        mech = d.asElement();
      }
      if (mech != null && hasDefaultInHierarchy(mech)) {
        return;
      }
      var flow = new MotorFlow(stop);
      if (l.getBody() instanceof StatementTree s) {
        if ((flow.run(s, 1) & 2) != 0) {
          add(Level.MUST, "收尾", cu, n, "whenCanceled 只在被取消時執行。命令自然結束時不會執行 " + stop + "，馬達會繼續轉",
              "在命令本體最後一行也呼叫 " + stop + "，兩邊都要有");
        }
        for (Tree r : flow.leaks) {
          add(Level.MUST, "收尾", cu, r, "從這裡提早結束時沒有停馬達（中途 return 不會執行 whenCanceled），馬達會繼續轉",
              "在 return 前先呼叫 " + stop);
        }
      }
    }
    Element enclosingClass() {
      for (TreePath p = getCurrentPath(); p != null; p = p.getParentPath()) {
        if (p.getLeaf() instanceof ClassTree) {
          return trees.getElement(p);
        }
      }
      return null;
    }

    static String lastCallName(ExpressionTree e) {
      if (e instanceof MemberReferenceTree r) {
        return r.getName().toString();
      }
      var hit = new String[1];
      new TreeScanner<Void, Void>() {
        @Override
        public Void visitMethodInvocation(MethodInvocationTree x, Void p) {
          hit[0] = methodName(x);
          return super.visitMethodInvocation(x, p);
        }
      }.scan(e, null);
      return hit[0];
    }
  }

  final class DefaultCommandScanner extends TreePathScanner<Void, Void> {
    final CompilationUnitTree cu;

    DefaultCommandScanner(CompilationUnitTree cu) {
      this.cu = cu;
    }

    @Override
    public Void visitMethodInvocation(MethodInvocationTree n, Void p) {
      if (methodName(n).equals("setDefaultCommand") && n.getArguments().size() == 1) {
        Element target = null;
        if (implicitThis(n)) {
          for (TreePath q = getCurrentPath(); q != null && target == null; q = q.getParentPath()) {
            if (q.getLeaf() instanceof ClassTree) {
              target = trees.getElement(q);
            }
          }
        } else if (trees.getTypeMirror(new TreePath(getCurrentPath(), receiver(n))) instanceof DeclaredType d) {
          target = d.asElement();
        }
        if (target != null) {
          boolean idle =
              n.getArguments().get(0) instanceof MethodInvocationTree c
                  && methodName(c).equals("idle")
                  && owner(element(cu, c)).equals(MECH);
          (idle ? idleDefault : hasDefault).add(target);
        }
      }
      return super.visitMethodInvocation(n, p);
    }
  }

  // ---- 整個專案層級

  void checkPackage(CompilationUnitTree cu) {
    Path src = project.root.resolve("src/main/java");
    Path file = pathOf(cu.getSourceFile());
    if (!Files.isDirectory(src) || !file.startsWith(src)) {
      return;
    }
    Path parent = src.relativize(file).getParent();
    String expected = parent == null ? "" : parent.toString().replace('\\', '/').replace('/', '.');
    String actual = cu.getPackageName() == null ? "" : cu.getPackageName().toString();
    if (!expected.equals(actual)) {
      push(Level.MUST, "套件", file, 1, "第一行是 package " + (actual.isEmpty() ? "（沒寫）" : actual) + "，但檔案放在 " + expected,
          "改成 package " + expected + ";，或把檔案移到對應資料夾");
    }
  }

  void checkMechanisms() {
    var calledPeriodic = new HashSet<Element>();
    for (var cu : units) {
      new TreePathScanner<Void, Void>() {
        @Override
        public Void visitMethodInvocation(MethodInvocationTree n, Void p) {
          if (methodName(n).equals("periodic") && n.getArguments().isEmpty()) {
            Element e = element(cu, n);
            if (e != null && e.getEnclosingElement() != null) {
              calledPeriodic.add(e.getEnclosingElement());
            }
          }
          return super.visitMethodInvocation(n, p);
        }

        @Override
        public Void visitMemberReference(MemberReferenceTree n, Void p) {
          if (n.getName().contentEquals("periodic")) {
            Element e = trees.getElement(getCurrentPath());
            if (e != null && e.getEnclosingElement() != null) {
              calledPeriodic.add(e.getEnclosingElement());
            }
          }
          return super.visitMemberReference(n, p);
        }
      }.scan(new TreePath(cu), null);
    }
    for (var e : classes.entrySet()) {
      Element el = e.getKey();
      ClassTree c = e.getValue();
      var cu = classUnits.get(el);
      if (el.getKind() == ElementKind.INTERFACE || el.getModifiers().contains(javax.lang.model.element.Modifier.ABSTRACT) || !isType(el.asType(), MECH)) {
        continue;
      }
      boolean output = false;
      for (var member : c.getMembers()) {
        if (member instanceof VariableTree v) {
          Element f = element(cu, v);
          if (f != null && isType(f.asType(), "org.wpilib.system.Timer")) {
            add(Level.TIP, "狀態機", cu, v, "機構裡放了 Timer，通常是 v2 的手寫計時",
                "等待時間用 coroutine.wait(...)，等待條件用 coroutine.waitUntil(..., 逾時)");
          }
        } else if (member instanceof MethodTree mt
            && mt.getName().contentEquals("periodic")
            && mt.getParameters().isEmpty()
            && !calledPeriodic.contains(el)) {
          add(Level.ASK, "週期", cu, mt,
              c.getSimpleName() + " 寫了 periodic()，但 v3 的 Mechanism 沒有 periodic()，不會自動執行",
              "把需要定期執行的程式搬到 Robot.robotPeriodic() 呼叫，或改成命令；確定已由外部呼叫時加 // v3ok:[週期] 原因");
        }
      }
      var hit = new boolean[1];
      new TreeScanner<Void, Void>() {
        @Override
        public Void visitMethodInvocation(MethodInvocationTree x, Void p) {
          hit[0] |= receiver(x) != null && OUTPUT.contains(methodName(x));
          return super.visitMethodInvocation(x, p);
        }

        @Override
        public Void visitMemberReference(MemberReferenceTree x, Void p) {
          hit[0] |= OUTPUT.contains(x.getName().toString());
          return super.visitMemberReference(x, p);
        }
      }.scan(c, null);
      output = hit[0];
      boolean overridesIdle =
          c.getMembers().stream()
              .anyMatch(m -> m instanceof MethodTree t && t.getName().contentEquals("idle") && t.getParameters().isEmpty());
      checkHold(el, c, cu);
      if (output && !hasDefaultInHierarchy(el) && !(idleDefault.contains(el) && overridesIdle)) {
        add(Level.ASK, "預設指令", cu, c,
            c.getSimpleName() + (idleDefault.contains(el) ? " 的預設指令是內建 idle()，它只占住機構，不會停馬達" : " 沒有設定預設指令，命令結束後馬達會停在最後的輸出"),
            "寫一個 stop() 命令並在建構子 setDefaultCommand(stop());，重力機構改成維持位置。子機構由上層統一管理時，在 class 那行加 // v3ok:[預設指令] 原因");
      }
    }
  }

  boolean hasDefaultInHierarchy(Element el) {
    for (Element t = el; t instanceof TypeElement te; ) {
      if (hasDefault.contains(t)) {
        return true;
      }
      t = te.getSuperclass() instanceof DeclaredType d ? d.asElement() : null;
    }
    return false;
  }

  void checkScheduler() {
    var runs = new ArrayList<Map.Entry<CompilationUnitTree, Tree>>();
    for (var cu : units) {
      new TreePathScanner<Void, Void>() {
        @Override
        public Void visitMethodInvocation(MethodInvocationTree n, Void p) {
          if (methodName(n).equals("run") && owner(element(cu, n)).equals("org.wpilib.command3.Scheduler")) {
            runs.add(Map.entry(cu, n));
          }
          return super.visitMethodInvocation(n, p);
        }

        @Override
        public Void visitMemberReference(MemberReferenceTree n, Void p) {
          Element e = trees.getElement(getCurrentPath());
          if (n.getName().contentEquals("run") && owner(e).equals("org.wpilib.command3.Scheduler")) {
            runs.add(Map.entry(cu, n));
          }
          return super.visitMemberReference(n, p);
        }
      }.scan(new TreePath(cu), null);
    }
    for (int i = 1; i < runs.size(); i++) {
      add(Level.MUST, "排程器", runs.get(i).getKey(), runs.get(i).getValue(), "Scheduler.run() 出現第 " + (i + 1) + " 次，所有命令每個週期會跑多次",
          "整個專案只留 Robot.robotPeriodic() 裡的那一次");
    }
    if (runs.isEmpty()) {
      for (var e : classes.entrySet()) {
        if (isType(e.getKey().asType(), "org.wpilib.framework.RobotBase") && !e.getKey().getModifiers().contains(javax.lang.model.element.Modifier.ABSTRACT)) {
          add(Level.MUST, "排程器", classUnits.get(e.getKey()), e.getValue(), "沒有呼叫 Scheduler.run()，所有命令和按鍵都不會動",
              "在 robotPeriodic() 裡加 Scheduler.getDefault().run();");
        }
      }
    }
  }

  record NewSite(CompilationUnitTree cu, TreePath path, NewClassTree node, String where) {}

  void checkDuplicates() {
    var sites = new HashMap<String, List<NewSite>>();
    for (var cu : units) {
      new TreePathScanner<Void, Void>() {
        @Override
        public Void visitNewClass(NewClassTree n, Void p) {
          TypeMirror t = trees.getTypeMirror(getCurrentPath());
          if (n.getClassBody() == null && isType(t, MECH) && !usesLocalOrParam(cu, n.getArguments())) {
            String key = t + n.getArguments().toString();
            String here = pathOf(cu.getSourceFile()).getFileName() + " 第 " + cu.getLineMap().getLineNumber(trees.getSourcePositions().getStartPosition(cu, n)) + " 行";
            var list = sites.computeIfAbsent(key, k -> new ArrayList<>());
            var curPath = getCurrentPath();
            for (var prev : list) {
              if (prev.cu != cu || !mutuallyExclusive(prev.path, curPath)) {
                add(Level.MUST, "重複建立", cu, n, "同一個機構建立了兩次（另一個在 " + prev.where + "），CAN ID 會衝突，而且兩個物件不會互斥",
                    "只在 Robot 裡 new 一次，其他地方從 robot 物件取用");
                break;
              }
            }
            list.add(new NewSite(cu, curPath, n, here));
          }
          return super.visitNewClass(n, p);
        }
      }.scan(new TreePath(cu), null);
    }
  }

  boolean usesLocalOrParam(CompilationUnitTree cu, List<? extends ExpressionTree> args) {
    var hit = new boolean[1];
    for (var a : args) {
      new TreeScanner<Void, Void>() {
        @Override
        public Void visitIdentifier(IdentifierTree id, Void p) {
          Element e = element(cu, id);
          if (e != null && (e.getKind() == ElementKind.LOCAL_VARIABLE || e.getKind() == ElementKind.PARAMETER)) {
            hit[0] = true;
          }
          return super.visitIdentifier(id, p);
        }
      }.scan(a, null);
    }
    return hit[0];
  }

  static boolean mutuallyExclusive(TreePath a, TreePath b) {
    List<Tree> pa = pathList(a), pb = pathList(b);
    int common = 0;
    while (common < pa.size() && common < pb.size() && pa.get(common) == pb.get(common)) {
      common++;
    }
    if (common == 0 || common >= pa.size() || common >= pb.size()) {
      return false;
    }
    Tree lca = pa.get(common - 1);
    Tree ca = pa.get(common), cb = pb.get(common);
    if (lca instanceof IfTree it) {
      return (ca == it.getThenStatement() && cb == it.getElseStatement())
          || (cb == it.getThenStatement() && ca == it.getElseStatement());
    }
    if (lca instanceof ConditionalExpressionTree ct) {
      return (ca == ct.getTrueExpression() && cb == ct.getFalseExpression())
          || (cb == ct.getTrueExpression() && ca == ct.getFalseExpression());
    }
    if (lca instanceof SwitchTree sw && ca instanceof CaseTree caseA && cb instanceof CaseTree caseB && caseA != caseB) {
      int ia = sw.getCases().indexOf(caseA);
      int ib = sw.getCases().indexOf(caseB);
      if (ia >= 0 && ib >= 0) {
        int lo = Math.min(ia, ib), hi = Math.max(ia, ib);
        for (int i = lo; i < hi; i++) {
          CaseTree c = sw.getCases().get(i);
          if (c.getStatements() == null) {
            return true; // arrow case 絕不會 fall-through
          }
          var stmts = c.getStatements();
          if (!stmts.isEmpty()) {
            StatementTree last = stmts.get(stmts.size() - 1);
            if (last instanceof BreakTree || last instanceof ReturnTree || last instanceof ThrowTree) {
              return true;
            }
          }
        }
      }
    }
    return false;
  }

  static List<Tree> pathList(TreePath p) {
    var list = new ArrayList<Tree>();
    for (TreePath cur = p; cur != null; cur = cur.getParentPath()) {
      list.add(cur.getLeaf());
    }
    Collections.reverse(list);
    return list;
  }

  void checkOpModes() {
    for (var e : classes.entrySet()) {
      Element el = e.getKey();
      if (!isType(el.asType(), "org.wpilib.opmode.OpMode")) {
        continue;
      }
      var cu = classUnits.get(el);
      ClassTree c = e.getValue();
      checkHoldAndButtons(el, c, cu);
      boolean managesUnbind = unbinds(el);
      boolean definesUnbind = callsUnbind(cu, c);

      if (managesUnbind && !definesUnbind) {
        for (var m : c.getMembers()) {
          if (m instanceof MethodTree mt
              && mt.getName().contentEquals("close")
              && mt.getParameters().isEmpty()
              && mt.getBody() != null
              && !mt.getBody().toString().contains("super.close()")) {
            add(Level.ASK, "重複綁定", cu, mt,
                "覆寫了 close() 卻沒有呼叫 super.close()，離開模式時按鍵綁定和預設指令不會解除",
                "在 close() 裡加上 super.close();");
          }
        }
      }

      for (var m : c.getMembers()) {
        if (!(m instanceof MethodTree mt) || mt.getBody() == null) {
          continue;
        }
        String mName = mt.getName().toString();
        if (mName.toLowerCase().endsWith("periodic")
            || Set.of("teleopInit", "autonomousInit", "disabledInit", "start").contains(mName)) {
          continue; // 已由 checkBindingPlace 回報
        }
        if (!managesUnbind) {
          var hit = new Tree[1];
          new TreeScanner<Void, Void>() {
            @Override
            public Void visitLambdaExpression(LambdaExpressionTree n, Void p) {
              return isCoroutineLambda(cu, n) ? null : super.visitLambdaExpression(n, p);
            }

            @Override
            public Void visitMethodInvocation(MethodInvocationTree n, Void p) {
              if (hit[0] == null && BINDERS.contains(methodName(n)) && owner(element(cu, n)).equals(TRIG)) {
                hit[0] = n;
              }
              return super.visitMethodInvocation(n, p);
            }
          }.scan(mt.getBody(), null);
          if (hit[0] != null) {
            add(Level.ASK, "重複綁定", cu, hit[0],
                "停用再啟用同一個模式時，舊綁定不會消失：一個按鍵會觸發兩次，toggle 會關不掉馬達" + (project.alpha7() ? "；停用時按到按鍵也會生效，一啟用機構就會動" : ""),
                "改成繼承 CommandOpMode（見 .frc-v3/templates），綁定寫成 on(按鍵).onTrue(...)");
          }
        } else if (!definesUnbind) {
          var registeredVars = oldOn(el) ? collectOnRegisteredVars(cu, mt.getBody()) : Set.<Element>of();
          new TreeScanner<Void, Void>() {
            @Override
            public Void visitLambdaExpression(LambdaExpressionTree n, Void p) {
              return isCoroutineLambda(cu, n) ? null : super.visitLambdaExpression(n, p);
            }

            @Override
            public Void visitMethodInvocation(MethodInvocationTree n, Void p) {
              String mn = methodName(n);
              String own = owner(element(cu, n));
              if (BINDERS.contains(mn)
                  && own.equals(TRIG)
                  && !registeredByOn(cu, receiver(n), registeredVars)) {
                add(Level.ASK, "重複綁定", cu, n,
                    "這個按鍵綁定沒有經過 on(...)，停用時按到也會觸發，停用再啟用時也不會解除",
                    "改成 on(按鍵)." + mn + "(...)，其他條件接在 on(...) 後面；刻意要全域有效就寫在 Robot，或加 // v3ok:[重複綁定] 原因");
              }
              if (mn.equals("setDefaultCommand") && own.equals(MECH) && !implicitThis(n)) {
                add(Level.ASK, "預設指令", cu, n,
                    "在 OpMode 裡直接呼叫機構的 setDefaultCommand()，切換到其他模式時不會還原原本的預設指令",
                    "改用 CommandOpMode 提供的 setDefaultCommand(機構, 命令)，關閉模式時會自動還原");
              }
              return super.visitMethodInvocation(n, p);
            }
          }.scan(mt.getBody(), null);
        }
      }
    }
  }

  boolean isCoroutineLambda(CompilationUnitTree cu, LambdaExpressionTree l) {
    for (var v : l.getParameters()) {
      Element e = element(cu, v);
      if (e != null && isType(e.asType(), CORO)) {
        return true;
      }
    }
    return false;
  }

  Set<Element> collectOnRegisteredVars(CompilationUnitTree cu, BlockTree body) {
    var vars = new HashSet<Element>();
    new TreeScanner<Void, Void>() {
      @Override
      public Void visitMethodInvocation(MethodInvocationTree n, Void p) {
        if (methodName(n).equals("on") && implicitThis(n) && n.getArguments().size() == 1) {
          Element e = element(cu, n.getArguments().get(0));
          if (e != null) {
            vars.add(e);
          }
        }
        return super.visitMethodInvocation(n, p);
      }
    }.scan(body, null);
    return vars;
  }

  boolean registeredByOn(CompilationUnitTree cu, ExpressionTree expr, Set<Element> registeredVars) {
    while (expr instanceof ParenthesizedTree p) {
      expr = p.getExpression();
    }
    if (expr instanceof MethodInvocationTree m) {
      String name = methodName(m);
      if (name.equals("on") && implicitThis(m)) {
        return true;
      }
      // on(a).debounce(...)、on(a).and(on(b)) 跟 on(a) 共用同一個事件迴圈
      if (receiver(m) != null && (BINDERS.contains(name) || isType(cu, m, TRIG) && isType(cu, receiver(m), TRIG))) {
        return registeredByOn(cu, receiver(m), registeredVars);
      }
      return false;
    }
    if (expr instanceof IdentifierTree || expr instanceof MemberSelectTree) {
      Element el = element(cu, expr);
      if (el != null && registeredVars.contains(el)) {
        return true;
      }
      if (el != null && (el.getKind() == ElementKind.LOCAL_VARIABLE || el.getKind() == ElementKind.FIELD)) {
        TreePath p = trees.getPath(el);
        if (p != null && p.getLeaf() instanceof VariableTree v && v.getInitializer() != null) {
          return registeredByOn(p.getCompilationUnit(), v.getInitializer(), registeredVars);
        }
      }
    }
    return false;
  }

  /** 真的有呼叫 Trigger.unbind() 或 cancelAll() 才算有自己清理；註解或變數名稱不算。 */
  boolean callsUnbind(CompilationUnitTree cu, ClassTree c) {
    var hit = new boolean[1];
    new TreeScanner<Void, Void>() {
      @Override
      public Void visitMethodInvocation(MethodInvocationTree n, Void p) {
        String own = owner(element(cu, n));
        hit[0] |= methodName(n).equals("unbind") && (own.equals(TRIG) || own.equals("org.wpilib.event.EventLoop"));
        return super.visitMethodInvocation(n, p);
      }

      @Override
      public Void visitMemberReference(MemberReferenceTree n, Void p) {
        hit[0] |= n.getName().contentEquals("unbind") && owner(element(cu, n)).equals(TRIG);
        return super.visitMemberReference(n, p);
      }
    }.scan(c, null);
    return hit[0];
  }

  /** 專案裡的 on(Trigger) 方法（可能寫在上層類別）。 */
  MethodTree onMethod(Element type) {
    for (Element t = type; t instanceof TypeElement te; t = te.getSuperclass() instanceof DeclaredType d ? d.asElement() : null) {
      ClassTree c = classes.get(t);
      if (c != null) {
        for (var m : c.getMembers()) {
          if (m instanceof MethodTree mt && mt.getName().contentEquals("on") && mt.getParameters().size() == 1 && mt.getBody() != null) {
            return mt;
          }
        }
      }
    }
    return null;
  }

  /** 舊版 CommandOpMode 的 on(...) 直接回傳原本的按鍵，沒有擋停用狀態。 */
  boolean oldOn(Element type) {
    MethodTree m = onMethod(type);
    return m != null && m.getBody().getStatements().stream().anyMatch(s -> s instanceof ReturnTree r && r.getExpression() != null
        && strip(r.getExpression()).toString().equals(m.getParameters().get(0).getName().toString()));
  }

  void checkHoldAndButtons(Element el, ClassTree c, CompilationUnitTree cu) {
    for (var m : c.getMembers()) {
      if (m instanceof MethodTree mt && mt == onMethod(el) && oldOn(el)) {
        add(Level.ASK, "停用", cu, mt, c.getSimpleName() + " 是舊版範本：停用時按到按鍵也會觸發，一啟用機構就會動",
            "換成工具包 .frc-v3/templates 裡新的 CommandOpMode.java");
      }
    }
    if (!project.alpha7() || oldOn(el)) {
      return;
    }
    new TreeScanner<Void, Void>() {
      @Override
      public Void visitMethodInvocation(MethodInvocationTree n, Void p) {
        if (methodName(n).equals("on") && implicitThis(n) && n.getArguments().size() == 1 && onMethod(el) != null
            && strip(n.getArguments().get(0)) instanceof MethodInvocationTree a && receiver(a) != null
            && isType(cu, a, TRIG) && isType(cu, receiver(a), TRIG)) {
          add(Level.ASK, "按鍵失效", cu, a, "條件先組合好才放進 on(...)。Alpha 7 切換過模式再回來後，這個按鍵會沒有反應",
              "on(...) 只放按鍵本身，其他條件接在後面：on(" + receiver(a) + ")." + methodName(a) + "(...)");
        }
        return super.visitMethodInvocation(n, p);
      }
    }.scan(c, null);
  }

  boolean unbinds(Element type) {
    for (Element t = type; t instanceof TypeElement te && te.getSuperclass() != null; ) {
      ClassTree c = classes.get(t);
      if (c != null && callsUnbind(classUnits.get(t), c)) {
        return true;
      }
      t = te.getSuperclass() instanceof DeclaredType d ? d.asElement() : null;
      if (t == null) {
        return false;
      }
    }
    return false;
  }

  // ---- 重複的 CAN ID／PWM 腳位

  static final Map<String, String> FAMILY =
      Map.ofEntries(
          Map.entry("SparkMax", "SPARK"), Map.entry("SparkFlex", "SPARK"), Map.entry("TalonFX", "TalonFX"), Map.entry("TalonFXS", "TalonFX"),
          Map.entry("CANcoder", "CANcoder"), Map.entry("Pigeon2", "Pigeon2"), Map.entry("CANrange", "CANrange"), Map.entry("CANdi", "CANdi"),
          Map.entry("CANdle", "CANdle"), Map.entry("TalonSRX", "TalonSRX"), Map.entry("VictorSPX", "VictorSPX"), Map.entry("Canandmag", "Canandmag"),
          Map.entry("Canandgyro", "Canandgyro"), Map.entry("Canandcolor", "Canandcolor"), Map.entry("DigitalInput", "DIO"), Map.entry("DigitalOutput", "DIO"));

  record Device(String where, TreePath path, CompilationUnitTree cu, String type) {}

  void checkDevices() {
    var seen = new HashMap<String, List<Device>>();
    for (var cu : units) {
      new TreePathScanner<Void, Void>() {
        @Override
        public Void visitNewClass(NewClassTree n, Void p) {
          devices(cu, n, Map.of(), 0, cu, getCurrentPath(), seen);
          return super.visitNewClass(n, p);
        }
      }.scan(new TreePath(cu), null);
    }
  }

  static String typeName(NewClassTree n) {
    String t = n.getIdentifier().toString().replaceAll("<.*", "");
    return t.substring(t.lastIndexOf('.') + 1);
  }

  /** env：建構子參數 → 呼叫端傳入的值（數字或匯流排文字）。 */
  void devices(CompilationUnitTree cu, NewClassTree n, Map<Element, Object> env, int depth, CompilationUnitTree siteCu, TreePath site, Map<String, List<Device>> seen) {
    String type = typeName(n);
    String family = FAMILY.getOrDefault(type, type.startsWith("PWM") ? "PWM" : null);
    if (family != null) {
      Object id = null;
      String bus = "預設";
      for (var a : n.getArguments()) {
        Object v = value(cu, a, env);
        TypeMirror t = trees.getTypeMirror(trees.getPath(cu, a));
        if (id == null && t != null && t.getKind() == TypeKind.INT) {
          if (!(v instanceof Double)) {
            return; // 看不出來的 ID 不猜
          }
          id = v;
        } else if (t != null && t.toString().matches(".*(CANPort|CANBus|String)")) {
          bus = String.valueOf(v);
        }
      }
      if (id == null || depth > 0 && n.getArguments().stream().noneMatch(a -> env.containsKey(element(cu, strip(a))))) {
        return;
      }
      int num = ((Double) id).intValue();
      String where = pathOf(siteCu.getSourceFile()).getFileName() + " 第 " + siteCu.getLineMap().getLineNumber(trees.getSourcePositions().getStartPosition(siteCu, site.getLeaf())) + " 行";
      var list = seen.computeIfAbsent(family + "|" + bus + "|" + num, k -> new ArrayList<>());
      for (Device d : list) {
        if (d.path.getLeaf() != site.getLeaf() && (d.cu != siteCu || !mutuallyExclusive(d.path, site))) {
          boolean sameClass = d.cu == siteCu && classOf(d.path) == classOf(site);
          boolean can = !family.equals("PWM") && !family.equals("DIO");
          add(sameClass ? Level.MUST : Level.ASK, "重複編號", siteCu, site.getLeaf(),
              type + " 的 " + (can ? "CAN ID " : "腳位 ") + num + " 已經用過了（" + d.where + "），兩個物件會同時控制同一顆" + (can ? "，或建立時就出錯" : ""),
              "核對實際編號後改成不重複的號碼。編號要跟硬體一致，不要自己猜" + (sameClass ? "" : "；兩個類別不會同時使用（例如兩台不同機器人）就加 // v3ok:[重複編號] 原因"));
          break;
        }
      }
      list.add(new Device(where, site, siteCu, type));
      return;
    }
    Element ctor = element(cu, n);
    MethodTree t = methods.get(ctor);
    if (depth > 3 || t == null || t.getBody() == null || !(ctor instanceof ExecutableElement ex) || n.getArguments().isEmpty()) {
      return;
    }
    var inner = new HashMap<Element, Object>();
    for (int i = 0; i < ex.getParameters().size() && i < n.getArguments().size(); i++) {
      Object v = value(cu, n.getArguments().get(i), env);
      if (v != null) {
        inner.put(ex.getParameters().get(i), v);
      }
    }
    var cu2 = methodUnits.get(ctor);
    new TreeScanner<Void, Void>() {
      @Override
      public Void visitNewClass(NewClassTree x, Void p) {
        devices(cu2, x, inner, depth + 1, siteCu, site, seen);
        return super.visitNewClass(x, p);
      }
    }.scan(t.getBody(), null);
  }

  static Tree classOf(TreePath p) {
    for (; p != null; p = p.getParentPath()) {
      if (p.getLeaf() instanceof ClassTree c) {
        return c;
      }
    }
    return null;
  }

  Object value(CompilationUnitTree cu, ExpressionTree e, Map<Element, Object> env) {
    e = strip(e);
    Element el = element(cu, e);
    if (el != null && env.containsKey(el)) {
      return env.get(el);
    }
    Double d = number(cu, e);
    if (d != null) {
      return d;
    }
    Val v = single(el);
    if (v != null && !(v.expr instanceof IdentifierTree) && resolving.add(el)) {
      Object r = value(v.cu, v.expr, env);
      resolving.remove(el);
      return r;
    }
    if (el != null && el.getKind() == ElementKind.PARAMETER) {
      return "P@" + id(el);
    }
    return e.toString().replaceAll("^(\\w+\\.)*(?=[A-Z]\\w*\\.)", "");
  }

  // ---- 同一個按鍵綁兩個會互搶的命令；停用時的殘留

  static final Set<String> RISING = Set.of("onTrue", "whileTrue", "toggleOnTrue", "retryWhileTrue");

  record Bound(TreePath path, CompilationUnitTree cu, Info info, String text) {}

  String triggerKey(CompilationUnitTree cu, ExpressionTree e) {
    e = strip(e);
    if (e instanceof MethodInvocationTree m) {
      String n = methodName(m);
      if (BINDERS.contains(n) && receiver(m) != null) {
        return triggerKey(cu, receiver(m));
      }
      if (n.equals("on") && m.getArguments().size() == 1) {
        return triggerKey(cu, m.getArguments().get(0));
      }
      String base = receiver(m) == null ? "" : isType(cu, receiver(m), TRIG) ? triggerKey(cu, receiver(m)) : key(cu, receiver(m));
      return base == null ? null : base + "." + n + m.getArguments();
    }
    Element el = element(cu, e);
    Val v = single(el);
    if (v != null && strip(v.expr) instanceof MethodInvocationTree) {
      return triggerKey(v.cu, v.expr);
    }
    return key(cu, e);
  }

  void checkDoubleBinding() {
    boolean robot = classes.keySet().stream().anyMatch(c -> isType(c.asType(), "org.wpilib.framework.RobotBase"));
    var told = new boolean[1];
    for (var cu : units) {
      var seen = new HashMap<String, List<Bound>>();
      new TreePathScanner<Void, Void>() {
        @Override
        public Void visitMethodInvocation(MethodInvocationTree n, Void p) {
          super.visitMethodInvocation(n, p);
          String name = methodName(n);
          if (!BINDERS.contains(name) || !owner(element(cu, n)).equals(TRIG) || n.getArguments().size() != 1 || receiver(n) == null) {
            return null;
          }
          var cmd = n.getArguments().get(0);
          Info i = info(cu, cmd);
          if (robot && !told[0] && project.alpha7() && (name.startsWith("toggle") || name.equals("onTrue") && i.never) && !insideOpMode(getCurrentPath())) {
            told[0] = true;
            add(Level.TIP, "停用", cu, n, "停用時按到這個按鍵，命令一樣會排進去，一啟用機構就會動",
                "綁定寫在 CommandOpMode 的 on(按鍵) 裡，停用時不會觸發");
          }
          String k = triggerKey(cu, receiver(n));
          if (k == null) {
            return null;
          }
          var here = getCurrentPath();
          var list = seen.computeIfAbsent(System.identityHashCode(classOf(here)) + (RISING.contains(name) ? "+" : "-") + k, x -> new ArrayList<>());
          for (Bound b : list) {
            var both = union(b.info.req, b.info.uses);
            both.retainAll(union(i.req, i.uses));
            if (!both.isEmpty() && !mutuallyExclusive(b.path, here)) {
              add(Level.ASK, "搶機構", cu, cmd, "同一個按鍵同時啟動兩個命令，都要用" + (shown(both.iterator().next()).startsWith("同") ? "同一個機構" : " " + shown(both.iterator().next())) + "，另一個（" + b.text + "）會立刻被取消",
                  "一個按鍵只綁一個命令；兩個動作要一起做就寫成一個流程。放開時的動作用 onFalse");
              break;
            }
          }
          list.add(new Bound(here, cu, i, cmd.toString()));
          return null;
        }
      }.scan(new TreePath(cu), null);
    }
  }

  boolean insideOpMode(TreePath p) {
    for (; p != null; p = p.getParentPath()) {
      if (p.getLeaf() instanceof ClassTree) {
        Element e = trees.getElement(p);
        if (e != null && isType(e.asType(), "org.wpilib.opmode.OpMode")) {
          return true;
        }
      }
    }
    return false;
  }

  static boolean mentionsState(ClassTree c) {
    String s = c.toString();
    return s.contains("isEnabled") || s.contains("isDisabled") || s.contains("disabled");
  }

  /** 停用後目標殘留：預設指令維持在一個會被改動的目標位置，但停用時沒有重新同步。 */
  void checkHold(Element el, ClassTree c, CompilationUnitTree cu) {
    if (mentionsState(c)) {
      return;
    }
    new TreeScanner<Void, Void>() {
      @Override
      public Void visitMethodInvocation(MethodInvocationTree n, Void p) {
        if (methodName(n).equals("setPosition") && n.getArguments().size() == 1 && isOutput(cu, n)) {
          Element f = element(cu, strip(n.getArguments().get(0)));
          if (f != null && f.getKind() == ElementKind.FIELD && !f.getModifiers().contains(Modifier.FINAL) && el.equals(f.getEnclosingElement())
              && assigned.getOrDefault(f, List.of()).size() > 1 && hasDefault.contains(el)) {
            add(Level.TIP, "停用", cu, n, "目標位置 " + f.getSimpleName() + " 停用後還留著。停用時手動推過機構，下次一啟用就會立刻衝回舊目標",
                "停用時讓目標跟著目前位置（見範本 Arm.java 的 followWhileDisabled，用 Scheduler.addPeriodic 執行，不要寫在命令裡）");
          }
        }
        return super.visitMethodInvocation(n, p);
      }
    }.scan(c, null);
  }
}
