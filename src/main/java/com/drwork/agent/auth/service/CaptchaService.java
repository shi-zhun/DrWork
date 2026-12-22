package com.drwork.agent.auth.service;

import com.drwork.agent.auth.config.AuthProperties;
import com.drwork.agent.auth.dto.AuthDtos;
import com.drwork.agent.common.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 注册人机验证: 服务端本地生成的滑块验证码 + 工作量证明(PoW)。
 * <p>
 * <b>为什么弃用字符图形码</b>: 字符图对现代 OCR/多模态模型基本透明, 注释与预算都花了也拦不住脚本;
 * 滑块的落点、拖动轨迹(耗时/单调性/步长)再叠加 PoW 哈希计算, 要求调用方完整仿造一遍浏览器交互
 * 并付出实际算力, 与个人自部署的被攻击面(匿名批量注册)匹配。强度上限仍是自建方案的天花板:
 * 它抬高成本, 不承诺挡住针对性破解 —— 真正的量级防护靠 {@link RegisterRateLimiter} 按 IP 限频兜底。
 * <p>
 * <b>为什么不用第三方方案</b>: 手机短信必须走付费网关; Turnstile/reCAPTCHA 类虽有免费档,
 * 但要外部账号、联网校验且大陆访问不稳定; 本项目是个人自部署单实例, 服务端本地校验足够。
 * <p>
 * 校验口径: 答案(targetX/powPrefix)暂存进程内存(与登录失败计数同一已知约束, 多实例需迁 Redis)。
 * 验证码<b>用过一次即失效</b> —— 无论对错都销毁, 防同一道题反复试错爆破。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CaptchaService {

    static final int WIDTH = 320;
    static final int HEIGHT = 160;
    static final int PIECE_SIZE = 44;
    /** 拖动轨迹的最低可信门槛: 真人手拖过缺口通常要数百毫秒且有数十个采样点, 瞬移提交必然被拒 */
    private static final long MIN_DURATION_MS = 500;
    private static final int MIN_POINTS = 5;
    private static final int MAX_STEP_PX = 80;

    private final AuthProperties authProperties;
    private final SecureRandom random = new SecureRandom();

    /** captchaId -> 正确答案与 PoW 谜题 */
    private final Map<String, Entry> challenges = new ConcurrentHashMap<>();

    private record Entry(int targetX, String powPrefix, int powDifficulty, LocalDateTime expiresAt) {
        boolean expired() {
            return LocalDateTime.now().isAfter(expiresAt);
        }
    }

    public boolean isEnabled() {
        return authProperties.getCaptcha().isEnabled();
    }

    /** 签发一道新题: 背景(带缺口)+拼图块+PoW 谜题; 关闭时返回 enabled=false 且不生成图片、不入内存表。 */
    public AuthDtos.CaptchaResponse issue() {
        AuthDtos.CaptchaResponse resp = new AuthDtos.CaptchaResponse();
        resp.setEnabled(isEnabled());
        if (!isEnabled()) {
            return resp;
        }
        cleanupExpired();

        int pieceY = 10 + random.nextInt(HEIGHT - PIECE_SIZE - 20);
        int targetX = 60 + random.nextInt(WIDTH - PIECE_SIZE - 80);
        BufferedImage background = renderBackground();
        // 先从完整底图裁拼图块, 再在背景上挖缺口 —— 两张图必须同源于同一底图, 边缘才能对齐
        BufferedImage piece = background.getSubimage(targetX, pieceY, PIECE_SIZE, PIECE_SIZE);
        drawGap(background, targetX, pieceY);

        String captchaId = UUID.randomUUID().toString().replace("-", "");
        String powPrefix = HexFormat.of().formatHex(randomBytes(16));
        int difficulty = effectiveDifficulty();
        challenges.put(captchaId,
                new Entry(targetX, powPrefix, difficulty, LocalDateTime.now().plus(ttl())));

        resp.setCaptchaId(captchaId);
        resp.setBackgroundImage(toDataUri(background));
        resp.setPieceImage(toDataUri(copyOf(piece)));
        resp.setWidth(WIDTH);
        resp.setHeight(HEIGHT);
        resp.setPieceSize(PIECE_SIZE);
        resp.setPieceY(pieceY);
        resp.setPowPrefix(powPrefix);
        resp.setPowDifficulty(difficulty);
        resp.setExpiresIn(Math.max(1, ttl().toSeconds()));
        return resp;
    }

    /**
     * 校验并销毁验证码(一次性: 校验即移除, 对错都移除)。依次核对落点、轨迹、PoW。
     * 关闭时直接放行 —— 关掉 = 注册行为回到加验证前, 供本地/脚本调用方回退。
     */
    public void verify(String captchaId, Integer sliderX, String powNonce, Long durationMs,
                       List<AuthDtos.SliderPoint> points) {
        if (!isEnabled()) {
            return;
        }
        if (captchaId == null || captchaId.isBlank() || sliderX == null
                || powNonce == null || powNonce.isBlank()) {
            throw new BusinessException(400, "请先完成人机验证", "CAPTCHA_REQUIRED");
        }
        Entry entry = challenges.remove(captchaId.trim());
        if (entry == null || entry.expired()) {
            throw new BusinessException(400, "验证码已过期, 请刷新后重试", "CAPTCHA_EXPIRED");
        }
        if (Math.abs(sliderX - entry.targetX()) > effectiveTolerance()) {
            throw new BusinessException(400, "滑块位置不正确, 请对准缺口", "CAPTCHA_INVALID");
        }
        verifyTrajectory(durationMs, points, sliderX);
        if (!checkPow(entry, powNonce.trim())) {
            throw new BusinessException(400, "人机验证未通过, 请重试", "POW_INVALID");
        }
    }

    /** 每 5 分钟清一轮过期项, 与登录失败记录的清理节奏同口径, 防内存表无限膨胀。 */
    @Scheduled(fixedDelay = 5 * 60 * 1000L)
    public void cleanupExpired() {
        challenges.entrySet().removeIf(e -> e.getValue().expired());
    }

    // ===== 轨迹校验 =====

    /**
     * 轨迹全部由浏览器端上报, 攻击脚本当然能伪造 —— 这三条只挡"瞬移/直线匀速"的偷懒脚本,
     * 真正的成本在 PoW 与限频。不在这里假装它能证明人类身份。
     */
    private void verifyTrajectory(Long durationMs, List<AuthDtos.SliderPoint> points, int sliderX) {
        if (durationMs == null || durationMs < MIN_DURATION_MS
                || points == null || points.size() < MIN_POINTS) {
            throw invalidTrajectory();
        }
        // 轨迹末点必须与落点 sliderX 一致(±3px 手抖): 只验各自独立字段会让"轨迹拖到 A、落点报 B"蒙混过关
        if (Math.abs(points.get(points.size() - 1).getX() - sliderX) > 3) {
            throw invalidTrajectory();
        }
        long prevT = -1;
        int prevX = 0;
        boolean first = true;
        for (AuthDtos.SliderPoint p : points) {
            // x 基本单调(允许 3px 手抖回退)、时间非减、单步位移不能瞬移(首个采样点无前驱, 跳过步长比较)
            if (p.getT() < prevT || (!first && (p.getX() < prevX - 3 || Math.abs(p.getX() - prevX) > MAX_STEP_PX))) {
                throw invalidTrajectory();
            }
            first = false;
            prevT = p.getT();
            prevX = p.getX();
        }
    }

    private BusinessException invalidTrajectory() {
        return new BusinessException(400, "拖动轨迹异常, 请手动拖动滑块重试", "CAPTCHA_TRAJECTORY");
    }

    // ===== PoW =====

    private boolean checkPow(Entry entry, String nonce) {
        String hash = sha256Hex(entry.powPrefix() + ":" + nonce);
        return hash.startsWith("0".repeat(entry.powDifficulty()));
    }

    public static String sha256Hex(String input) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception e) {
            throw new BusinessException(500, "验证计算失败", "CAPTCHA_VERIFY_FAILED");
        }
    }

    // ===== 出图 =====

    /** 底色 + 随机装饰(圆/线/噪点): 没有语义内容可识别, 滑块题面靠缺口形状对齐而非OCR */
    private BufferedImage renderBackground() {
        BufferedImage img = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int hueBase = random.nextInt(360);
            for (int y = 0; y < HEIGHT; y++) {
                g.setColor(Color.getHSBColor((hueBase / 360f), 0.35f, 0.55f + 0.35f * y / HEIGHT));
                g.drawLine(0, y, WIDTH, y);
            }
            for (int i = 0; i < 14; i++) {
                g.setColor(Color.getHSBColor(random.nextFloat(), 0.5f, 0.45f + random.nextFloat() * 0.5f));
                int r = 8 + random.nextInt(30);
                g.drawOval(random.nextInt(WIDTH), random.nextInt(HEIGHT), r, r);
            }
            g.setStroke(new BasicStroke(1.4f));
            for (int i = 0; i < 4; i++) {
                g.setColor(Color.getHSBColor(random.nextFloat(), 0.6f, 0.4f));
                g.drawLine(random.nextInt(WIDTH), random.nextInt(HEIGHT),
                        random.nextInt(WIDTH), random.nextInt(HEIGHT));
            }
            for (int i = 0; i < 180; i++) {
                g.setColor(Color.getHSBColor(random.nextFloat(), 0.4f, 0.3f + random.nextFloat() * 0.7f));
                g.fillRect(random.nextInt(WIDTH), random.nextInt(HEIGHT), 2, 2);
            }
        } finally {
            g.dispose();
        }
        return img;
    }

    private void drawGap(BufferedImage background, int x, int y) {
        Graphics2D g = background.createGraphics();
        try {
            g.setColor(new Color(0, 0, 0, 130));
            g.fillRect(x, y, PIECE_SIZE, PIECE_SIZE);
            g.setStroke(new BasicStroke(2f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER,
                    1f, new float[]{6f, 4f}, 0f));
            g.setColor(new Color(255, 255, 255, 200));
            g.drawRect(x + 1, y + 1, PIECE_SIZE - 3, PIECE_SIZE - 3);
        } finally {
            g.dispose();
        }
    }

    /** getSubimage 与原图共享数据会被后续挖缺口污染, 必须拷贝成独立图再编码 */
    private BufferedImage copyOf(BufferedImage src) {
        BufferedImage copy = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = copy.createGraphics();
        try {
            g.drawImage(src, 0, 0, null);
            g.setColor(new Color(255, 255, 255, 220));
            g.setStroke(new BasicStroke(2f));
            g.drawRect(1, 1, src.getWidth() - 3, src.getHeight() - 3);
        } finally {
            g.dispose();
        }
        return copy;
    }

    private String toDataUri(BufferedImage img) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(img, "png", out);
            return "data:image/png;base64," + Base64.getEncoder().encodeToString(out.toByteArray());
        } catch (Exception e) {
            throw new BusinessException(500, "验证码生成失败", "CAPTCHA_GENERATE_FAILED");
        }
    }

    // ===== 配置钳制 =====

    private Duration ttl() {
        Duration ttl = authProperties.getCaptcha().getTtl();
        return ttl == null ? Duration.ofMinutes(5) : ttl;
    }

    private int effectiveDifficulty() {
        return Math.max(1, Math.min(6, authProperties.getCaptcha().getPowDifficulty()));
    }

    private int effectiveTolerance() {
        return Math.max(1, Math.min(20, authProperties.getCaptcha().getSliderTolerance()));
    }

    private byte[] randomBytes(int n) {
        byte[] bytes = new byte[n];
        random.nextBytes(bytes);
        return bytes;
    }
}
