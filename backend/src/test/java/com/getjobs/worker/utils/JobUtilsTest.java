package com.getjobs.worker.utils;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class JobUtilsTest {

    @Test
    void treatsChineseUnlimitedAsNoFilter() {
        assertEquals("", JobUtils.appendListParam("jobArea", List.of("不限")));
        assertEquals("", JobUtils.appendListParam("jobArea", List.of("0")));
        assertEquals("", JobUtils.appendParam("sl", "不限"));
        assertEquals("&jobArea=530", JobUtils.appendListParam("jobArea", List.of("530")));
        assertEquals("&sl=10-20K", JobUtils.appendParam("sl", "10-20K"));
    }
}
