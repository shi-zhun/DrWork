package com.drwork.agent.auth.service;

import com.drwork.agent.auth.config.AuthProperties;
import com.drwork.agent.auth.dto.AuthDtos;
import com.drwork.agent.common.exception.BusinessException;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 滑块+PoW 人机验证: 签发 / 落点 / 轨迹 / PoW / 一次性消费 / 过期 / 关闭放行。 */
class CaptchaServiceTest {

    private CaptchaService service() {
        return new CaptchaService(new AuthProperties());
    }

    /** 从内存表取正确答案(生产代码不暴露, 测试靠反射读 Entry 字段)。 */
    private record Issued(String captchaId, int targetX, String powPrefix, int difficulty) {}

    private Issued issued(CaptchaService svc) throws Exception {
        AuthDtos.CaptchaResponse resp = svc.issue();
        Field f = CaptchaService.class.getDeclaredField("challenges");
        f.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<String, Object> challenges = (Map<String, Object>) f.get(svc);
        Object entry = challenges.get(resp.getCaptchaId());
        assertNotNull(entry, "签发后内存表里应有该题");
        return new Issued(resp.getCaptchaId(), intField(entry, "targetX"),
                (String) objField(entry, "powPrefix"), intField(entry, "powDifficulty"));
    }

    private static Object objField(Object o, String name) throws Exception {
        Method m = o.getClass().getDeclaredMethod(name);
        m.setAccessible(true);
        return m.invoke(o);
    }

    private static int intField(Object o, String name) throws Exception {
        return (Integer) objField(o, name);
    }

    /** 在测试侧解 PoW: 与前端 solvePow 同一公式 SHA-256(prefix:nonce) */
    private String solvePow(String prefix, int difficulty) {
        String target = "0".repeat(difficulty);
        for (int nonce = 0; ; nonce++) {
            if (CaptchaService.sha256Hex(prefix + ":" + nonce).startsWith(target)) {
                return String.valueOf(nonce);
            }
        }
    }

    /** 一条能过轨迹校验的真人式轨迹: 单调前进、步长温和、耗时约 1.2 秒 */
    private List<AuthDtos.SliderPoint> humanTrail(int fromX, int toX) {
        List<AuthDtos.SliderPoint> points = new ArrayList<>();
        int steps = 12;
        for (int i = 0; i <= steps; i++) {
            AuthDtos.SliderPoint p = new AuthDtos.SliderPoint();
            p.setX(fromX + (toX - fromX) * i / steps);
            p.setT(i * 100L);
            points.add(p);
        }
        return points;
    }

    @Test
    void issueReturnsSliderAndPowChallenge() {
        AuthDtos.CaptchaResponse resp = service().issue();
        assertTrue(resp.isEnabled());
        assertFalse(resp.getCaptchaId().isBlank());
        assertTrue(resp.getBackgroundImage().startsWith("data:image/png;base64,"));
        assertTrue(resp.getPieceImage().startsWith("data:image/png;base64,"));
        assertEquals(320, resp.getWidth());
        assertEquals(4, resp.getPowDifficulty());
        assertEquals(300, resp.getExpiresIn());
    }

    @Test
    void correctSliderTrajectoryAndPowPassesAndIsConsumed() throws Exception {
        CaptchaService svc = service();
        Issued issue = issued(svc);
        svc.verify(issue.captchaId(), issue.targetX(),
                solvePow(issue.powPrefix(), issue.difficulty()), 1200L,
                humanTrail(0, issue.targetX()));
        // 一次性: 同一道题第二次进来按已过期拒绝
        BusinessException e = assertThrows(BusinessException.class, () ->
                svc.verify(issue.captchaId(), issue.targetX(),
                        solvePow(issue.powPrefix(), issue.difficulty()), 1200L,
                        humanTrail(0, issue.targetX())));
        assertEquals("验证码已过期, 请刷新后重试", e.getMessage());
    }

