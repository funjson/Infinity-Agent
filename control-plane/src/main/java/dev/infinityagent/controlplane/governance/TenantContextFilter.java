package dev.infinityagent.controlplane.governance;

import dev.infinityagent.controlplane.config.InfinityGovernanceProperties;
import dev.infinityagent.domain.tenant.TenantRef;
import dev.infinityagent.governance.TenantContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Objects;

/**
 * 把上游认证网关已经确认的租户安装到同步请求上下文。
 *
 * <p>该过滤器本身不认证调用方。只有部署在会移除外部同名请求头并重新注入认证结果的
 * 可信网关之后，才允许开启 header 模式；默认始终使用单租户兼容值。</p>
 */
public final class TenantContextFilter extends OncePerRequestFilter {
    private final InfinityGovernanceProperties properties;

    /**
     * 创建租户上下文过滤器。
     */
    public TenantContextFilter(InfinityGovernanceProperties properties) {
        this.properties = Objects.requireNonNull(properties, "properties 不能为空");
    }

    /**
     * 解析认证租户并在请求结束后恢复线程上下文。
     */
    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        TenantRef tenant;
        try {
            tenant = resolveTenant(request);
        } catch (IllegalArgumentException rejected) {
            response.sendError(HttpServletResponse.SC_BAD_REQUEST, "租户标识不合法");
            return;
        }
        try (TenantContext.Scope ignored = TenantContext.open(tenant)) {
            filterChain.doFilter(request, response);
        }
    }

    /**
     * 根据可信请求头开关解析租户。
     */
    private TenantRef resolveTenant(HttpServletRequest request) {
        if (!properties.isTrustedTenantHeaderEnabled()) {
            return TenantRef.defaultRef();
        }
        String value = request.getHeader(properties.getTenantHeaderName());
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("可信网关未提供租户标识");
        }
        return new TenantRef(value);
    }
}
