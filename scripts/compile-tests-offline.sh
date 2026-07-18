#!/usr/bin/env bash
set -euo pipefail

# 固定 UTF-8 编译和输出环境，确保中文注释及验收名称在不同宿主机上一致。
export LC_ALL=C.utf8

# 使用最小测试框架编译桩编译全部测试源码。
# 该门禁只验证分包迁移后的 import、泛型和方法签名，不替代 JUnit、MockMvc 或 Testcontainers 的真实执行。
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CORE_BUILD="${ROOT}/.build/v3-runtime-acceptance"
MAIN_BUILD="${ROOT}/.build/v3-main-compile"
BUILD_DIR="${ROOT}/.build/v3-test-compile"
STUB_SRC="${BUILD_DIR}/stubs-src"
STUB_CLASSES="${BUILD_DIR}/stubs"

if [[ ! -f "${CORE_BUILD}/.complete" || ! -f "${MAIN_BUILD}/.complete" ]]; then
  "${ROOT}/scripts/compile-main-offline.sh"
fi

rm -rf "${BUILD_DIR}"
mkdir -p \
  "${STUB_SRC}/org/junit/jupiter/api/function" \
  "${STUB_SRC}/org/junit/jupiter/api/condition" \
  "${STUB_SRC}/org/junit/jupiter/api" \
  "${STUB_SRC}/org/mockito/stubbing" \
  "${STUB_SRC}/org/mockito" \
  "${STUB_SRC}/org/springframework/http" \
  "${STUB_SRC}/org/springframework/test/web/servlet/request" \
  "${STUB_SRC}/org/springframework/test/web/servlet/result" \
  "${STUB_SRC}/org/springframework/test/web/servlet/setup" \
  "${STUB_SRC}/org/springframework/test/web/servlet" \
  "${STUB_SRC}/org/springframework/jdbc/datasource" \
  "${STUB_SRC}/org/flywaydb/core/api/configuration" \
  "${STUB_SRC}/org/flywaydb/core" \
  "${STUB_SRC}/org/testcontainers/mysql" \
  "${STUB_CLASSES}" \
  "${BUILD_DIR}/tests"

cat > "${STUB_SRC}/org/junit/jupiter/api/Test.java" <<'JAVA'
package org.junit.jupiter.api;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Test { }
JAVA

cat > "${STUB_SRC}/org/junit/jupiter/api/condition/EnabledIfEnvironmentVariable.java" <<'JAVA'
package org.junit.jupiter.api.condition;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD})
public @interface EnabledIfEnvironmentVariable {
    String named();
    String matches();
}
JAVA

cat > "${STUB_SRC}/org/junit/jupiter/api/function/Executable.java" <<'JAVA'
package org.junit.jupiter.api.function;
@FunctionalInterface
public interface Executable {
    void execute() throws Throwable;
}
JAVA

cat > "${STUB_SRC}/org/junit/jupiter/api/Assertions.java" <<'JAVA'
package org.junit.jupiter.api;
import org.junit.jupiter.api.function.Executable;
public final class Assertions {
    private Assertions() { }
    public static void assertEquals(Object expected, Object actual) { }
    public static void assertTrue(boolean condition) { }
    public static void assertTrue(boolean condition, String message) { }
    public static void assertFalse(boolean condition) { }
    public static void assertFalse(boolean condition, String message) { }
    public static <T> T assertInstanceOf(Class<T> expectedType, Object actual) { return null; }
    public static <T extends Throwable> T assertThrows(Class<T> expectedType, Executable executable) {
        return null;
    }
    public static void assertDoesNotThrow(Executable executable) { }
}
JAVA

cat > "${STUB_SRC}/org/mockito/stubbing/OngoingStubbing.java" <<'JAVA'
package org.mockito.stubbing;
public interface OngoingStubbing<T> {
    OngoingStubbing<T> thenReturn(T value);
}
JAVA

cat > "${STUB_SRC}/org/mockito/ArgumentMatchers.java" <<'JAVA'
package org.mockito;
public final class ArgumentMatchers {
    private ArgumentMatchers() { }
    public static String anyString() { return ""; }
}
JAVA

cat > "${STUB_SRC}/org/mockito/Mockito.java" <<'JAVA'
package org.mockito;
import org.mockito.stubbing.OngoingStubbing;
public final class Mockito {
    private Mockito() { }
    public static <T> T mock(Class<T> type) { return null; }
    public static <T> OngoingStubbing<T> when(T invocation) { return null; }
}
JAVA

