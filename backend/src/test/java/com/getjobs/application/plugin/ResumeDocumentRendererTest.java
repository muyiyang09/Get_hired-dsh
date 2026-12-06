package com.getjobs.application.plugin;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class ResumeDocumentRendererTest {

    private static TailoredResume sample() {
        return new TailoredResume(
                "张三",
                "大模型算法工程师",
                "13800000000 | 上海 | github.com/example",
                "3 年 CV/LLM 经验，做过检索增强、模型压缩和线上部署，目标是大模型应用岗位。",
                List.of("Python", "PyTorch", "LangChain", "RAG"),
                List.of(new TailoredResume.Project("智能问答", "负责人", "2025", List.of("召回率提升 12%", "上线 3 个业务线"))),
                List.of(new TailoredResume.Experience("某公司", "算法工程师", "2023-2025", List.of("负责模型训练与部署"))),
                List.of(new TailoredResume.Education("某大学", "计算机", "硕士", "2020-2023")),
                List.of("RAG", "LLM"),
                List.of("摘要已按 JD 重写")
        );
    }

    @Test
    void writesDocx() throws Exception {
        byte[] bytes = new ResumeDocumentRenderer().docx(sample());
        assertTrue(bytes.length > 1_000);
        assertEquals('P', bytes[0]);
        assertEquals('K', bytes[1]);

        try (XWPFDocument document = new XWPFDocument(new ByteArrayInputStream(bytes))) {
            String text = document.getParagraphs().stream()
                    .map(paragraph -> paragraph.getText() == null ? "" : paragraph.getText())
                    .collect(Collectors.joining("\n"));
            assertTrue(text.contains("张三"));
            assertTrue(text.contains("智能问答"));
            assertFalse(text.contains("摘要已按 JD 重写"), "notes 不能写进简历");
        }
    }

    @Test
    void writesPdfWhenChineseFontExists() throws Exception {
        boolean font = new File("C:/Windows/Fonts/simhei.ttf").isFile()
                || new File("C:/Windows/Fonts/msyh.ttc").isFile()
                || new File("/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc").isFile();
        Assumptions.assumeTrue(font, "系统没有可用的中文字体，跳过 PDF 测试");
        byte[] bytes = new ResumeDocumentRenderer().pdf(sample());
        assertTrue(bytes.length > 1_000);
        assertEquals('%', bytes[0]);
        assertEquals('P', bytes[1]);
        assertEquals('D', bytes[2]);
        assertEquals('F', bytes[3]);

        try (PDDocument document = PDDocument.load(bytes)) {
            assertEquals(1, document.getNumberOfPages());
            String text = new PDFTextStripper().getText(document);
            assertTrue(text.contains("张三"));
            assertTrue(text.contains("智能问答"));
            assertFalse(text.contains("摘要已按 JD 重写"), "notes 不能写进简历");
        }
    }
}
