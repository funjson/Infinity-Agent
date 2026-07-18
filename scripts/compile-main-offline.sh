#!/usr/bin/env bash
set -euo pipefail

# 固定 UTF-8 编译和输出环境，确保中文注释及验收名称在不同宿主机上一致。
export LC_ALL=C.utf8

# 使用最小外部 API 编译桩验证所有主源码的 Java 语法和模块依赖方向。
# 该脚本不替代 Maven 构建；它用于 Maven Central 不可访问时发现包迁移、签名和导入错误。
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CORE_BUILD="${ROOT}/.build/v3-runtime-acceptance"
BUILD_DIR="${ROOT}/.build/v3-main-compile"
STUB_SRC="${BUILD_DIR}/stubs-src"
STUB_CLASSES="${BUILD_DIR}/stubs"

if [[ ! -f "${CORE_BUILD}/.complete" ]]; then
  "${ROOT}/scripts/runtime-acceptance.sh"
fi

# 阶段三控制面依赖真实模型适配模块。只有完整标记不存在时才重建 SDK 编译桩。
MODEL_OPENAI_BUILD="${ROOT}/.build/s3-model-openai"
if [[ ! -f "${MODEL_OPENAI_BUILD}/.complete" ]]; then
  "${ROOT}/scripts/compile-model-openai-offline.sh" >/dev/null
fi

rm -rf "${BUILD_DIR}"
mkdir -p \
  "${STUB_SRC}/jakarta/validation/constraints" \
  "${STUB_SRC}/jakarta/validation" \
  "${STUB_SRC}/org/springframework/boot/autoconfigure" \
  "${STUB_SRC}/org/springframework/boot/context/properties" \
  "${STUB_SRC}/org/springframework/boot" \
  "${STUB_SRC}/org/springframework/context/annotation" \
  "${STUB_SRC}/org/springframework/http" \
  "${STUB_SRC}/org/springframework/jdbc/core" \
  "${STUB_SRC}/org/springframework/jdbc/support" \
  "${STUB_SRC}/org/springframework/stereotype" \
  "${STUB_SRC}/org/springframework/transaction/support" \
  "${STUB_SRC}/org/springframework/transaction" \
  "${STUB_SRC}/org/springframework/validation/annotation" \
  "${STUB_SRC}/org/springframework/web/bind/annotation" \
  "${STUB_SRC}/org/springframework/web/bind" \
  "${STUB_SRC}/tools/jackson/core" \
  "${STUB_SRC}/tools/jackson/databind/json" \
  "${STUB_SRC}/tools/jackson/databind" \
  "${STUB_CLASSES}" \
  "${BUILD_DIR}/workspace" \
  "${BUILD_DIR}/repository-tools" \
  "${BUILD_DIR}/store" \
  "${BUILD_DIR}/control"

cat > "${STUB_SRC}/jakarta/validation/Valid.java" <<'JAVA'
package jakarta.validation;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.FIELD, ElementType.METHOD, ElementType.PARAMETER, ElementType.TYPE_USE})
public @interface Valid { }
JAVA

cat > "${STUB_SRC}/jakarta/validation/constraints/Min.java" <<'JAVA'
package jakarta.validation.constraints;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.FIELD, ElementType.METHOD, ElementType.PARAMETER, ElementType.TYPE_USE})
public @interface Min {
    long value();
    String message() default "";
}
JAVA

cat > "${STUB_SRC}/jakarta/validation/constraints/NotBlank.java" <<'JAVA'
package jakarta.validation.constraints;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.FIELD, ElementType.METHOD, ElementType.PARAMETER, ElementType.TYPE_USE})
public @interface NotBlank {
    String message() default "";
}
JAVA

cat > "${STUB_SRC}/jakarta/validation/constraints/NotNull.java" <<'JAVA'
package jakarta.validation.constraints;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.FIELD, ElementType.METHOD, ElementType.PARAMETER, ElementType.TYPE_USE})
public @interface NotNull {
    String message() default "";
}
JAVA