    @Test
    void wrongSliderPositionRejected() throws Exception {
        CaptchaService svc = service();
        Issued issue = issued(svc);
        int wrongX = issue.targetX() + 60;
        BusinessException e = assertThrows(BusinessException.class, () ->
                svc.verify(issue.captchaId(), wrongX,
                        solvePow(issue.powPrefix(), issue.difficulty()), 1200L,
                        humanTrail(0, wrongX)));
        assertEquals("滑块位置不正确, 请对准缺口", e.getMessage());
    }

    @Test
    void teleportTrajectoryRejected() throws Exception {
        CaptchaService svc = service();
        Issued issue = issued(svc);
        // 落点对但轨迹中途大幅回跳(瞬移伪造的典型形态): 回退 30px 超过允许的 3px 手抖,
        // 与 targetX 取值无关地必然触发(旧写法一步跳到 targetX, 当 targetX<=80 时步长不超限会放行)
        List<AuthDtos.SliderPoint> points = List.of(
                point(0, 0), point(issue.targetX() / 2, 100), point(issue.targetX(), 200),
                point(Math.max(0, issue.targetX() - 30), 300), point(issue.targetX(), 1200));
        BusinessException e = assertThrows(BusinessException.class, () ->
                svc.verify(issue.captchaId(), issue.targetX(),
                        solvePow(issue.powPrefix(), issue.difficulty()), 1200L, points));
        assertEquals("拖动轨迹异常, 请手动拖动滑块重试", e.getMessage());
    }

    @Test
    void tooFastTrajectoryRejected() throws Exception {
        CaptchaService svc = service();
        Issued issue = issued(svc);
        BusinessException e = assertThrows(BusinessException.class, () ->
                svc.verify(issue.captchaId(), issue.targetX(),
                        solvePow(issue.powPrefix(), issue.difficulty()), 80L,
                        humanTrail(0, issue.targetX())));
        assertEquals("拖动轨迹异常, 请手动拖动滑块重试", e.getMessage());
    }

    @Test
    void badPowRejected() throws Exception {
        CaptchaService svc = service();
        Issued issue = issued(svc);
        BusinessException e = assertThrows(BusinessException.class, () ->
                svc.verify(issue.captchaId(), issue.targetX(), "not-the-solution", 1200L,
                        humanTrail(0, issue.targetX())));
        assertEquals("人机验证未通过, 请重试", e.getMessage());
    }

    private AuthDtos.SliderPoint point(int x, long t) {
        AuthDtos.SliderPoint p = new AuthDtos.SliderPoint();
        p.setX(x);
        p.setT(t);
        return p;
    }

    @Test
    void missingParamsRejectedWhenEnabled() {
        CaptchaService svc = service();
        BusinessException e = assertThrows(BusinessException.class, () ->
                svc.verify(null, null, null, null, null));
        assertEquals("请先完成人机验证", e.getMessage());
    }

    @Test
    void expiredChallengeRejected() throws Exception {
        AuthProperties props = new AuthProperties();
        props.getCaptcha().setTtl(Duration.ofSeconds(-1)); // 签发即过期
        CaptchaService svc = new CaptchaService(props);
        Issued issue = issued(svc);
        BusinessException e = assertThrows(BusinessException.class, () ->
                svc.verify(issue.captchaId(), issue.targetX(), "0", 1200L,
                        humanTrail(0, issue.targetX())));
        assertEquals("验证码已过期, 请刷新后重试", e.getMessage());
    }

    @Test
    void disabledPassesThroughAndIssuesNothing() {
        AuthProperties props = new AuthProperties();
        props.getCaptcha().setEnabled(false);
        CaptchaService svc = new CaptchaService(props);
        AuthDtos.CaptchaResponse resp = svc.issue();
        assertFalse(resp.isEnabled());
        assertNull(resp.getBackgroundImage());
        svc.verify(null, null, null, null, null); // 关闭时不校验, 老客户端也能注册
    }
}
