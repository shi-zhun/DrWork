package com.drwork.agent.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 一条回答的 Token 消耗明细（V4.1）。
 * <p>
 * 与消息气泡下方的「本次消耗」同一笔账：把这一轮回答内发生的各次模型调用（工具循环每轮、
 * 收尾轮、插话续写轮）按输入/输出/缓存/思考汇总，供弹层展示。
 * <p>
 * 缓存口径：与供应商 usage 一致，{@code input} 是总输入；{@code cacheRead} 是命中前缀缓存的部分，
 * {@code cacheWrite} 是写入前缀缓存的部分，{@code cacheMiss = input - cacheRead - cacheWrite}。
 * 输出的 {@code reasoning} 来自供应商上报的思考 token（未上报为 0），{@code answer = output - reasoning}。
 */
@Data
@Schema(description = "Token 消耗明细")
public class TokenDetail {

    /** 总计 = input + output */
    private int total;
    /** 输入合计（prompt） */
    private int input;
    /** 输入中命中前缀缓存的 token */
    private int cacheRead;
    /** 输入中未命中缓存的 token */
    private int cacheMiss;
    /** 输入中写入前缀缓存的 token（仅部分供应商上报） */
    private int cacheWrite;
    /** 输出合计（completion） */
    private int output;
    /** 输出中的思考过程 token（未上报为 0） */
    private int reasoning;
    /** 输出中的回复内容 token */
    private int answer;
    /** 本次回答内的逐次模型调用明细（按发生顺序） */
    private List<Call> calls = new ArrayList<>();

    /** 单次模型调用明细 */
    @Data
    @Schema(description = "单次模型调用明细")
    public static class Call {
        private String purpose;
        private String model;
        private int input;
        private int output;
        private int total;
        private int cacheRead;
        private int cacheWrite;
        private int reasoning;
        private long durationMs;
        private boolean interrupted;
        /** true=供应商实测 usage，false=本地估算（模型未返回 usage 时的兜底） */
        private boolean estimated;
    }

    /**
     * 由逐次调用汇总出整条回答的明细。
     * <p>
     * 逐项夹紧，保证界面上的分项相加恰好等于上一级（缓存三类之和 = 输入、思考/回复之和 = 输出），
     * 不把供应商口径差异（如缓存读超过输入）直接摆给用户。
     */
    public static TokenDetail of(List<Call> calls) {
        TokenDetail detail = new TokenDetail();
        List<Call> list = calls == null ? new ArrayList<>() : new ArrayList<>(calls);
        int in = 0;
        int out = 0;
        int read = 0;
        int write = 0;
        int think = 0;
        for (Call c : list) {
            if (c == null) continue;
            normalizeCall(c);
            in += c.getInput();
            out += c.getOutput();
            read += c.getCacheRead();
            write += c.getCacheWrite();
            think += c.getReasoning();
        }
        detail.setInput(in);
        detail.setOutput(out);
        detail.setTotal(in + out);
        detail.setCacheRead(Math.min(read, in));
        detail.setCacheWrite(Math.min(write, in - detail.getCacheRead()));
        detail.setCacheMiss(in - detail.getCacheRead() - detail.getCacheWrite());
        detail.setReasoning(Math.min(think, out));
        detail.setAnswer(out - detail.getReasoning());
        detail.setCalls(list);
        return detail;
    }

    private static void normalizeCall(Call c) {
        c.setInput(Math.max(0, c.getInput()));
        c.setOutput(Math.max(0, c.getOutput()));
        c.setTotal(c.getInput() + c.getOutput());
        c.setCacheRead(Math.max(0, Math.min(c.getCacheRead(), c.getInput())));
        c.setCacheWrite(Math.max(0, Math.min(c.getCacheWrite(), c.getInput() - c.getCacheRead())));
        c.setReasoning(Math.max(0, Math.min(c.getReasoning(), c.getOutput())));
    }
}