cat > "${STUB_SRC}/org/springframework/boot/ApplicationArguments.java" <<'JAVA'
package org.springframework.boot;
public interface ApplicationArguments { }
JAVA

cat > "${STUB_SRC}/org/springframework/boot/ApplicationRunner.java" <<'JAVA'
package org.springframework.boot;
@FunctionalInterface
public interface ApplicationRunner {
    void run(ApplicationArguments arguments) throws Exception;
}
JAVA

cat > "${STUB_SRC}/org/springframework/boot/SpringApplication.java" <<'JAVA'
package org.springframework.boot;
public final class SpringApplication {
    private SpringApplication() { }
    public static Object run(Class<?> primarySource, String... arguments) {
        return new Object();
    }
}
JAVA

cat > "${STUB_SRC}/org/springframework/boot/autoconfigure/SpringBootApplication.java" <<'JAVA'
package org.springframework.boot.autoconfigure;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface SpringBootApplication {
    String[] scanBasePackages() default { };
}
JAVA

cat > "${STUB_SRC}/org/springframework/boot/context/properties/ConfigurationProperties.java" <<'JAVA'
package org.springframework.boot.context.properties;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface ConfigurationProperties {
    String value() default "";
    String prefix() default "";
}
JAVA

cat > "${STUB_SRC}/org/springframework/boot/context/properties/EnableConfigurationProperties.java" <<'JAVA'
package org.springframework.boot.context.properties;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface EnableConfigurationProperties {
    Class<?>[] value() default { };
}
JAVA

cat > "${STUB_SRC}/org/springframework/context/annotation/Bean.java" <<'JAVA'
package org.springframework.context.annotation;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Bean {
    String destroyMethod() default "";
}
JAVA

cat > "${STUB_SRC}/org/springframework/context/annotation/Configuration.java" <<'JAVA'
package org.springframework.context.annotation;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface Configuration {
    boolean proxyBeanMethods() default true;
}
JAVA

cat > "${STUB_SRC}/org/springframework/http/HttpStatus.java" <<'JAVA'
package org.springframework.http;
public enum HttpStatus {
    ACCEPTED,
    BAD_REQUEST,
    CONFLICT,
    CREATED,
    INTERNAL_SERVER_ERROR,
    NOT_FOUND,
    TOO_MANY_REQUESTS
}
JAVA

cat > "${STUB_SRC}/org/springframework/jdbc/core/PreparedStatementCreator.java" <<'JAVA'
package org.springframework.jdbc.core;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
@FunctionalInterface
public interface PreparedStatementCreator {
    PreparedStatement createPreparedStatement(Connection connection) throws SQLException;
}
JAVA

cat > "${STUB_SRC}/org/springframework/jdbc/core/RowMapper.java" <<'JAVA'
package org.springframework.jdbc.core;
import java.sql.ResultSet;
import java.sql.SQLException;
@FunctionalInterface
public interface RowMapper<T> {
    T mapRow(ResultSet resultSet, int rowNumber) throws SQLException;
}
JAVA

