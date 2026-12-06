package com.getjobs.worker.boss;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 学历兜底过滤：Boss 搜索会漏出高于配置的硕士/博士岗位。
 */
class BossDegreeFilterTest {

    @Test
    void bachelorRejectsMasterAndDoctor() {
        List<String> bachelor = List.of("203");
        assertTrue(Boss.isDegreeAboveConfigured(bachelor, "硕士"));
        assertTrue(Boss.isDegreeAboveConfigured(bachelor, "博士"));
        assertFalse(Boss.isDegreeAboveConfigured(bachelor, "本科"));
        assertFalse(Boss.isDegreeAboveConfigured(bachelor, "大专"));
        assertFalse(Boss.isDegreeAboveConfigured(bachelor, "学历不限"));
        assertFalse(Boss.isDegreeAboveConfigured(bachelor, ""));
        assertFalse(Boss.isDegreeAboveConfigured(bachelor, null));
    }

    @Test
    void unlimitedOrEmptyConfigNeverFilters() {
        assertFalse(Boss.isDegreeAboveConfigured(List.of("0"), "博士"));
        assertFalse(Boss.isDegreeAboveConfigured(List.of("不限"), "博士"));
        assertFalse(Boss.isDegreeAboveConfigured(List.of(), "博士"));
        assertFalse(Boss.isDegreeAboveConfigured(null, "博士"));
    }

    @Test
    void onlySelectedHigherDegreesAreAllowed() {
        List<String> bachelorAndMaster = List.of("203", "204");
        assertFalse(Boss.isDegreeAboveConfigured(bachelorAndMaster, "硕士"));
        assertTrue(Boss.isDegreeAboveConfigured(bachelorAndMaster, "博士"));

        List<String> doctor = List.of("205");
        assertFalse(Boss.isDegreeAboveConfigured(doctor, "博士"));
        assertFalse(Boss.isDegreeAboveConfigured(doctor, "硕士"));
    }
}
