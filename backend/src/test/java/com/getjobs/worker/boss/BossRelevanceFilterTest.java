package com.getjobs.worker.boss;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 岗位相关性兜底：逐 JD 模式下，不相关岗位由模型返回 false 后跳过。
 */
class BossRelevanceFilterTest {

    @Test
    void relevanceInstructionRequiresFalseForUnrelatedJobs() {
        String text = Boss.relevanceInstruction();
        assertTrue(text.contains("只输出 false"));
        assertTrue(text.contains("电商运营"));
        assertTrue(text.contains("不要生成招呼语"));
    }

    @Test
    void rejectResponseIsRecognized() {
        assertTrue(Boss.isAiRejectResponse("false"));
        assertTrue(Boss.isAiRejectResponse("False。"));
        assertTrue(Boss.isAiRejectResponse("`false`"));
        assertFalse(Boss.isAiRejectResponse("您好，我熟悉 LangGraph 多 Agent 编排"));
    }
}
