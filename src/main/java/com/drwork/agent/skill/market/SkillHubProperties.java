package com.drwork.agent.skill.market;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * SkillHub 技能市场配置 (V3.1)。
 * <p>
 * <b>SkillHub 是什么</b>: WorkBuddy 技能市场背后的服务, 提供分类/列表/搜索/详情/版本
 * 等<b>公开只读</b>接口 ({@code https://lightmake.site})。本项目把它当作一个
 * <b>可选的技能来源</b> —— 用于发现技能、借用它的分类体系与第三方安全扫描结论。
 * <p>
 * <b>默认关闭</b>: 与 {@code agent.v3.plugin}、{@code agent-tools.sandbox} 等同口径 ——
 * 这是一个<b>指向外部服务</b>的能力, 是否允许出网应由部署方显式决定, 而不是默认就往外连。
 * 关闭时所有市场接口直接返回明确提示, 不发起任何网络请求。
 * <p>
 * <b>整包下载</b>: 公开发现接口只给元数据, 但 {@code api.skillhub.cn/api/v1/download}
 * 会 302 到对象存储的整包 zip（WorkBuddy 客户端同款通道）。市场引入优先下载整包并走
 * {@code SkillPackageService.importZip}; 下载不可用/未启用时降级为元数据骨架, 不假装整包安装。
 */
@Data
@ConfigurationProperties(prefix = "agent.skill.hub")
public class SkillHubProperties {

    /** 是否启用技能市场(默认关闭; 关闭时不发起任何外部请求) */
    private boolean enabled = false;

    /** SkillHub 服务地址 */
    private String baseUrl = "https://lightmake.site";

    /**
     * 是否启用整包下载（默认开启；失败/未开放时市场引入会降级为元数据骨架并告警）。
     */
    private boolean downloadEnabled = true;

    /**
     * 整包下载服务地址。与发现层的 {@link #baseUrl} 分开：实测发现层在 lightmake.site，
     * 而 {@code /api/v1/download} 在 api.skillhub.cn（302 到对象存储 zip）。
     */
    private String downloadBaseUrl = "https://api.skillhub.cn";

    /**
     * 可选 {@code X-API-Key}；需要鉴权的技能从这里注入，空 = 不带。
     * <p>只从环境变量/配置注入，禁止把真实 key 写进仓库或日志。
     */
    private String downloadApiKey = "";

    /** 整包下载超时（秒）：比发现层 10s 略长，zip 可能上百 KB */
    private int downloadTimeoutSeconds = 30;

    /** 单次整包下载字节上限（与技能整包导入上限同量级，防异常大包） */
    private long maxDownloadBytes = 20L * 1024 * 1024;

    /** 下载重定向最大次数（302 → 对象存储） */
    private int maxRedirects = 5;

    /**
     * 出站响应超时(秒)。
     * <p>
     * 与 WorkBuddy 客户端保持一致(它自己是 10s) —— 市场是"锦上添花"的能力,
     * 不该让用户为了浏览市场而等一个慢请求。
     */
    private int timeoutSeconds = 10;

    /**
     * 分类/详情的内存缓存时长(秒)。
     * <p>
     * 分类几乎不变、详情变化很慢, 而这两者是最频繁被点开的; 缓存能把外部依赖
     * 从"每次点击"降为"每 TTL 一次", 也让上游抖动时页面仍可用。
     */
    private int cacheTtlSeconds = 300;

    /** 单次请求最多返回多少条(兜底上限, 防止前端传入超大 pageSize 打爆上游) */
    private int maxPageSize = 50;

    /** 出站 User-Agent(便于上游识别流量来源) */
    private String userAgent = "dcdr-agent/3.1 (skill-market)";
}