cat > "${STUB_SRC}/org/springframework/jdbc/core/JdbcTemplate.java" <<'JAVA'
package org.springframework.jdbc.core;
import java.util.List;
import org.springframework.jdbc.support.KeyHolder;
public class JdbcTemplate {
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

cat > "${STUB_SRC}/org/springframework/jdbc/support/KeyHolder.java" <<'JAVA'
package org.springframework.jdbc.support;
public interface KeyHolder {
    Number getKey();
}
JAVA

cat > "${STUB_SRC}/org/springframework/jdbc/support/GeneratedKeyHolder.java" <<'JAVA'
package org.springframework.jdbc.support;
public class GeneratedKeyHolder implements KeyHolder {
    @Override
    public Number getKey() { return null; }
}
JAVA

cat > "${STUB_SRC}/org/springframework/stereotype/Service.java" <<'JAVA'
package org.springframework.stereotype;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface Service {
    String value() default "";
}
JAVA

cat > "${STUB_SRC}/org/springframework/transaction/PlatformTransactionManager.java" <<'JAVA'
package org.springframework.transaction;
public interface PlatformTransactionManager { }
JAVA

cat > "${STUB_SRC}/org/springframework/transaction/TransactionStatus.java" <<'JAVA'
package org.springframework.transaction;
public interface TransactionStatus { }
JAVA

cat > "${STUB_SRC}/org/springframework/transaction/support/TransactionCallback.java" <<'JAVA'
package org.springframework.transaction.support;
import org.springframework.transaction.TransactionStatus;
@FunctionalInterface
public interface TransactionCallback<T> {
    T doInTransaction(TransactionStatus status);
}
JAVA

cat > "${STUB_SRC}/org/springframework/transaction/support/TransactionTemplate.java" <<'JAVA'
package org.springframework.transaction.support;
import org.springframework.transaction.PlatformTransactionManager;
public class TransactionTemplate {
    public TransactionTemplate(PlatformTransactionManager transactionManager) { }
    public <T> T execute(TransactionCallback<T> action) { return null; }
}
JAVA

cat > "${STUB_SRC}/org/springframework/validation/annotation/Validated.java" <<'JAVA'
package org.springframework.validation.annotation;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD, ElementType.PARAMETER})
public @interface Validated {
    Class<?>[] value() default { };
}
JAVA

cat > "${STUB_SRC}/org/springframework/web/bind/MethodArgumentNotValidException.java" <<'JAVA'
package org.springframework.web.bind;
public class MethodArgumentNotValidException extends Exception {
    private static final long serialVersionUID = 1L;
}
JAVA

write_web_annotation() {
  local name="$1"
  local target="$2"
  cat > "${STUB_SRC}/org/springframework/web/bind/annotation/${name}.java" <<JAVA
package org.springframework.web.bind.annotation;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
@Retention(RetentionPolicy.RUNTIME)
@Target(${target})
public @interface ${name} {
    String[] value() default { };
}
JAVA
}

write_web_annotation "GetMapping" "ElementType.METHOD"
write_web_annotation "PostMapping" "ElementType.METHOD"
write_web_annotation "RequestMapping" "{ElementType.TYPE, ElementType.METHOD}"

cat > "${STUB_SRC}/org/springframework/web/bind/annotation/PathVariable.java" <<'JAVA'
package org.springframework.web.bind.annotation;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.PARAMETER)
public @interface PathVariable {
    String value() default "";
}
JAVA

cat > "${STUB_SRC}/org/springframework/web/bind/annotation/RequestBody.java" <<'JAVA'
package org.springframework.web.bind.annotation;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.PARAMETER)
public @interface RequestBody { }
JAVA

cat > "${STUB_SRC}/org/springframework/web/bind/annotation/ResponseStatus.java" <<'JAVA'
package org.springframework.web.bind.annotation;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.http.HttpStatus;
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD})
public @interface ResponseStatus {
    HttpStatus value() default HttpStatus.INTERNAL_SERVER_ERROR;
}
JAVA

cat > "${STUB_SRC}/org/springframework/web/bind/annotation/ExceptionHandler.java" <<'JAVA'
package org.springframework.web.bind.annotation;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface ExceptionHandler {
    Class<? extends Throwable>[] value() default { };
}
JAVA

cat > "${STUB_SRC}/org/springframework/web/bind/annotation/RestController.java" <<'JAVA'
package org.springframework.web.bind.annotation;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface RestController {
    String value() default "";
}
JAVA

cat > "${STUB_SRC}/org/springframework/web/bind/annotation/RestControllerAdvice.java" <<'JAVA'
package org.springframework.web.bind.annotation;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface RestControllerAdvice {
    String value() default "";
}
JAVA