cat > "${STUB_SRC}/org/springframework/http/MediaType.java" <<'JAVA'
package org.springframework.http;
public final class MediaType {
    public static final MediaType APPLICATION_JSON = new MediaType();
    private MediaType() { }
}
JAVA

cat > "${STUB_SRC}/org/springframework/test/web/servlet/RequestBuilder.java" <<'JAVA'
package org.springframework.test.web.servlet;
public interface RequestBuilder { }
JAVA

cat > "${STUB_SRC}/org/springframework/test/web/servlet/ResultMatcher.java" <<'JAVA'
package org.springframework.test.web.servlet;
@FunctionalInterface
public interface ResultMatcher {
    void match(Object result) throws Exception;
}
JAVA

cat > "${STUB_SRC}/org/springframework/test/web/servlet/ResultActions.java" <<'JAVA'
package org.springframework.test.web.servlet;
public interface ResultActions {
    ResultActions andExpect(ResultMatcher matcher) throws Exception;
}
JAVA

cat > "${STUB_SRC}/org/springframework/test/web/servlet/MockMvc.java" <<'JAVA'
package org.springframework.test.web.servlet;
public class MockMvc {
    public ResultActions perform(RequestBuilder requestBuilder) throws Exception { return null; }
}
JAVA

cat > "${STUB_SRC}/org/springframework/test/web/servlet/request/MockHttpServletRequestBuilder.java" <<'JAVA'
package org.springframework.test.web.servlet.request;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.RequestBuilder;
public class MockHttpServletRequestBuilder implements RequestBuilder {
    public MockHttpServletRequestBuilder contentType(MediaType mediaType) { return this; }
    public MockHttpServletRequestBuilder content(String content) { return this; }
}
JAVA

cat > "${STUB_SRC}/org/springframework/test/web/servlet/request/MockMvcRequestBuilders.java" <<'JAVA'
package org.springframework.test.web.servlet.request;
public final class MockMvcRequestBuilders {
    private MockMvcRequestBuilders() { }
    public static MockHttpServletRequestBuilder post(String uriTemplate) {
        return new MockHttpServletRequestBuilder();
    }
}
JAVA

cat > "${STUB_SRC}/org/springframework/test/web/servlet/result/StatusResultMatchers.java" <<'JAVA'
package org.springframework.test.web.servlet.result;
import org.springframework.test.web.servlet.ResultMatcher;
public class StatusResultMatchers {
    public ResultMatcher isCreated() { return result -> { }; }
    public ResultMatcher isBadRequest() { return result -> { }; }
}
JAVA

cat > "${STUB_SRC}/org/springframework/test/web/servlet/result/JsonPathResultMatchers.java" <<'JAVA'
package org.springframework.test.web.servlet.result;
import org.springframework.test.web.servlet.ResultMatcher;
public class JsonPathResultMatchers {
    public ResultMatcher value(Object expectedValue) { return result -> { }; }
}
JAVA

cat > "${STUB_SRC}/org/springframework/test/web/servlet/result/MockMvcResultMatchers.java" <<'JAVA'
package org.springframework.test.web.servlet.result;
public final class MockMvcResultMatchers {
    private MockMvcResultMatchers() { }
    public static StatusResultMatchers status() { return new StatusResultMatchers(); }
    public static JsonPathResultMatchers jsonPath(String expression) {
        return new JsonPathResultMatchers();
    }
}
JAVA

cat > "${STUB_SRC}/org/springframework/test/web/servlet/setup/StandaloneMockMvcBuilder.java" <<'JAVA'
package org.springframework.test.web.servlet.setup;
import org.springframework.test.web.servlet.MockMvc;
public class StandaloneMockMvcBuilder {
    public StandaloneMockMvcBuilder setControllerAdvice(Object... controllerAdvice) { return this; }
    public MockMvc build() { return new MockMvc(); }
}
JAVA

cat > "${STUB_SRC}/org/springframework/test/web/servlet/setup/MockMvcBuilders.java" <<'JAVA'
package org.springframework.test.web.servlet.setup;
public final class MockMvcBuilders {
    private MockMvcBuilders() { }
    public static StandaloneMockMvcBuilder standaloneSetup(Object... controllers) {
        return new StandaloneMockMvcBuilder();
    }
}
JAVA

cat > "${STUB_SRC}/org/springframework/jdbc/datasource/DriverManagerDataSource.java" <<'JAVA'
package org.springframework.jdbc.datasource;
public class DriverManagerDataSource {
    public DriverManagerDataSource(String url, String username, String password) { }
}
JAVA

