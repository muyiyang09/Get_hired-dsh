package com.getjobs.worker.utils;

import lombok.extern.slf4j.Slf4j;

import java.util.*;

import static com.getjobs.worker.utils.Constant.UNLIMITED_CODE;

@Slf4j
public class JobUtils {

    public static String appendParam(String name, String value) {
        if (isUnlimited(value)) {
            return "";
        }
        return "&" + name + "=" + value;
    }

    public static String appendListParam(String name, List<String> values) {
        // 0（UNLIMITED_CODE）和中文“不限”都表示该参数不设置。
        // 51job 新版把 jobArea=不限 当成无效地区，会直接返回 0 个岗位；
        // 这里统一过滤掉，让请求回到全国/不限。
        if (values == null || values.isEmpty()) {
            return "";
        }
        if (values.stream().anyMatch(JobUtils::isUnlimited)) {
            return "";
        }
        return "&" + name + "=" + String.join(",", values);
    }

    private static boolean isUnlimited(String value) {
        return value == null
                || value.isEmpty()
                || Objects.equals(UNLIMITED_CODE, value)
                || "不限".equals(value.trim());
    }

    // getConfig(Class<T>) 方法已移除；配置改为由各平台服务通过数据库读取构建

    /**
     * 计算并格式化时间（毫秒）
     *
     * @param startDate 开始时间
     * @param endDate   结束时间
     * @return 格式化后的时间字符串，格式为 "HH:mm:ss"
     */
    public static String formatDuration(Date startDate, Date endDate) {
        long durationMillis = endDate.getTime() - startDate.getTime();
        long seconds = (durationMillis / 1000) % 60;
        long minutes = (durationMillis / (1000 * 60)) % 60;
        long hours = durationMillis / (1000 * 60 * 60);
        return String.format("%d时%d分%d秒", hours, minutes, seconds);
    }

    /**
     * 将给定的毫秒时间戳转换为格式化的时间字符串
     *
     * @param durationSeconds 持续时间的时间戳（秒）
     * @return 格式化后的时间字符串，格式为 "HH:mm:ss"
     */
    public static String formatDuration(long durationSeconds) {
        long seconds = durationSeconds % 60;
        long minutes = (durationSeconds / 60) % 60;
        long hours = durationSeconds / 3600; // 直接计算总小时数

        return String.format("%d时%d分%d秒", hours, minutes, seconds);
    }


    // 定时任务相关方法已移除：系统不再支持定时推送

    public static int getRandomNumberInRange(int min, int max) {
        if (min > max) {
            throw new IllegalArgumentException("max must be greater than or equal to min");
        }
        Random random = new Random();
        return random.nextInt((max - min) + 1) + min;
    }

    public static void main(String[] args) {
        Date star = new Date();
        PlaywrightUtil.sleep(3);
        String a = formatDuration(star, new Date());
        System.out.println(a);
    }
}
