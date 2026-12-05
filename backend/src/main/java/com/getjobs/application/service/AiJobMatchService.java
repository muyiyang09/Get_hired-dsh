package com.getjobs.application.service;

import com.getjobs.application.entity.AiEntity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.json.JSONArray;
import org.json.JSONObject;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 岗位匹配打分。
 *
 * <p>Boss 侧原本只有「匹配吗」的 yes/no 判断；智联的数量更多、标题更杂，
 * 只给二元结果不好解释。这里让模型输出 0-100 分、推荐与否、命中/缺失关键词
 * 和一句理由，投递前低于阈值就跳过，并把结果落库供数据页展示。
 *
 * <p>失败开放：AI 不可用、预算用尽或解析失败都返回 {@code null}，
 * 调用方继续投递，不能因为省钱把整批岗位停掉。
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class AiJobMatchService {

    /** 复用现有的「AI 岗位匹配过滤」开关，开启后智联也参与打分。 */
    public static final String KEY_ENABLED = "AI_SKIP_MISMATCH";
    /** 最低匹配分；低于该分数不投。 */
    public static final String KEY_MIN_SCORE = "AI_MATCH_MIN_SCORE";
    public static final int DEFAULT_MIN_SCORE = 60;

    private final AiService aiService;

    /** 是否开启 AI 岗位匹配过滤。 */
    public boolean enabled() {
        return aiService.getBoolSetting(KEY_ENABLED, false);
    }

    /** 最低匹配分，限制在 0-100。 */
    public int minScore() {
        int value = aiService.getIntSetting(KEY_MIN_SCORE, DEFAULT_MIN_SCORE);
        return Math.max(0, Math.min(100, value));
    }

    /** 一次打分结果。 */
    public record MatchResult(
            int score,
            boolean recommend,
            String reason,
            List<String> matched,
            List<String> missing
    ) {
        /** 明确不推荐，或分数低于阈值，都跳过。 */
        public boolean shouldSkip(int minScore) {
            return !recommend || score < minScore;
        }

        public String matchedText() {
            return String.join("、", matched);
        }

        public String missingText() {
            return String.join("、", missing);
        }
    }

    /**
     * 评估一个岗位。
     *
     * @return {@code null} 表示信息不足或 AI 调用失败，调用方应继续投递
     */
    public MatchResult evaluate(String title, String company, String salary, String location,
                                String experience, String degree, String jd) {
        AiEntity ai = aiService.getAiConfig();
        String introduce = ai == null || ai.getIntroduce() == null ? "" : ai.getIntroduce().trim();
        if (introduce.isEmpty()) {
            log.info("AI 匹配打分跳过：ai.introduce 为空，没有可对比的求职者介绍");
            return null;
        }
        String prompt = buildPrompt(introduce, title, company, salary, location, experience, degree, jd);
        try {
            String reply = aiService.sendRequest(prompt, 400);
            MatchResult result = parse(reply);
            if (result == null) {
                log.warn("AI 匹配打分结果无法解析，继续投递: {}", truncate(reply, 160));
            }
            return result;
        } catch (Exception error) {
            log.warn("AI 匹配打分失败，继续投递: {}", error.getMessage());
            return null;
        }
    }

    /** 构造打分提示词。包级可见，便于单元测试。 */
    static String buildPrompt(String introduce, String title, String company, String salary,
                              String location, String experience, String degree, String jd) {
        return "你是求职岗位匹配评估器。请只输出一个 JSON 对象，不要 markdown、不要解释、不要多余文字。\n"
                + "JSON 结构：{\"score\":0到100的整数,\"recommend\":true或false,"
                + "\"matched\":[\"命中关键词\"],\"missing\":[\"缺失关键词\"],\"reason\":\"不超过60字的中文理由\"}\n"
                + "评分参考：技术栈/技能匹配 40 分；项目或实习经历匹配 30 分；行业/业务方向匹配 15 分；"
                + "地点/薪资/学历/经验匹配 15 分。\n"
                + "信息不足时按保守估计，不要编造求职者的经历、年限、技能或成果。\n"
                + "求职者介绍：" + truncate(introduce, 800) + "\n"
                + "岗位名称：" + safe(title) + "\n"
                + "公司：" + safe(company) + "\n"
                + "薪资：" + safe(salary) + "\n"
                + "地点：" + safe(location) + "\n"
                + "经验要求：" + safe(experience) + "\n"
                + "学历要求：" + safe(degree) + "\n"
                + "岗位描述：" + truncate(jd, 1500);
    }

    /** 解析模型返回的 JSON；兼容 ```json 包裹和前后多余文字。 */
    static MatchResult parse(String reply) {
        if (reply == null || reply.isBlank()) return null;
        String text = reply.replace("```json", "").replace("```", "").trim();
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) return null;
        try {
            JSONObject json = new JSONObject(text.substring(start, end + 1));
            int score = json.optInt("score", -1);
            if (score < 0) return null;
            score = Math.max(0, Math.min(100, score));
            boolean recommend = json.optBoolean("recommend", true);
            String reason = json.optString("reason", "").trim();
            if (reason.length() > 160) reason = reason.substring(0, 160);
            return new MatchResult(
                    score,
                    recommend,
                    reason,
                    textList(json.optJSONArray("matched")),
                    textList(json.optJSONArray("missing"))
            );
        } catch (Exception error) {
            return null;
        }
    }

    private static List<String> textList(JSONArray array) {
        List<String> values = new ArrayList<>();
        if (array == null) return values;
        for (int i = 0; i < array.length() && values.size() < 8; i++) {
            String value = array.optString(i, "").trim();
            if (!value.isEmpty()) values.add(value);
        }
        return values;
    }

    private static String safe(String value) {
        return value == null ? "" : value.trim();
    }

    private static String truncate(String value, int max) {
        if (value == null) return "";
        String text = value.trim();
        return text.length() <= max ? text : text.substring(0, max);
    }
}
