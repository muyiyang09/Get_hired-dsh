package com.getjobs.application.plugin;

import java.util.List;

/**
 * 按 JD 定制后的一页纸简历。
 *
 * <p>字段全部是可选的：模型可能只返回其中一部分，渲染器必须能接受 null/空列表。
 * 结构刻意保持扁平，方便前端预览和 DOCX/PDF 两种渲染共用。
 */
public record TailoredResume(
        String name,
        String title,
        String contact,
        String summary,
        List<String> skills,
        List<Project> projects,
        List<Experience> experience,
        List<Education> education,
        List<String> keywords,
        List<String> notes
) {
    public record Project(String name, String role, String period, List<String> bullets) {}

    public record Experience(String company, String role, String period, List<String> bullets) {}

    public record Education(String school, String major, String degree, String period) {}
}
