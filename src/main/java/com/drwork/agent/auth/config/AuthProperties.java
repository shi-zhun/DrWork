package com.drwork.agent.auth.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * V2.2 用户认证配置属性。
 * <p>
 * 对应 application.yml 中 {@code agent.auth.*} 配置项。
 */
@Data
@ConfigurationProperties(prefix = "agent.auth")
public class AuthProperties {

    /** 是否启用认证; 关闭时所有接口免鉴权(V2.1 兼容模式) */
    private boolean enabled = true;

    /** JWT 配置 */
    private Jwt jwt = new Jwt();

    /** 鉴权白名单(无需 Token 即可访问的路径前缀) */
    private List<String> permitPaths = new ArrayList<>(List.of(
            "/api/auth/login",
            "/api/auth/register",
            "/api/auth/captcha",
            "/api/auth/refresh",
//            "/api/models",
            // /v3/api-docs 与 /swagger-ui 不再匿名: 由 SecurityConfig 收紧为管理员权限(yml 同步)
            // 上传文件匿名访问: 用 Ant 通配 /** 放行所有子路径(图片 URL 如 /api/files/uploads/2026/08/31/xxx.png)。
            // 需与 SecurityConfig.authorizeExchange 的 Ant pathMatchers 语义一致;
            // isPermitted 已支持把结尾 "/**" 还原为前缀做 startsWith, 两处匹配口径统一。
            "/api/files/uploads/**",
            // 工作区 HTML 预览: iframe 子资源带不上 Bearer 头, 由预览令牌在端点内自行验签。
            // 通配只覆盖 /api/workspaces/{id}/preview/{token}/** 这一段, 不放行其他工作区接口。
            "/api/workspaces/*/preview/**"
    ));

    /** 登录失败锁定策略 */
    private LoginLock loginLock = new LoginLock();

    /** 注册人机验证(自建图形验证码)配置 */
    private Captcha captcha = new Captcha();

    /** 注册接口按 IP 限频配置 */
    private RegisterLimit registerLimit = new RegisterLimit();

    /** 用户自定义模型配置 */
    private UserModel userModel = new UserModel();

    /** 跨域(CORS)配置 —— 全站唯一一处来源, 不再另建 CorsWebFilter Bean */
    private Cors cors = new Cors();

    @Data
    public static class Jwt {

        /**
         * 随仓发布的默认密钥 —— <b>公开可知, 仅供占位</b>。
         * <p>单独提为常量: {@code SecretGuard} 要按它判定"是否仍是默认值", 而这里又是它的初始化值 ——
         * 两处各写一份字面量的话, 改了这边忘了那边就会让校验静默失效。
         */
        public static final String DEFAULT_SECRET =
                "dcdr-agent-v22-default-secret-key-change-me-in-production-please-32bytes";

        /** HMAC-SHA256 密钥; 生产环境务必通过环境变量 JWT_SECRET 注入(缺省会被 SecretGuard 拒绝启动) */
        private String secret = DEFAULT_SECRET;

        /**
         * 是否允许使用内置默认密钥(默认否)。
         * <p>开启后启动不再被拦, 但 Token 可被任何人伪造 —— 只应在"仅本机、不对外暴露"时打开。
         * 之所以做成配置而不是判断 profile: 是否生产环境无法从代码可靠推断, 判断权交给部署方。
         */
        private boolean allowDefaultSecret = false;

        /** Access Token 有效期 */
        private Duration accessTtl = Duration.ofHours(24);
        /** Refresh Token 有效期 */
        private Duration refreshTtl = Duration.ofDays(7);
        /** Token 签发者 */
        private String issuer = "dcdr-agent";
    }

