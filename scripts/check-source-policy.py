#!/usr/bin/env python3
"""Infinity Agent 源码与工程文档规范门禁。"""

from __future__ import annotations

import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ERRORS: list[str] = []
CJK = re.compile(r"[\u4e00-\u9fff]")


def error(message: str) -> None:
    """记录一条门禁错误。"""
    ERRORS.append(message)


def relative(path: Path) -> str:
    """返回相对于工程根目录的路径。"""
    return str(path.relative_to(ROOT))


def read(path: Path) -> str:
    """以 UTF-8 读取文本文件。"""
    return path.read_text(encoding="utf-8")


def java_comments(source: str) -> list[str]:
    """提取 Java 注释并忽略字符串、字符和文本块中的注释标记。"""
    comments: list[str] = []
    index = 0
    length = len(source)
    while index < length:
        if source.startswith('"""', index):
            # Java 文本块可能包含 URL、示例 JSON 或 Shell 片段，均不属于源码注释。
            index += 3
            while index < length and not source.startswith('"""', index):
                if source[index] == "\\" and index + 1 < length:
                    index += 2
                else:
                    index += 1
            index = min(index + 3, length)
            continue
        if source[index] in {'"', "'"}:
            delimiter = source[index]
            index += 1
            while index < length:
                if source[index] == "\\" and index + 1 < length:
                    index += 2
                    continue
                if source[index] == delimiter:
                    index += 1
                    break
                index += 1
            continue
        if source.startswith("//", index):
            end = source.find("\n", index)
            if end < 0:
                end = length
            comments.append(source[index:end])
            index = end
            continue
        if source.startswith("/*", index):
            end = source.find("*/", index + 2)
            if end < 0:
                comments.append(source[index:])
                break
            comments.append(source[index:end + 2])
            index = end + 2
            continue
        index += 1
    return comments


def parent_modules() -> list[str]:
    """读取父 POM 声明的 Maven 模块。"""
    root = ET.parse(ROOT / "pom.xml").getroot()
    namespace = {"m": "http://maven.apache.org/POM/4.0.0"}
    return [node.text or "" for node in root.findall("./m:modules/m:module", namespace)]


def check_xml() -> None:
    """检查所有 Maven POM 均为合法 XML。"""
    for pom in ROOT.rglob("pom.xml"):
        try:
            ET.parse(pom)
        except ET.ParseError as exc:
            error(f"{relative(pom)}：POM XML 非法：{exc}")


def check_pom_metadata() -> None:
    """检查父工程和每个模块的名称、说明均使用中文描述。"""
    namespace = {"m": "http://maven.apache.org/POM/4.0.0"}
    pom_files = [ROOT / "pom.xml"] + [ROOT / module / "pom.xml" for module in parent_modules()]
    for pom in pom_files:
        root = ET.parse(pom).getroot()
        name = root.findtext("m:name", default="", namespaces=namespace)
        description = root.findtext("m:description", default="", namespaces=namespace)
        if not name or not CJK.search(name):
            error(f"{relative(pom)}：POM 必须声明中文 name")
        if not description or not CJK.search(description):
            error(f"{relative(pom)}：POM 必须声明中文 description")


def check_module_readmes() -> None:
    """检查每个模块 README 存在、使用中文并覆盖模块中的顶层类型。"""
    for module in parent_modules():
        module_dir = ROOT / module
        readme = module_dir / "README.md"
        if not readme.is_file():
            error(f"{module}/README.md：模块缺少说明文档")
            continue
        text = read(readme)
        if not CJK.search(text):
            error(f"{module}/README.md：模块说明必须使用中文")
        for java_file in (module_dir / "src/main/java").rglob("*.java"):
            source = read(java_file)
            declarations = re.findall(
                r"(?m)^(?:public\s+)?(?:final\s+|sealed\s+|non-sealed\s+|abstract\s+)?"
                r"(?:class|interface|record|enum)\s+([A-Za-z_][A-Za-z0-9_]*)",
                source,
            )
            for type_name in declarations:
                if f"`{type_name}`" not in text:
                    error(
                        f"{module}/README.md：未说明顶层类型 {type_name} "
                        f"（来源 {relative(java_file)}）"
                    )


