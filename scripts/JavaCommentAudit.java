import com.sun.source.doctree.DocCommentTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.util.DocTrees;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;

import javax.tools.JavaCompiler;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * 使用 JDK 编译器语法树检查生产代码中的类型、构造器和方法是否具有中文 Javadoc。
 */
public final class JavaCommentAudit {
    /**
     * 工具入口不允许创建实例。
     */
    private JavaCommentAudit() {
    }

    /**
     * 扫描工程中的生产源码并执行注释门禁。
     *
     * @param arguments 第一个参数为工程根目录
     * @throws Exception 无法发现或解析源码时终止门禁
     */
    public static void main(String[] arguments) throws Exception {
        if (arguments.length != 1) {
            throw new IllegalArgumentException("必须提供工程根目录");
        }
        Path root = Path.of(arguments[0]).toAbsolutePath().normalize();
        List<File> sourceFiles = discoverSourceFiles(root);

        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IllegalStateException("当前环境缺少 JDK 编译器，无法执行注释门禁");
        }

        List<String> errors = new ArrayList<>();
        try (StandardJavaFileManager fileManager = compiler.getStandardFileManager(
                null,
                Locale.ROOT,
                StandardCharsets.UTF_8
        )) {
            JavacTask task = (JavacTask) compiler.getTask(
                    null,
                    fileManager,
                    null,
                    List.of("-proc:none"),
                    null,
                    fileManager.getJavaFileObjectsFromFiles(sourceFiles)
            );
            Iterable<? extends CompilationUnitTree> units = task.parse();
            DocTrees docTrees = DocTrees.instance(task);
            Trees trees = Trees.instance(task);

            for (CompilationUnitTree unit : units) {
                scanUnit(unit, docTrees, trees, errors);
            }
        }

        if (!errors.isEmpty()) {
            errors.forEach(error -> System.err.println("ERROR " + error));
            throw new IllegalStateException("JAVA COMMENT AUDIT FAILED：" + errors.size() + " 个问题");
        }
        System.out.println("JAVA COMMENT AUDIT PASSED");
    }

    /**
     * 查找所有 Maven 模块的生产 Java 源码，并排除构建产物目录。
     */
    private static List<File> discoverSourceFiles(Path root) throws Exception {
        try (Stream<Path> paths = Files.walk(root)) {
            return paths
                    .filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".java"))
                    .filter(JavaCommentAudit::isMainSource)
                    .sorted(Comparator.comparing(Path::toString))
                    .map(Path::toFile)
                    .toList();
        }
    }

    /**
     * 判断文件是否位于模块的 {@code src/main/java} 目录下。
     */
    private static boolean isMainSource(Path path) {
        String normalized = path.toString().replace('\\', '/');
        return normalized.contains("/src/main/java/")
                && !normalized.contains("/target/")
                && !normalized.contains("/.build/");
    }

    /**
     * 扫描一个编译单元中的命名类型、构造器和方法。
     */
    private static void scanUnit(
            CompilationUnitTree unit,
            DocTrees docTrees,
            Trees trees,
            List<String> errors
    ) {
        new TreePathScanner<Void, Void>() {
            @Override
            public Void visitClass(ClassTree classTree, Void unused) {
                // 匿名类没有稳定名称，也不存在对外可查阅的类型契约，因此不纳入类型注释门禁。
                if (!classTree.getSimpleName().toString().isBlank()) {
                    checkComment(
                            unit,
                            classTree,
                            "类型 " + classTree.getSimpleName(),
                            docTrees.getDocCommentTree(getCurrentPath()),
                            trees,
                            errors
                    );
                }
                return super.visitClass(classTree, unused);
            }

            @Override
            public Void visitMethod(MethodTree methodTree, Void unused) {
                String displayName = methodTree.getName().contentEquals("<init>")
                        ? "构造器"
                        : "方法 " + methodTree.getName();
                checkComment(
                        unit,
                        methodTree,
                        displayName,
                        docTrees.getDocCommentTree(getCurrentPath()),
                        trees,
                        errors
                );
                return super.visitMethod(methodTree, unused);
            }
        }.scan(unit, null);
    }

    /**
     * 检查声明是否具有包含中文说明的 Javadoc。
     */
    private static void checkComment(
            CompilationUnitTree unit,
            com.sun.source.tree.Tree tree,
            String declaration,
            DocCommentTree comment,
            Trees trees,
            List<String> errors
    ) {
        long position = trees.getSourcePositions().getStartPosition(unit, tree);
        long line = unit.getLineMap().getLineNumber(position);
        String source = Path.of(unit.getSourceFile().toUri()).toString();
        if (comment == null) {
            errors.add(source + ":" + line + "：" + declaration + " 缺少 Javadoc");
            return;
        }
        if (!containsChinese(comment.toString())) {
            errors.add(source + ":" + line + "：" + declaration + " 的 Javadoc 缺少中文说明");
        }
    }

    /**
     * 同时识别真实中文码点和 Javac 在部分环境中产生的 Unicode 转义形式。
     */
    private static boolean containsChinese(String text) {
        if (text.codePoints().anyMatch(JavaCommentAudit::isChineseCodePoint)) {
            return true;
        }
        for (int index = 0; index + 5 < text.length(); index++) {
            if (text.charAt(index) != '\\' || text.charAt(index + 1) != 'u') {
                continue;
            }
            int firstHexIndex = index + 2;
            while (firstHexIndex < text.length() && text.charAt(firstHexIndex) == 'u') {
                firstHexIndex++;
            }
            if (firstHexIndex + 4 > text.length()) {
                continue;
            }
            int codePoint = 0;
            boolean valid = true;
            for (int offset = 0; offset < 4; offset++) {
                int digit = Character.digit(text.charAt(firstHexIndex + offset), 16);
                if (digit < 0) {
                    valid = false;
                    break;
                }
                codePoint = (codePoint << 4) | digit;
            }
            if (valid && isChineseCodePoint(codePoint)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 判断码点是否位于常用汉字或兼容汉字区间。
     */
    private static boolean isChineseCodePoint(int codePoint) {
        return (codePoint >= 0x3400 && codePoint <= 0x4DBF)
                || (codePoint >= 0x4E00 && codePoint <= 0x9FFF)
                || (codePoint >= 0xF900 && codePoint <= 0xFAFF);
    }
}