    /**
     * 注册人机验证: 服务端本地生成的滑块验证码 + 工作量证明(PoW), 不接短信/邮件/第三方验证码服务 —— 零费用、零外部账号。
     * <p>为什么只挡注册不挡登录: 注册是匿名写入口(可批量刷号), 登录已有 5 次失败锁定兜底。
     * <p>为什么不用字符图形码: 4 位字符图对现代 OCR 基本透明; 滑块落点+轨迹+PoW 的组合
     * 抬高的是脚本的整体仿造成本(还要跑浏览器级交互与哈希计算), 与个人自部署的被攻击面匹配。
     */
    @Data
    public static class Captcha {
        /** 总开关; 关掉后注册接口不再校验人机验证, 前端也不展示滑块(行为回到未加验证前)。 */
        private boolean enabled = true;
        /** PoW 难度: 要求 SHA-256(prefix:nonce) 以多少个十六进制 0 开头(有效范围 1-6, 4 约 6.5 万次哈希) */
        private int powDifficulty = 4;
        /** 滑块落点容差(像素, 有效范围 1-20): 用户手拖的精度不可能分毫不差, 太小会误杀真人 */
        private int sliderTolerance = 6;
        /** 验证码有效期; 过期或已被用过一次后必须重新获取 */
        private Duration ttl = Duration.ofMinutes(5);
        /** 每 IP 每小时最多签发次数(防无限刷题面做离线定位/代解农场预热); 真人刷新远达不到 */
        private int maxIssuesPerHour = 60;
    }

    /**
     * 注册接口按 IP 限频: 与验证码互补 —— 验证码挡"单次像不像人", 限频挡"同 IP 高频重试/轮换账号"。
     * 反代后所有用户共用一个出口 IP 时这个阈值等于全局注册上限, 部署方按暴露方式调。
     */
    @Data
    public static class RegisterLimit {
        /** 总开关; 关掉后注册接口不限频(与验证码开关独立) */
        private boolean enabled = true;
        /** 窗口内单个 IP 最多尝试次数(真人正常注册远达不到这个量级) */
        private int maxAttempts = 10;
        /** 限频窗口 */
        private Duration window = Duration.ofHours(1);
    }

    /**
     * 用户自定义模型(baseUrl 指向用户自填的服务地址, 服务端会拿着用户 Key 向它发请求)。
     * <p>默认拦环回/私网/链路本地地址: 否则任意登录用户可把服务端当跳板打内网服务(盲 SSRF)。
     * 本地 Ollama 等合法本地模型场景需部署方显式打开 allowPrivateBaseUrl 并自行承担该口子 ——
     * 打开后等于把这个能力交给所有能建自定义模型的用户, 只应在信任注册人群的实例上开。
     */
    @Data
    public static class UserModel {
        /** 是否允许自定义模型 baseUrl 指向环回/私网地址(默认否) */
        private boolean allowPrivateBaseUrl = false;
    }

    @Data
    public static class LoginLock {
        /** 触发锁定的连续失败次数 */
        private int maxFailures = 5;
        /** 锁定时长 */
        private Duration lockTtl = Duration.ofMinutes(30);
    }

    /**
     * CORS 白名单。
     * <p>
     * <b>为什么必须可配</b>: 前端经隧道 / 自建域名 / 内网 IP 访问时, 浏览器发出的 POST
     * (登录、改会话、发消息都是 POST) 会带上 {@code Origin: https://<域名>}; 若该来源不在白名单里,
     * Spring 的 CORS 过滤器会在进入 Controller 之前直接判为非法跨域并回 <b>403 Invalid CORS request</b>,
     * 而同一页面的 GET 请求不带 Origin、一切正常 —— 极易被误判成"账号或 Token 有问题"。
     * <p>
     * 语义同 Spring 的 {@code allowedOriginPatterns}: 支持 {@code *} 通配(如 {@code https://*.ts.net}),
     * 且可与 {@code allowCredentials=true} 共存; 若写成单个 {@code *} 并携带凭证, Spring 会直接拒绝请求。
     */
    @Data
    public static class Cors {

        /** 允许的 Origin 模式列表; 逗号分隔即可从环境变量整体覆盖 */
        private List<String> allowedOriginPatterns = new ArrayList<>(List.of(
                "http://localhost:*",
                "http://127.0.0.1:*"));
    }
}
