#!/usr/bin/env bash
set -euo pipefail

# 固定 UTF-8 编译和输出环境，确保中文注释及验收名称在不同宿主机上一致。
export LC_ALL=C.utf8

# 在不访问 Maven Central 的情况下编译 Runtime 核心，并执行确定性 Harness 验收。
# SLF4J 仅使用最小编译桩；真实应用仍由 Spring Boot 的 Logback 后端提供日志实现。
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
BUILD_DIR="${ROOT}/.build/v3-runtime-acceptance"

rm -rf "${BUILD_DIR}"
mkdir -p \
  "${BUILD_DIR}/stubs-src/org/slf4j" \
  "${BUILD_DIR}/stubs" \
  "${BUILD_DIR}/logging" \
  "${BUILD_DIR}/domain" \
  "${BUILD_DIR}/model" \
  "${BUILD_DIR}/tool" \
  "${BUILD_DIR}/runtime" \
  "${BUILD_DIR}/fake" \
  "${BUILD_DIR}/test"

cat > "${BUILD_DIR}/stubs-src/org/slf4j/Logger.java" <<'JAVA'
package org.slf4j;
public interface Logger {
    default boolean isDebugEnabled() { return false; }
    default void debug(String format, Object... arguments) { }
    default void info(String format, Object... arguments) { }
    default void warn(String format, Object... arguments) { }
    default void error(String format, Object... arguments) { }
}
JAVA

cat > "${BUILD_DIR}/stubs-src/org/slf4j/LoggerFactory.java" <<'JAVA'
package org.slf4j;
public final class LoggerFactory {
    private static final Logger NO_OP = new Logger() { };
    private LoggerFactory() { }
    public static Logger getLogger(Class<?> owner) { return NO_OP; }
}
JAVA

cat > "${BUILD_DIR}/stubs-src/org/slf4j/MDC.java" <<'JAVA'
package org.slf4j;
import java.util.HashMap;
import java.util.Map;
public final class MDC {
    private static final ThreadLocal<Map<String, String>> VALUES =
            ThreadLocal.withInitial(HashMap::new);
    private MDC() { }
    public static String get(String key) { return VALUES.get().get(key); }
    public static void put(String key, String value) { VALUES.get().put(key, value); }
    public static void remove(String key) { VALUES.get().remove(key); }
}
JAVA

compile_module() {
  local source_dir="$1"
  local classpath="$2"
  local output_dir="$3"
  local source_list="$4"

  find "${source_dir}" -name '*.java' -print | sort > "${source_list}"
  if [[ -n "${classpath}" ]]; then
    javac -encoding UTF-8 -Xlint:all -Werror -cp "${classpath}" -d "${output_dir}" @"${source_list}"
  else
    javac -encoding UTF-8 -Xlint:all -Werror -d "${output_dir}" @"${source_list}"
  fi
}

compile_module \
  "${BUILD_DIR}/stubs-src" \
  "" \
  "${BUILD_DIR}/stubs" \
  "${BUILD_DIR}/stub-sources.txt"

compile_module \
  "${ROOT}/infinity-common-logging/src/main/java" \
  "${BUILD_DIR}/stubs" \
  "${BUILD_DIR}/logging" \
  "${BUILD_DIR}/logging-sources.txt"

compile_module \
  "${ROOT}/agent-domain/src/main/java" \
  "" \
  "${BUILD_DIR}/domain" \
  "${BUILD_DIR}/domain-sources.txt"

compile_module \
  "${ROOT}/model-spi/src/main/java" \
  "${BUILD_DIR}/domain" \
  "${BUILD_DIR}/model" \
  "${BUILD_DIR}/model-sources.txt"

compile_module \
  "${ROOT}/tool-spi/src/main/java" \
  "${BUILD_DIR}/domain" \
  "${BUILD_DIR}/tool" \
  "${BUILD_DIR}/tool-sources.txt"

CORE_CP="${BUILD_DIR}/stubs:${BUILD_DIR}/logging:${BUILD_DIR}/domain:${BUILD_DIR}/model:${BUILD_DIR}/tool"
compile_module \
  "${ROOT}/agent-runtime/src/main/java" \
  "${CORE_CP}" \
  "${BUILD_DIR}/runtime" \
  "${BUILD_DIR}/runtime-sources.txt"

compile_module \
  "${ROOT}/model-fake/src/main/java" \
  "${BUILD_DIR}/domain:${BUILD_DIR}/model" \
  "${BUILD_DIR}/fake" \
  "${BUILD_DIR}/fake-sources.txt"

TEST_CP="${CORE_CP}:${BUILD_DIR}/runtime:${BUILD_DIR}/fake"
javac -encoding UTF-8 -Xlint:all -Werror \
  -cp "${TEST_CP}" \
  -d "${BUILD_DIR}/test" \
  "${ROOT}/agent-runtime/src/test/java/dev/infinityagent/runtime/api/RuntimeAcceptanceMain.java"

java \
  -Dfile.encoding=UTF-8 \
  -Dsun.stdout.encoding=UTF-8 \
  -Dsun.stderr.encoding=UTF-8 \
  -cp "${TEST_CP}:${BUILD_DIR}/test" \
  dev.infinityagent.runtime.api.RuntimeAcceptanceMain

# 只有全部编译和验收完成后才写入标记，消费者可识别中断留下的半成品目录。
touch "${BUILD_DIR}/.complete"