cat > "${STUB_SRC}/org/springframework/jdbc/datasource/DataSourceTransactionManager.java" <<'JAVA'
package org.springframework.jdbc.datasource;
import org.springframework.transaction.PlatformTransactionManager;
public class DataSourceTransactionManager implements PlatformTransactionManager {
    public DataSourceTransactionManager(Object dataSource) { }
}
JAVA

cat > "${STUB_SRC}/org/flywaydb/core/api/configuration/FluentConfiguration.java" <<'JAVA'
package org.flywaydb.core.api.configuration;
import org.flywaydb.core.Flyway;
public class FluentConfiguration {
    public FluentConfiguration dataSource(Object dataSource) { return this; }
    public Flyway load() { return new Flyway(); }
}
JAVA

cat > "${STUB_SRC}/org/flywaydb/core/Flyway.java" <<'JAVA'
package org.flywaydb.core;
import org.flywaydb.core.api.configuration.FluentConfiguration;
public class Flyway {
    public static FluentConfiguration configure() { return new FluentConfiguration(); }
    public Object migrate() { return new Object(); }
}
JAVA

cat > "${STUB_SRC}/org/testcontainers/mysql/MySQLContainer.java" <<'JAVA'
package org.testcontainers.mysql;
public class MySQLContainer<SELF extends MySQLContainer<SELF>> implements AutoCloseable {
    public MySQLContainer(String dockerImageName) { }
    public void start() { }
    public String getJdbcUrl() { return ""; }
    public String getUsername() { return ""; }
    public String getPassword() { return ""; }
    @Override
    public void close() { }
}
JAVA

find "${STUB_SRC}" -name '*.java' -print | sort > "${BUILD_DIR}/stub-sources.txt"
MAIN_STUBS="${MAIN_BUILD}/stubs"
MODEL_OPENAI_BUILD="${ROOT}/.build/s3-model-openai"
CORE_CP="${CORE_BUILD}/stubs:${CORE_BUILD}/logging:${CORE_BUILD}/domain:${CORE_BUILD}/model:${CORE_BUILD}/tool:${CORE_BUILD}/runtime:${CORE_BUILD}/fake:${MODEL_OPENAI_BUILD}/model-openai"

javac -encoding UTF-8 -Xlint:all -Werror \
  -cp "${MAIN_STUBS}" \
  -d "${STUB_CLASSES}" \
  @"${BUILD_DIR}/stub-sources.txt"

# JdbcTemplate 的测试构造器通过一个小型补充桩提供，并在类路径前置。
mkdir -p "${BUILD_DIR}/jdbc-src/org/springframework/jdbc/core" "${BUILD_DIR}/jdbc"
cat > "${BUILD_DIR}/jdbc-src/org/springframework/jdbc/core/JdbcTemplate.java" <<'JAVA'
package org.springframework.jdbc.core;
import java.util.List;
import org.springframework.jdbc.support.KeyHolder;
public class JdbcTemplate {
    public JdbcTemplate() { }
    public JdbcTemplate(Object dataSource) { }
    public int update(String sql, Object... arguments) { return 0; }
    public int update(PreparedStatementCreator creator, KeyHolder keyHolder) { return 0; }
    public <T> List<T> query(String sql, RowMapper<T> rowMapper, Object... arguments) {
        return List.of();
    }
    public <T> T queryForObject(String sql, Class<T> requiredType, Object... arguments) {
        return null;
    }
}
JAVA
javac -encoding UTF-8 -Xlint:all -Werror \
  -cp "${MAIN_STUBS}" \
  -d "${BUILD_DIR}/jdbc" \
  "${BUILD_DIR}/jdbc-src/org/springframework/jdbc/core/JdbcTemplate.java"

find "${ROOT}" -type f \
  \( -path '*/src/test/java/*.java' -o -path '*/src/test/java/**/*.java' \) \
  | grep -v '/target/' \
  | grep -v '/\.build/' \
  | sort > "${BUILD_DIR}/test-sources.txt"

TEST_CP="${MODEL_OPENAI_BUILD}/stubs:${STUB_CLASSES}:${BUILD_DIR}/jdbc:${CORE_CP}:${MAIN_BUILD}/workspace:${MAIN_BUILD}/repository-tools:${MAIN_BUILD}/store:${MAIN_BUILD}/control:${MAIN_STUBS}"
javac -encoding UTF-8 -Xlint:all -Werror \
  -cp "${TEST_CP}" \
  -d "${BUILD_DIR}/tests" \
  @"${BUILD_DIR}/test-sources.txt"

touch "${BUILD_DIR}/.complete"
echo "S4 TEST SOURCE OFFLINE COMPILE PASSED"
