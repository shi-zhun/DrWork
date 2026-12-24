package com.drwork.agent.dto;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TokenDetailTest {

    @Test
    void aggregatesCallsAndSplitsInputOutput() {
        TokenDetail.Call c1 = new TokenDetail.Call();
        c1.setPurpose("round-1");
        c1.setInput(100);
        c1.setOutput(50);
        c1.setCacheRead(80);
        c1.setCacheWrite(0);
        c1.setReasoning(10);

        TokenDetail.Call c2 = new TokenDetail.Call();
        c2.setPurpose("round-2");
        c2.setInput(200);
        c2.setOutput(30);
        c2.setCacheRead(150);
        c2.setCacheWrite(20);
        c2.setReasoning(5);

        TokenDetail d = TokenDetail.of(List.of(c1, c2));
        assertEquals(380, d.getTotal());
        assertEquals(300, d.getInput());
        assertEquals(230, d.getCacheRead());
        assertEquals(20, d.getCacheWrite());
        assertEquals(50, d.getCacheMiss());
        assertEquals(80, d.getOutput());
        assertEquals(15, d.getReasoning());
        assertEquals(65, d.getAnswer());
        assertEquals(2, d.getCalls().size());
    }

    @Test
    void clampsProviderAnomaliesToKeepPartsSummingToTotal() {
        TokenDetail.Call c = new TokenDetail.Call();
        c.setInput(10);
        c.setOutput(5);
        c.setCacheRead(99);
        c.setCacheWrite(50);
        c.setReasoning(9);

        TokenDetail d = TokenDetail.of(List.of(c));
        assertEquals(10, d.getCacheRead());
        assertEquals(0, d.getCacheWrite());
        assertEquals(0, d.getCacheMiss());
        assertEquals(5, d.getReasoning());
        assertEquals(0, d.getAnswer());
        assertEquals(d.getInput() + d.getOutput(), d.getTotal());
        assertEquals(d.getCacheRead() + d.getCacheWrite() + d.getCacheMiss(), d.getInput());
        assertEquals(d.getReasoning() + d.getAnswer(), d.getOutput());
    }
}