def nearest_javadoc(source: str, position: int) -> str | None:
    """查找声明前仅隔空白和注解的最近 Javadoc。"""
    prefix = source[:position]
    end = prefix.rfind("*/")
    if end < 0:
        return None
    start = prefix.rfind("/**", 0, end + 2)
    if start < 0:
        return None
    gap = prefix[end + 2 :]
    # 声明与 Javadoc 之间仅允许空白和 Java 注解。
    gap_without_annotations = re.sub(
        r"@[A-Za-z_][A-Za-z0-9_.]*(?:\([^)]*\))?",
        "",
        gap,
        flags=re.S,
    )
    if gap_without_annotations.strip():
        return None
    return prefix[start : end + 2]


def check_documented_declarations(path: Path, source: str) -> None:
    """检查公开类型、公开/受保护方法、接口方法和枚举值的中文说明。"""
    public_type = re.compile(
        r"(?m)^public\s+(?:(?:final|sealed|non-sealed|abstract)\s+)?"
        r"(?:class|interface|record|enum)\s+[A-Za-z_][A-Za-z0-9_]*"
    )
    for match in public_type.finditer(source):
        doc = nearest_javadoc(source, match.start())
        if doc is None or not CJK.search(doc):
            error(f"{relative(path)}：公开类型缺少中文 Javadoc：{match.group(0)}")

    # 检查显式 public/protected 方法和构造器。类型声明已经在上方单独处理。
    method = re.compile(
        r"^(?P<indent>\s*)(?:public|protected)\s+"
        r"(?!(?:class|interface|record|enum)\b)"
        r"(?:static\s+)?(?:final\s+)?(?:synchronized\s+)?"
        r"(?:<[^>]+>\s+)?[A-Za-z_$][A-Za-z0-9_$<>, ?\[\].]*\s+"
        r"[A-Za-z_$][A-Za-z0-9_$]*\s*\("
        r"|^(?P<constructor_indent>\s*)public\s+"
        r"[A-Z][A-Za-z0-9_$]*\s*\("
        , re.M
    )
    for match in method.finditer(source):
        doc = nearest_javadoc(source, match.start())
        if doc is None or not CJK.search(doc):
            declaration = source[match.start() : source.find("\n", match.start())].strip()
            error(f"{relative(path)}：公开/受保护方法缺少中文 Javadoc：{declaration}")

    # Spring Bean 方法通常是包可见，也必须有中文 Javadoc。
    for match in re.finditer(r"(?m)^\s*@Bean(?:\([^\n]*\))?", source):
        doc = nearest_javadoc(source, match.start())
        if doc is None or not CJK.search(doc):
            error(f"{relative(path)}：@Bean 方法缺少中文 Javadoc")

    # 顶层接口方法没有必要显式写 public。只检查主类型就是接口的文件，
    # 避免把类中的 lambda、SQL 文本或内部控制语句误识别成接口方法。
    if re.search(
        r"(?m)^public\s+(?:sealed\s+|non-sealed\s+)?interface\s+[A-Za-z_]",
        source,
    ):
        interface_method = re.compile(
            r"(?m)^    (?!default\s)(?!private\s)(?!static\s)"
            r"(?:<[^>]+>\s+)?[A-Za-z_$][A-Za-z0-9_$<>, ?\[\].]*\s+"
            r"[A-Za-z_$][A-Za-z0-9_$]*\s*\([^;{}]*\)\s*;"
        )
        for match in interface_method.finditer(source):
            doc = nearest_javadoc(source, match.start())
            if doc is None or not CJK.search(doc):
                declaration = " ".join(match.group(0).split())
                error(f"{relative(path)}：接口方法缺少中文 Javadoc：{declaration}")

    # 枚举常量使用独立 Javadoc，避免仅凭名称猜测恢复语义。
    if re.search(r"\benum\s+[A-Za-z_]", source):
        enum_constant = re.compile(
            r"(?m)^\s{4,}([A-Z][A-Z0-9_]*)(?:\([^\n;]*\))?\s*[,;]"
        )
        for match in enum_constant.finditer(source):
            doc = nearest_javadoc(source, match.start())
            if doc is None or not CJK.search(doc):
                error(f"{relative(path)}：枚举值缺少中文 Javadoc：{match.group(1)}")


