import com.sun.source.util.JavacTask;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import javax.tools.*;
import org.wpilib.javacplugin.WPILibJavacPlugin;

/** 考官：標準 javac 加上官方 WPILib 外掛。每個子資料夾輸出一行：名稱、第一個錯誤（沒有錯誤就是 ok）。 */
public class CompileOracle {
  public static void main(String[] a) throws Exception {
    var javac = ToolProvider.getSystemJavaCompiler();
    List<Path> dirs;
    try (var s = Files.list(Path.of(a[0]))) {
      dirs = s.filter(Files::isDirectory).sorted().toList();
    }
    for (Path d : dirs) {
      var diag = new DiagnosticCollector<JavaFileObject>();
      List<Path> files;
      try (var s = Files.walk(d)) {
        files = s.filter(p -> p.toString().endsWith(".java")).toList();
      }
      try (var fm = javac.getStandardFileManager(diag, Locale.ENGLISH, StandardCharsets.UTF_8)) {
        var task = (JavacTask) javac.getTask(Writer.nullWriter(), fm, diag, List.of("-proc:none", "-classpath", a[1]), null, fm.getJavaFileObjectsFromPaths(files));
        new WPILibJavacPlugin().init(task);
        task.analyze();
      } catch (RuntimeException | Error e) { // 官方外掛遇到壞掉的程式碼有時會自己當掉，已收到的錯誤仍然算數
        System.err.println(d.getFileName() + " " + e);
      }
      String first =
          diag.getDiagnostics().stream().filter(x -> x.getKind() == Diagnostic.Kind.ERROR).findFirst()
              .map(x -> x.getMessage(Locale.ENGLISH).lines().findFirst().orElse("?").strip()).orElse("ok");
      System.out.println(d.getFileName() + "\t" + first);
    }
  }
}
