package dev.infinityagent.controlplane.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * 保存 Skill 根目录和单文件读取预算。
 */
@ConfigurationProperties("infinity.agent.skills")
public class InfinitySkillProperties {
    private boolean enabled;
    private List<String> roots = new ArrayList<>();
    private int maximumContentBytes = 131_072;

    /** 返回是否启用 Skill 发现。 */
    public boolean isEnabled() {
        return enabled;
    }

    /** 设置是否启用 Skill 发现。 */
    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    /** 返回按低到高优先级排列的 Skill 根目录。 */
    public List<String> getRoots() {
        return List.copyOf(roots);
    }

    /** 设置 Skill 根目录。 */
    public void setRoots(List<String> roots) {
        this.roots = new ArrayList<>(roots);
    }

    /** 返回单个 SKILL.md 最大字节数。 */
    public int getMaximumContentBytes() {
        return maximumContentBytes;
    }

    /** 设置单个 SKILL.md 最大字节数。 */
    public void setMaximumContentBytes(int maximumContentBytes) {
        this.maximumContentBytes = maximumContentBytes;
    }
}
