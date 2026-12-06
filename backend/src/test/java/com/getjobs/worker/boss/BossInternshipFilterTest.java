package com.getjobs.worker.boss;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 实习兜底过滤：Boss 搜索会混入全职/校招正式岗。
 */
class BossInternshipFilterTest {

    @Test
    void rejectsFullTimeAndKeepsInternships() {
        // 全职社招 / 校招正式岗
        assertFalse(Boss.isInternshipJob("大模型部署交付工程师", "20-35K·15薪", "3-5年", "0"));
        assertFalse(Boss.isInternshipJob("校招-大模型算法工程师-广州", "15-26K·14薪", "在校/应届", "5"));
        assertFalse(Boss.isInternshipJob("大模型算法工程师", "15-30K", "经验不限", "0"));

        // 实习：标题、按天计薪、实习排期或 Boss jobType=4
        assertTrue(Boss.isInternshipJob("大模型算法实习生", "200-300元/天", "5天/周 3个月", "4"));
        assertTrue(Boss.isInternshipJob("AI开发实习工程师", "4-8K", "4天/周 6个月", "5"));
        assertTrue(Boss.isInternshipJob("多模态大模型算法实习生（微调/后训练）", "8-9K", "经验不限", "0"));
        assertTrue(Boss.isInternshipJob("某岗位", "150-200元/天", "经验不限", "6"));
        assertTrue(Boss.isInternshipJob("某岗位", "8-9K", "经验不限", "4"));
    }

    @Test
    void onlyFiltersWhenConfiguredInternship() {
        assertTrue(Boss.isInternshipOnlyConfigured("4"));
        assertTrue(Boss.isInternshipOnlyConfigured("1902"));
        assertTrue(Boss.isInternshipOnlyConfigured("实习"));
        assertFalse(Boss.isInternshipOnlyConfigured("1901"));
        assertFalse(Boss.isInternshipOnlyConfigured("全职"));
        assertFalse(Boss.isInternshipOnlyConfigured("0"));
        assertFalse(Boss.isInternshipOnlyConfigured(null));
    }
}