def check_java() -> None:
    """检查主源码的包名、日志、Jackson 和中文注释规范。"""
    forbidden_output = re.compile(
        r"System\.(?:out|err|getLogger)|\.printStackTrace\s*\("
    )
    ignored_dirs = {"target", ".build", ".git"}

    for path in ROOT.glob("*/src/main/java/**/*.java"):
        if any(part in ignored_dirs for part in path.parts):
            continue
        source = read(path)
        package = re.search(r"(?m)^package\s+([^;]+);", source)
        if package is None or not package.group(1).startswith("dev.infinityagent"):
            error(f"{relative(path)}：包名必须以 dev.infinityagent 开头")
        if forbidden_output.search(source):
            error(f"{relative(path)}：生产代码禁止直接输出或使用 JDK System.Logger")
        if "com.fasterxml.jackson" in source:
            error(f"{relative(path)}：Spring Boot 4 主链路禁止使用 Jackson 2 包路径")
        if "LoggerFactory" in source and "infinity-common-logging" not in path.parts:
            error(f"{relative(path)}：业务模块只能通过 InfinityLogger 写日志")
        banned_comment_templates = (
            "该类型属于 Infinity Agent V3 正式工程基线",
            "调用方需要遵守当前类型定义的状态机、幂等性和并发约束",
            "对应的业务逻辑",
            "定义的接口能力",
            "实例，并校验构造该对象所需的依赖和初始状态",
        )
        if any(template in source for template in banned_comment_templates):
            error(f"{relative(path)}：存在不能解释具体职责的模板化注释")

        comments = java_comments(source)
        for comment in comments:
            # 含有英文技术词的注释仍必须包含中文解释。
            body = re.sub(r"[/\*\s@{}<>#`\-_=:.(),;\[\]]", "", comment)
            if re.search(r"[A-Za-z]", body) and not CJK.search(body):
                first_line = comment.strip().splitlines()[0][:100]
                error(f"{relative(path)}：注释必须使用中文说明：{first_line}")

        check_documented_declarations(path, source)



def check_test_comments() -> None:
    """检查测试源码中已经存在的注释也必须使用中文说明。"""
    for path in ROOT.glob("*/src/test/java/**/*.java"):
        source = read(path)
        comments = java_comments(source)
        for comment in comments:
            body = re.sub(r"[/\*\s@{}<>#`\-_=:.(),;\[\]]", "", comment)
            if re.search(r"[A-Za-z]", body) and not CJK.search(body):
                first_line = comment.strip().splitlines()[0][:100]
                error(f"{relative(path)}：测试注释必须使用中文说明：{first_line}")

def check_runtime_packages() -> None:
    """确保 Runtime 不重新退化为根包平铺结构。"""
    root_package = ROOT / "agent-runtime/src/main/java/dev/infinityagent/runtime"
    flat_files = sorted(path.name for path in root_package.glob("*.java"))
    if flat_files:
        error(f"agent-runtime：根包存在平铺类型：{', '.join(flat_files)}")
    required = {
        "api", "cancellation", "config", "event", "exception", "harness", "model",
        "recovery", "scheduler", "step", "store", "submission", "support", "tool",
    }
    missing = sorted(name for name in required if not (root_package / name).is_dir())
    if missing:
        error(f"agent-runtime：缺少职责包：{', '.join(missing)}")


def check_boot4_jackson3() -> None:
    """检查真实生产适配器使用 Spring Boot 4 对应的 Jackson 3 类型。"""
    # 不再把测试 EchoTool 当成生产架构门禁；这里选择真实协议和仓库工具映射类。
    required_types = {
        (
            "control-plane/src/main/java/dev/infinityagent/controlplane/config/"
            "ModelGatewayConfiguration.java"
        ): ("tools.jackson.databind.json.JsonMapper",),
        (
            "model-openai/src/main/java/dev/infinityagent/model/openai/mapping/"
            "OpenAiJsonCodec.java"
        ): (
            "tools.jackson.databind.json.JsonMapper",
            "tools.jackson.databind.JsonNode",
            "tools.jackson.core.JacksonException",
        ),
        (
            "tools-repository/src/main/java/dev/infinityagent/tools/repository/support/"
            "ToolArguments.java"
        ): (
            "tools.jackson.databind.json.JsonMapper",
            "tools.jackson.databind.JsonNode",
            "tools.jackson.core.JacksonException",
        ),
    }
    for relative_path, required_imports in required_types.items():
        source = read(ROOT / relative_path)
        for required_import in required_imports:
            if required_import not in source:
                error(f"{relative_path}：缺少 Jackson 3 类型 {required_import}")


