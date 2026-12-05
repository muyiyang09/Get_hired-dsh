package com.getjobs.application.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AiJobMatchServiceTest {

    @Test
    void parsesPlainJson() {
        AiJobMatchService.MatchResult result = AiJobMatchService.parse(
                "{\"score\":85,\"recommend\":true,\"matched\":[\"Java\",\"Spring\"],"
                        + "\"missing\":[\"Kubernetes\"],\"reason\":\"技术栈高度匹配\"}");
        assertNotNull(result);
        assertEquals(85, result.score());
        assertTrue(result.recommend());
        assertEquals("Java、Spring", result.matchedText());
        assertEquals("Kubernetes", result.missingText());
        assertEquals("技术栈高度匹配", result.reason());
    }

    @Test
    void acceptsFencedJsonAndSurroundingText() {
        AiJobMatchService.MatchResult result = AiJobMatchService.parse(
                "这是结果：\n```json\n{\"score\":62,\"recommend\":false,\"matched\":[],"
                        + "\"missing\":[],\"reason\":\"方向不一致\"}\n```");
        assertNotNull(result);
        assertEquals(62, result.score());
        assertFalse(result.recommend());
        assertTrue(result.shouldSkip(60));
    }

    @Test
    void clampsScoreAndHandlesMissingFields() {
        AiJobMatchService.MatchResult result = AiJobMatchService.parse("{\"score\":120}");
        assertNotNull(result);
        assertEquals(100, result.score());
        assertTrue(result.recommend());
        assertEquals("", result.reason());
    }

    @Test
    void rejectsInvalidPayload() {
        assertNull(AiJobMatchService.parse(null));
        assertNull(AiJobMatchService.parse(""));
        assertNull(AiJobMatchService.parse("模型说这个岗位不错"));
        assertNull(AiJobMatchService.parse("{\"recommend\":true}"));
        assertNull(AiJobMatchService.parse("{\"score\":-1}"));
    }

    @Test
    void promptCarriesJobFieldsAndTruncatesJd() {
        String jd = "x".repeat(2000);
        String prompt = AiJobMatchService.buildPrompt("会 Java 和 Python", "AI 工程师",
                "某公司", "20-30K", "深圳", "3-5 年", "本科", jd);
        assertTrue(prompt.contains("AI 工程师"));
        assertTrue(prompt.contains("深圳"));
        assertTrue(prompt.contains("只输出一个 JSON"));
        assertFalse(prompt.contains("x".repeat(1600)));
    }
}
