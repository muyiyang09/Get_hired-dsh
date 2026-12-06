package com.getjobs.application.plugin;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BossResumeRequestScannerTest {

    @Test
    void detectsResumeRequests() {
        assertTrue(BossResumeRequestScanner.isResumeRequest("方便发一份简历吗？"));
        assertTrue(BossResumeRequestScanner.isResumeRequest("简历发我一下"));
        assertTrue(BossResumeRequestScanner.isResumeRequest("请提供附件简历"));
        assertTrue(BossResumeRequestScanner.isResumeRequest("传一份简历过来"));
    }

    @Test
    void ignoresCompletedOrNegativeMessages() {
        assertFalse(BossResumeRequestScanner.isResumeRequest("简历已收到"));
        assertFalse(BossResumeRequestScanner.isResumeRequest("收到简历，我看看"));
        assertFalse(BossResumeRequestScanner.isResumeRequest("不需要简历"));
        assertFalse(BossResumeRequestScanner.isResumeRequest("不用发简历"));
        assertFalse(BossResumeRequestScanner.isResumeRequest("简历不合适"));
        assertFalse(BossResumeRequestScanner.isResumeRequest("我发你一份简历"));
        assertFalse(BossResumeRequestScanner.isResumeRequest("我发您一份简历"));
        assertFalse(BossResumeRequestScanner.isResumeRequest("简历已发"));
        assertFalse(BossResumeRequestScanner.isResumeRequest("简历已发送"));
        assertFalse(BossResumeRequestScanner.isResumeRequest("你好，在吗"));
        assertFalse(BossResumeRequestScanner.isResumeRequest(null));
    }
}