def check_logging_contract() -> None:
    """检查 Logback 配置和日志封装。"""
    logback = ROOT / "control-plane/src/main/resources/logback-spring.xml"
    if not logback.is_file():
        error("control-plane：缺少 logback-spring.xml")
        return
    text = read(logback)
    for key in ("agentThreadId", "turnId", "taskId", "stepId", "toolCallId"):
        if key not in text:
            error(f"logback-spring.xml：缺少 MDC 字段 {key}")
    logger = ROOT / (
        "infinity-common-logging/src/main/java/dev/infinityagent/logging/InfinityLogger.java"
    )
    source = read(logger)
    if "MAX_DETAIL_LENGTH" not in source or "sanitize" not in source:
        error("InfinityLogger：缺少安全详情清理和长度限制")


def check_runtime_storage_contract() -> None:
    """检查 MySQL 工具派发边界和原始参数存储约束。"""
    migration = ROOT / "store-mysql/src/main/resources/db/migration/V2__create_runtime_harness.sql"
    sql = read(migration)
    if not re.search(r"arguments_json\s+LONGTEXT\s+NOT\s+NULL", sql, re.IGNORECASE):
        error("V2 Migration：工具参数必须使用 LONGTEXT 保存模型原文")

    store = ROOT / (
        "store-mysql/src/main/java/dev/infinityagent/store/mysql/repository/"
        "MySqlAgentStateStore.java"
    )
    source = read(store)
    if "CAST(? AS JSON)" in source or "CAST(arguments_json" in source:
        error("MySQL Store：不得在数据库层强制校验模型工具参数 JSON")
    if "compareAndSetToolExecution" not in source:
        error("MySQL Store：缺少工具终态 CAS")
    if "closeOpenToolExecutionsForAbort" not in source:
        error("MySQL Store：缺少中断时工具派发边界关闭")


def check_project_identity() -> None:
    """检查旧项目名称没有残留在文本交付物中。"""
    ignored = {".git", ".build", "target"}
    for path in ROOT.rglob("*"):
        if not path.is_file() or any(part in ignored for part in path.parts):
            continue
        if path.resolve() == Path(__file__).resolve():
            continue
        try:
            text = read(path)
        except UnicodeDecodeError:
            continue
        if "java-code-agent" in text or "Java Code Agent" in text:
            error(f"{relative(path)}：存在已废弃的项目名称")


def check_no_temporary_build_or_delivery_paths() -> None:
    """阻止历史编译桩和补丁分片重新进入现行工程。"""
    removed_scripts = (
        "scripts/compile-main-offline.sh",
        "scripts/compile-model-openai-offline.sh",
        "scripts/compile-tests-offline.sh",
    )
    for relative_path in removed_scripts:
        if (ROOT / relative_path).exists():
            error(f"{relative_path}：禁止恢复伪造第三方 API 的编译桩")

    delivery_dir = ROOT / "delivery/phase4"
    if delivery_dir.exists():
        temporary_files = sorted(
            path.name
            for path in delivery_dir.iterdir()
            if path.name == "reconstruct.sh" or path.name.startswith("part-")
        )
        if temporary_files:
            error(
                "delivery/phase4：禁止使用需要手工还原的补丁分片交付："
                + ", ".join(temporary_files)
            )


def main() -> int:
    """执行全部源码与工程结构策略检查。"""
    check_xml()
    check_pom_metadata()
    check_project_identity()
    check_module_readmes()
    check_java()
    check_test_comments()
    check_runtime_packages()
    check_boot4_jackson3()
    check_logging_contract()
    check_runtime_storage_contract()
    check_no_temporary_build_or_delivery_paths()

    if ERRORS:
        for issue in ERRORS:
            print(f"ERROR {issue}", file=sys.stderr)
        print(f"INFINITY SOURCE POLICY FAILED：{len(ERRORS)} 个问题", file=sys.stderr)
        return 1
    print("INFINITY SOURCE POLICY PASSED")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
