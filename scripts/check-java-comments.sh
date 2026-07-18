#!/usr/bin/env bash
set -euo pipefail

# 固定 UTF-8 运行环境，避免受宿主机 POSIX 默认编码影响。
export LC_ALL=C.utf8

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
BUILD_DIR="$ROOT/.build/v3-comment-audit"
SOURCE_LIST="$BUILD_DIR/sources.list"

rm -rf "$BUILD_DIR"
mkdir -p "$BUILD_DIR/classes"

find "$ROOT" -type f \
  \( -path '*/src/main/java/*.java' -o -path '*/src/main/java/**/*.java' \) \
  | grep -v '/target/' \
  | grep -v '/\.build/' \
  | sort > "$SOURCE_LIST"

cat > "$BUILD_DIR/JavaCommentAudit.java" <<'JAVA'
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
import java.util.List;
import java.util.Locale;

/**
 * 使用 JDK 编译器语法树检查所有显式类型、构造器和方法是否具有中文 Javadoc。
 */
public final class JavaCommentAudit {
    private JavaCommentAudit() {
    }

    public static void main(String[] args) throws Exception {
        Path sourceList = Path.of(args[0]);
        List<File> sourceFiles = new ArrayList<>();
        for (String source : Files.readAllLines(sourceList, StandardCharsets.UTF_8)) {
            if (!source.isBlank()) {
                sourceFiles.add(Path.of(source).toFile());
            }
        }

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
        }

        if (!errors.isEmpty()) {
            errors.forEach(error -> System.err.println("ERROR " + error));
            System.err.println("V3 JAVA COMMENT AUDIT FAILED：" + errors.size() + " 个问题");
            System.exit(1);
        }
        System.out.println("V3 JAVA COMMENT AUDIT PASSED");
    }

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

    private static boolean containsChinese(String text) {
        // Javac 的 DocCommentTree 在部分运行环境会把中文序列化为反斜杠加 uXXXX，
        // 因此这里同时识别真实码点和转义后的基本多文种平面码点。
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

    private static boolean isChineseCodePoint(int codePoint) {
        return (codePoint >= 0x3400 && codePoint <= 0x4DBF)
                || (codePoint >= 0x4E00 && codePoint <= 0x9FFF)
                || (codePoint >= 0xF900 && codePoint <= 0xFAFF);
    }
}
JAVA

javac --release 21 -encoding UTF-8 -d "$BUILD_DIR/classes" "$BUILD_DIR/JavaCommentAudit.java"
java -Dfile.encoding=UTF-8 -Dsun.stdout.encoding=UTF-8 -Dsun.stderr.encoding=UTF-8 \
  -cp "$BUILD_DIR/classes" JavaCommentAudit "$SOURCE_LIST"
