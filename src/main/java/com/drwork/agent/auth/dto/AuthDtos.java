package com.drwork.agent.auth.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * V2.2 认证相关 DTO 集合(集中放置, 减少文件数)。
 */
public class AuthDtos {

    private AuthDtos() {}

    /** 注册请求 */
    @Data
    @Schema(description = "用户注册请求")
    public static class RegisterRequest {
        @Schema(description = "用户名(3-64 字符, 字母数字下划线)", example = "alice", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "用户名不能为空")
        @Size(min = 3, max = 64, message = "用户名长度需在 3-64 字符之间")
        @Pattern(regexp = "^[a-zA-Z0-9_]+$", message = "用户名仅支持字母/数字/下划线")
        private String username;

        @Schema(description = "密码(8 位以上, 含大小写字母与数字)", example = "Passw0rd", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "密码不能为空")
        @Size(min = 8, max = 64, message = "密码长度需在 8-64 字符之间")
        @Pattern(regexp = "^(?=.*[a-z])(?=.*[A-Z])(?=.*\\d).*$", message = "密码需同时包含小写字母、大写字母和数字")
        private String password;

        @Schema(description = "邮箱(可选)")
        private String email;

        @Schema(description = "滑块验证码 ID(GET /api/auth/captcha 返回; agent.auth.captcha.enabled=true 时必填)")
        private String captchaId;

        @Schema(description = "滑块最终落点 x(原图坐标系, 见 CaptchaResponse.width)")
        private Integer sliderX;

        @Schema(description = "PoW 解: SHA-256(powPrefix:powNonce) 以 powDifficulty 个十六进制 0 开头")
        private String powNonce;

        @Schema(description = "拖动总耗时(毫秒), 服务端据此拦瞬移式提交")
        private Long durationMs;

        @Schema(description = "拖动轨迹采样点(x 为原图坐标, t 为相对毫秒)")
        private java.util.List<SliderPoint> points;
    }

    /** 滑块拖动轨迹采样点 */
    @Data
    @Schema(description = "滑块轨迹采样点")
    public static class SliderPoint {
        @Schema(description = "原图坐标 x")
        private int x;
        @Schema(description = "相对拖动开始的毫秒")
        private long t;
    }

    /** 滑块人机验证响应 */
    @Data
    @Schema(description = "滑块人机验证响应")
    public static class CaptchaResponse {
        @Schema(description = "是否启用了验证; false 时前端不展示滑块、注册接口不校验")
        private boolean enabled;
        @Schema(description = "验证码 ID, 注册时原样带回")
        private String captchaId;
        @Schema(description = "带缺口的背景图 data URI(PNG), 直接用作 <img> 的 src")
        private String backgroundImage;
        @Schema(description = "拼图块 data URI(PNG), 拖动时按 sliderX 摆到背景上")
        private String pieceImage;
        @Schema(description = "原图宽(像素), 前端按比例把显示坐标换算回原图坐标")
        private int width;
        @Schema(description = "原图高(像素)")
        private int height;
        @Schema(description = "拼图块边长(像素)")
        private int pieceSize;
        @Schema(description = "拼图块的 y(像素), 拖动全程不变")
        private int pieceY;
        @Schema(description = "PoW 谜题前缀(随机 hex), 解是 nonce 使 SHA-256(前缀:nonce) 以 0 开头")
        private String powPrefix;
        @Schema(description = "PoW 难度: 哈希需以多少个十六进制 0 开头")
        private int powDifficulty;
        @Schema(description = "有效期(秒)")
        private long expiresIn;
    }

    /** 登录请求 */
    @Data
    @Schema(description = "用户登录请求")
    public static class LoginRequest {
        @Schema(description = "用户名", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "用户名不能为空")
        private String username;

        @Schema(description = "密码", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "密码不能为空")
        private String password;
    }

    /** 刷新 Token 请求 */
    @Data
    @Schema(description = "刷新 Token 请求")
    public static class RefreshRequest {
        @Schema(description = "Refresh Token", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank(message = "refreshToken 不能为空")
        private String refreshToken;
    }

    /** 登录/注册响应 */
    @Data
    @Schema(description = "认证响应(含 Access/Refresh Token 与用户信息)")
    public static class AuthResponse {
        @Schema(description = "Access Token (24h), 用于 API 鉴权")
        private String accessToken;
        @Schema(description = "Refresh Token (7d), 用于续签")
        private String refreshToken;
        @Schema(description = "Token 类型", example = "Bearer")
        private String tokenType = "Bearer";
        @Schema(description = "Access Token 有效期(秒)")
        private long expiresIn;
        @Schema(description = "当前用户信息")
        private UserInfo user;
    }

    /** 用户信息(脱敏, 不含密码) */
    @Data
    @Schema(description = "用户信息(脱敏)")
    public static class UserInfo {
        private String id;
        private String username;
        private String email;
        private String role;
        private String status;
        private java.time.LocalDateTime createdAt;
    }

    /**
     * 游客体验响应。
     * <p>
     * 结构上与 {@link AuthResponse} 兼容（前端复用同一套 setAuth），但没有 refreshToken ——
     * 游客会话是一次性的，过期就重新领，不做续签。
     */
    @Data
    @Schema(description = "游客体验响应")
    public static class GuestResponse {
        @Schema(description = "Access Token (短期), 用于 API 鉴权")
        private String accessToken;
        @Schema(description = "Token 类型", example = "Bearer")
        private String tokenType = "Bearer";
        @Schema(description = "Token 有效期(秒)")
        private long expiresIn;
        @Schema(description = "游客用户信息")
        private UserInfo user;
    }

    /** 修改密码请求 */
    @Data
    @Schema(description = "修改密码请求")
    public static class ChangePasswordRequest {
        @Schema(description = "原密码", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank
        private String oldPassword;
        @Schema(description = "新密码(8 位以上, 含大小写字母与数字)", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank
        @Size(min = 8, max = 64)
        @Pattern(regexp = "^(?=.*[a-z])(?=.*[A-Z])(?=.*\\d).*$", message = "新密码需同时包含小写字母、大写字母和数字")
        private String newPassword;
    }
}
