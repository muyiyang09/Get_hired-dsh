package com.getjobs.application.plugin;

import com.getjobs.application.service.AiService;
import org.json.JSONArray;
import org.json.JSONObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 按目标 JD 定制简历。
 *
 * <p>只做"改写与重排"，不编造事实：提示词明确要求只能使用原简历里的公司、时间、
 * 学历、项目和成果；JD 里出现但原简历没有依据的关键词，只能放进 notes 提醒用户，
 * 不能直接塞进正文。
 *
 * <p>输出结构化 JSON，由 {@link ResumeDocumentRenderer} 渲染成 DOCX/PDF；
 * 这样前端可以预览、后端可以复用同一份数据导出两种格式。
 */
@Service
public class ResumeTailorService {

    private static final Logger log = LoggerFactory.getLogger(ResumeTailorService.class);

    private static final int MAX_RESUME_CHARS = 6_000;
    private static final int MAX_JD_CHARS = 3_000;
    private static final int MAX_OUTPUT_TOKENS = 2_500;

    private final AiService aiService;

    public ResumeTailorService(AiService aiService) {
        this.aiService = aiService;
    }

    /**
     * 生成定制简历。
     *
     * @throws IllegalArgumentException 简历或 JD 为空
     * @throws IllegalStateException    模型调用或解析失败
     */
    public TailoredResume tailor(String resumeText, String jd, String jobTitle, String company) {
        if (resumeText == null || resumeText.isBlank()) {
            throw new IllegalArgumentException("简历内容为空，请先导入一份简历。");
        }
        if (jd == null || jd.trim().length() < 10) {
            throw new IllegalArgumentException("JD 太短，请粘贴完整的岗位描述（至少 10 个字）。");
        }

        String prompt = buildPrompt(
                truncate(resumeText, MAX_RESUME_CHARS),
                truncate(jd.trim(), MAX_JD_CHARS),
                safe(jobTitle),
                safe(company)
        );

        String reply;
        try {
            reply = aiService.sendRequest(prompt, MAX_OUTPUT_TOKENS);
        } catch (RuntimeException error) {
            log.warn("按 JD 定制简历调用模型失败: {}", error.getMessage());
            throw new IllegalStateException("调用大模型失败：" + error.getMessage(), error);
        }

        TailoredResume parsed = parse(reply);
        if (parsed == null) {
            throw new IllegalStateException("模型没有返回可解析的定制简历，请重试一次；如果反复失败，换一个指令遵循更好的模型。");
        }
        return parsed;
    }

    /** 构造定制提示词。包级可见，便于单元测试。 */
    static String buildPrompt(String resumeText, String jd, String jobTitle, String company) {
        return """
                你是资深简历顾问。请根据目标岗位 JD，把下面这份原始简历改写成一份一页纸定制简历。
                只允许使用原始简历里已经存在的事实；不得编造公司、时间、学历、项目、技能或数字成果。

                目标岗位：%s
                目标公司：%s
                目标 JD：
                ---
                %s
                ---

                改写要求：
                1. 摘要重写：用 80-120 个汉字，直接对准 JD 的核心要求，突出最相关的技术栈、项目成果和求职意向。
                2. 项目重排：按与 JD 的相关性从高到低排序，最多保留 3 个项目；每个项目 2-3 条 bullet，优先保留可量化成果。
                3. 技能重排：最多 10 个技能，把 JD 要求且原简历有依据的技能放前面；原简历没有依据的 JD 关键词不要硬塞。
                4. 工作/实习经历：最多 2 段，每段 2-3 条 bullet；没有工作经历就留空数组。
                5. 教育经历：最多 2 条。
                6. 所有内容必须能在一页 A4 内放下，句子短、动词开头、不要空话。
                7. notes 写 2-4 条提醒：你改了什么、哪些 JD 关键词原简历没有依据、用户投递前需要核对什么。

                只输出一个 JSON 对象，不要 markdown 代码块、不要解释。字段固定为：
                {
                  "name": "姓名",
                  "title": "求职意向/岗位标题",
                  "contact": "电话 | 邮箱 | 城市 | GitHub（只保留原文有的）",
                  "summary": "重写后的摘要",
                  "skills": ["技能1", "技能2"],
                  "projects": [
                    {"name": "项目名", "role": "角色", "period": "时间", "bullets": ["成果1", "成果2"]}
                  ],
                  "experience": [
                    {"company": "公司", "role": "职位", "period": "时间", "bullets": ["成果1", "成果2"]}
                  ],
                  "education": [
                    {"school": "学校", "major": "专业", "degree": "学历", "period": "时间"}
                  ],
                  "keywords": ["JD 关键词"],
                  "notes": ["提醒1", "提醒2"]
                }

                原始简历：
                ---
                %s
                ---
                """.formatted(
                safe(jobTitle).isEmpty() ? "（未提供）" : safe(jobTitle),
                safe(company).isEmpty() ? "（未提供）" : safe(company),
                jd,
                resumeText
        );
    }

