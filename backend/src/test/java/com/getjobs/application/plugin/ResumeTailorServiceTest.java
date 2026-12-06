package com.getjobs.application.plugin;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ResumeTailorServiceTest {

    @Test
    void parsesStructuredResume() {
        TailoredResume resume = ResumeTailorService.parse("""
                {"name":"张三","title":"大模型算法工程师","contact":"13800000000 | 上海",
                 "summary":"3 年 CV/LLM 经验，做过检索增强和模型压缩。",
                 "skills":["Python","PyTorch","LangChain"],
                 "projects":[{"name":"智能问答","role":"负责人","period":"2025",
                   "bullets":["把召回率提升 12%","上线 3 个业务线"]}],
                 "experience":[{"company":"某公司","role":"算法工程师","period":"2023-2025",
                   "bullets":["负责模型训练与部署"]}],
                 "education":[{"school":"某大学","major":"计算机","degree":"硕士","period":"2020-2023"}],
                 "keywords":["RAG","PyTorch"],
                 "notes":["摘要已按 JD 重写","JD 中的 Kubernetes 原文没有依据"]}
                """);
        assertNotNull(resume);
        assertEquals("张三", resume.name());
        assertEquals(3, resume.skills().size());
        assertEquals(1, resume.projects().size());
        assertEquals("把召回率提升 12%", resume.projects().get(0).bullets().get(0));
        assertEquals(1, resume.experience().size());
        assertEquals(1, resume.education().size());
        assertEquals(2, resume.notes().size());
    }

    @Test
    void acceptsFencedJsonAndSurroundingText() {
        TailoredResume resume = ResumeTailorService.parse("结果如下：\n```json\n" + """
                {"name":"李四","summary":"摘要"}
                """ + "\n```");
        assertNotNull(resume);
        assertEquals("李四", resume.name());
        assertEquals("摘要", resume.summary());
    }

    @Test
    void rejectsInvalidPayloadAndCapsLongLists() {
        assertNull(ResumeTailorService.parse(null));
        assertNull(ResumeTailorService.parse("模型没有返回 JSON"));
        TailoredResume resume = ResumeTailorService.parse("""
                {"name":"王五","projects":[
                  {"name":"P1","bullets":["a","b","c","d"]},
                  {"name":"P2"},{"name":"P3"},{"name":"P4"}],
                 "skills":["1","2","3","4","5","6","7","8","9","10","11","12"]}
                """);
        assertNotNull(resume);
        assertEquals(3, resume.projects().size());
        assertEquals(3, resume.projects().get(0).bullets().size());
        assertEquals(10, resume.skills().size());
    }
}