cat > "${STUB_SRC}/tools/jackson/core/JacksonException.java" <<'JAVA'
package tools.jackson.core;
public class JacksonException extends Exception {
    private static final long serialVersionUID = 1L;
    public JacksonException() { }
    public JacksonException(String message) { super(message); }
}
JAVA

cat > "${STUB_SRC}/tools/jackson/databind/JsonNode.java" <<'JAVA'
package tools.jackson.databind;
public class JsonNode {
    public JsonNode get(String fieldName) { return null; }
    public boolean isObject() { return false; }
    public boolean isString() { return false; }
    public boolean isTextual() { return isString(); }
    public boolean isNull() { return false; }
    public boolean isIntegralNumber() { return false; }
    public boolean canConvertToInt() { return false; }
    public int intValue() { return 0; }
    public boolean isBoolean() { return false; }
    public boolean booleanValue() { return false; }
    public String stringValue() { return ""; }
}
JAVA

cat > "${STUB_SRC}/tools/jackson/databind/json/JsonMapper.java" <<'JAVA'
package tools.jackson.databind.json;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
public class JsonMapper {
    public JsonNode readTree(String content) throws JacksonException { return null; }
}
JAVA

find "${STUB_SRC}" -name '*.java' -print | sort > "${BUILD_DIR}/stub-sources.txt"
javac -encoding UTF-8 -Xlint:all -Werror -d "${STUB_CLASSES}" @"${BUILD_DIR}/stub-sources.txt"

CORE_BASE_CP="${CORE_BUILD}/stubs:${CORE_BUILD}/logging:${CORE_BUILD}/domain:${CORE_BUILD}/model:${CORE_BUILD}/tool:${CORE_BUILD}/runtime:${CORE_BUILD}/fake"
CORE_CP="${CORE_BASE_CP}:${MODEL_OPENAI_BUILD}/model-openai:${MODEL_OPENAI_BUILD}/stubs"

find "${ROOT}/workspace-core/src/main/java" -name '*.java' -print | sort > "${BUILD_DIR}/workspace-sources.txt"
javac -encoding UTF-8 -Xlint:all -Werror \
  -cp "${STUB_CLASSES}:${CORE_BASE_CP}" \
  -d "${BUILD_DIR}/workspace" \
  @"${BUILD_DIR}/workspace-sources.txt"

find "${ROOT}/tools-repository/src/main/java" -name '*.java' -print | sort > "${BUILD_DIR}/repository-tool-sources.txt"
javac -encoding UTF-8 -Xlint:all -Werror \
  -cp "${STUB_CLASSES}:${CORE_BASE_CP}:${BUILD_DIR}/workspace" \
  -d "${BUILD_DIR}/repository-tools" \
  @"${BUILD_DIR}/repository-tool-sources.txt"

find "${ROOT}/store-mysql/src/main/java" -name '*.java' -print | sort > "${BUILD_DIR}/store-sources.txt"
javac -encoding UTF-8 -Xlint:all -Werror \
  -cp "${STUB_CLASSES}:${CORE_CP}" \
  -d "${BUILD_DIR}/store" \
  @"${BUILD_DIR}/store-sources.txt"

find "${ROOT}/control-plane/src/main/java" -name '*.java' -print | sort > "${BUILD_DIR}/control-sources.txt"
javac -encoding UTF-8 -Xlint:all -Werror \
  -cp "${STUB_CLASSES}:${CORE_CP}:${BUILD_DIR}/workspace:${BUILD_DIR}/repository-tools:${BUILD_DIR}/store" \
  -d "${BUILD_DIR}/control" \
  @"${BUILD_DIR}/control-sources.txt"

touch "${BUILD_DIR}/.complete"
echo "S4 MAIN SOURCE OFFLINE COMPILE PASSED"