    /** 解析模型返回的 JSON；兼容 ```json 包裹和前后多余文字。 */
    static TailoredResume parse(String reply) {
        if (reply == null || reply.isBlank()) return null;
        String text = reply.replace("```json", "").replace("```", "").trim();
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) return null;
        try {
            JSONObject json = new JSONObject(text.substring(start, end + 1));
            return new TailoredResume(
                    clip(json.optString("name", ""), 60),
                    clip(json.optString("title", ""), 80),
                    clip(json.optString("contact", ""), 160),
                    clip(json.optString("summary", ""), 240),
                    stringList(json.optJSONArray("skills"), 10, 40),
                    projects(json.optJSONArray("projects")),
                    experience(json.optJSONArray("experience")),
                    education(json.optJSONArray("education")),
                    stringList(json.optJSONArray("keywords"), 12, 40),
                    stringList(json.optJSONArray("notes"), 4, 160)
            );
        } catch (RuntimeException error) {
            log.warn("定制简历 JSON 解析失败: {}", error.getMessage());
            return null;
        }
    }

    private static List<TailoredResume.Project> projects(JSONArray array) {
        List<TailoredResume.Project> values = new ArrayList<>();
        if (array == null) return values;
        for (int i = 0; i < array.length() && values.size() < 3; i++) {
            JSONObject item = array.optJSONObject(i);
            if (item == null) continue;
            String name = clip(item.optString("name", ""), 80);
            List<String> bullets = stringList(item.optJSONArray("bullets"), 3, 160);
            if (name.isEmpty() && bullets.isEmpty()) continue;
            values.add(new TailoredResume.Project(
                    name,
                    clip(item.optString("role", ""), 60),
                    clip(item.optString("period", ""), 40),
                    bullets
            ));
        }
        return values;
    }

    private static List<TailoredResume.Experience> experience(JSONArray array) {
        List<TailoredResume.Experience> values = new ArrayList<>();
        if (array == null) return values;
        for (int i = 0; i < array.length() && values.size() < 2; i++) {
            JSONObject item = array.optJSONObject(i);
            if (item == null) continue;
            String company = clip(item.optString("company", ""), 80);
            List<String> bullets = stringList(item.optJSONArray("bullets"), 3, 160);
            if (company.isEmpty() && bullets.isEmpty()) continue;
            values.add(new TailoredResume.Experience(
                    company,
                    clip(item.optString("role", ""), 60),
                    clip(item.optString("period", ""), 40),
                    bullets
            ));
        }
        return values;
    }

    private static List<TailoredResume.Education> education(JSONArray array) {
        List<TailoredResume.Education> values = new ArrayList<>();
        if (array == null) return values;
        for (int i = 0; i < array.length() && values.size() < 2; i++) {
            JSONObject item = array.optJSONObject(i);
            if (item == null) continue;
            String school = clip(item.optString("school", ""), 80);
            if (school.isEmpty()) continue;
            values.add(new TailoredResume.Education(
                    school,
                    clip(item.optString("major", ""), 60),
                    clip(item.optString("degree", ""), 40),
                    clip(item.optString("period", ""), 40)
            ));
        }
        return values;
    }

    private static List<String> stringList(JSONArray array, int max, int maxLength) {
        List<String> values = new ArrayList<>();
        if (array == null) return values;
        for (int i = 0; i < array.length() && values.size() < max; i++) {
            String value = clip(array.optString(i, ""), maxLength);
            if (!value.isEmpty()) values.add(value);
        }
        return values;
    }

    private static String clip(String value, int max) {
        if (value == null) return "";
        String text = value.trim();
        return text.length() <= max ? text : text.substring(0, max);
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
