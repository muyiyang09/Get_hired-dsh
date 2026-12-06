package com.getjobs.application.plugin;

import org.apache.fontbox.ttf.TrueTypeCollection;
import org.apache.fontbox.ttf.TrueTypeFont;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTBorder;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTP;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPBdr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPageMar;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPageSz;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTSectPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STBorder;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;

/**
 * 把结构化定制简历渲染成一页纸 DOCX / PDF。
 *
 * <p>两种格式共用同一份 {@link TailoredResume}，不依赖前端拼版式；DOCX 用 POI，
 * PDF 用 PDFBox + 系统中文字体。PDF 会先按 9.6pt 排，放不下就逐级缩小到 8.0pt，
 * 尽量避免出现第二页。
 */
public class ResumeDocumentRenderer {

    private static final Color TEXT = new Color(0x1F, 0x29, 0x37);
    private static final Color MUTED = new Color(0x6B, 0x72, 0x80);
    private static final Color FAINT = new Color(0x9C, 0xA3, 0xAF);
    private static final Color LINE = new Color(0xD1, 0xD5, 0xDB);

    private static final int DOCX_MAX_WIDTH = 11906;
    private static final int DOCX_MAX_HEIGHT = 16838;

    /** 生成 DOCX。 */
    public byte[] docx(TailoredResume resume) throws IOException {
        try (XWPFDocument document = new XWPFDocument();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            configurePage(document);

            addName(document, resume);
            String sub = joinNonBlank(" | ", resume.contact(), resume.title());
            if (!sub.isEmpty()) {
                XWPFParagraph paragraph = paragraph(document);
                run(paragraph, sub, 9, false, "6B7280");
            }
            addDivider(document);

            addSection(document, "核心摘要");
            addBody(document, resume.summary());

            if (!safeList(resume.skills()).isEmpty()) {
                addSection(document, "技能");
                addBody(document, String.join(" · ", safeList(resume.skills())));
            }
            if (!safeList(resume.keywords()).isEmpty()) {
                XWPFParagraph paragraph = paragraph(document);
                run(paragraph, "关键词：" + String.join("、", safeList(resume.keywords())), 8, false, "9CA3AF");
            }

            if (!safeList(resume.projects()).isEmpty()) {
                addSection(document, "项目经历");
                for (TailoredResume.Project project : safeList(resume.projects())) {
                    String head = joinNonBlank("  ", project.name(), project.role(), project.period());
                    if (!head.isEmpty()) {
                        XWPFParagraph paragraph = paragraph(document);
                        paragraph.setSpacingBefore(40);
                        run(paragraph, head, 9, true, "111827");
                    }
                    addBullets(document, project.bullets());
                }
            }

            if (!safeList(resume.experience()).isEmpty()) {
                addSection(document, "工作 / 实习经历");
                for (TailoredResume.Experience item : safeList(resume.experience())) {
                    String head = joinNonBlank("  ", item.company(), item.role(), item.period());
                    if (!head.isEmpty()) {
                        XWPFParagraph paragraph = paragraph(document);
                        paragraph.setSpacingBefore(40);
                        run(paragraph, head, 9, true, "111827");
                    }
                    addBullets(document, item.bullets());
                }
            }

            if (!safeList(resume.education()).isEmpty()) {
                addSection(document, "教育经历");
                for (TailoredResume.Education item : safeList(resume.education())) {
                    String head = joinNonBlank("  ", item.school(), item.major(), item.degree(), item.period());
                    if (!head.isEmpty()) {
                        XWPFParagraph paragraph = paragraph(document);
                        run(paragraph, head, 9, false, "374151");
                    }
                }
            }

            document.write(out);
            return out.toByteArray();
        }
    }

    /** 生成 PDF；优先 9.6pt，放不下逐级缩小。 */
    public byte[] pdf(TailoredResume resume) throws IOException {
        float[] sizes = {9.6f, 9.2f, 8.8f, 8.4f, 8.0f};
        PdfResult last = null;
        for (float size : sizes) {
            last = renderPdf(resume, size);
            if (!last.overflow()) return last.bytes();
        }
        return last == null ? new byte[0] : last.bytes();
    }

    private PdfResult renderPdf(TailoredResume resume, float baseSize) throws IOException {
        float margin = 42;
        float contentWidth = PDRectangle.A4.getWidth() - margin * 2;
        float y = PDRectangle.A4.getHeight() - margin;
        boolean overflow = false;

        try (PDDocument document = new PDDocument();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage(PDRectangle.A4);
            document.addPage(page);

            LoadedFont loaded = loadFont(document);
            try {
                try (PDPageContentStream stream = new PDPageContentStream(document, page)) {
                y = write(stream, loaded.font(), safe(resume.name()), 18.5f, TEXT, margin, y, contentWidth, 24);
                String sub = joinNonBlank(" | ", resume.contact(), resume.title());
                if (!sub.isEmpty()) {
                    y = write(stream, loaded.font(), sub, 9.2f, MUTED, margin, y, contentWidth, 14);
                }
                drawLine(stream, margin, y - 2, margin + contentWidth);

                if (!safe(resume.summary()).isEmpty()) {
                    y = heading(stream, loaded.font(), "核心摘要", margin, y - 6, contentWidth, baseSize);
                    y = write(stream, loaded.font(), resume.summary(), baseSize, TEXT, margin, y, contentWidth, baseSize * 1.55f);
                }

                List<String> skills = safeList(resume.skills());
                if (!skills.isEmpty()) {
                    y = heading(stream, loaded.font(), "技能", margin, y - 4, contentWidth, baseSize);
                    y = write(stream, loaded.font(), String.join(" · ", skills), baseSize, TEXT, margin, y, contentWidth, baseSize * 1.55f);
                }
                List<String> keywords = safeList(resume.keywords());
                if (!keywords.isEmpty()) {
                    y = write(stream, loaded.font(), "关键词：" + String.join("、", keywords), 8.2f, FAINT, margin, y, contentWidth, 12);
                }

                if (!safeList(resume.projects()).isEmpty()) {
                    y = heading(stream, loaded.font(), "项目经历", margin, y - 4, contentWidth, baseSize);
                    for (TailoredResume.Project project : safeList(resume.projects())) {
                        String head = joinNonBlank("  ", project.name(), project.role(), project.period());
                        if (!head.isEmpty()) {
                            y = write(stream, loaded.font(), head, baseSize + 0.2f, TEXT, margin, y, contentWidth, baseSize * 1.45f);
                        }
                        y = bullets(stream, loaded.font(), project.bullets(), baseSize, margin, y, contentWidth);
                    }
                }

                if (!safeList(resume.experience()).isEmpty()) {
                    y = heading(stream, loaded.font(), "工作 / 实习经历", margin, y - 4, contentWidth, baseSize);
                    for (TailoredResume.Experience item : safeList(resume.experience())) {
                        String head = joinNonBlank("  ", item.company(), item.role(), item.period());
                        if (!head.isEmpty()) {
                            y = write(stream, loaded.font(), head, baseSize + 0.2f, TEXT, margin, y, contentWidth, baseSize * 1.45f);
                        }
                        y = bullets(stream, loaded.font(), item.bullets(), baseSize, margin, y, contentWidth);
                    }
                }

                if (!safeList(resume.education()).isEmpty()) {
                    y = heading(stream, loaded.font(), "教育经历", margin, y - 4, contentWidth, baseSize);
                    for (TailoredResume.Education item : safeList(resume.education())) {
                        String head = joinNonBlank("  ", item.school(), item.major(), item.degree(), item.period());
                        if (!head.isEmpty()) {
                            y = write(stream, loaded.font(), head, baseSize, TEXT, margin, y, contentWidth, baseSize * 1.5f);
                        }
                    }
                }

                    if (y < margin) overflow = true;
                }
                document.save(out);
                return new PdfResult(out.toByteArray(), overflow);
            } finally {
                if (loaded.collection() != null) {
                    try { loaded.collection().close(); } catch (IOException ignored) { }
                }
            }
        }
    }

    private static float heading(PDPageContentStream stream, PDType0Font font, String text,
                                 float x, float y, float width, float baseSize) throws IOException {
        float next = write(stream, font, text, baseSize + 1.4f, TEXT, x, y, width, (baseSize + 1.4f) * 1.5f);
        drawLine(stream, x, next + 1, x + width);
        return next - 2;
    }

    private static float bullets(PDPageContentStream stream, PDType0Font font, List<String> items,
                                 float size, float x, float y, float width) throws IOException {
        float cursor = y;
        for (String item : safeList(items)) {
            cursor = write(stream, font, "- " + item, size, MUTED, x + 8, cursor, width - 8, size * 1.5f);
        }
        return cursor;
    }

    /** 写一段可自动换行的文本，返回下一行的 y。 */
    private static float write(PDPageContentStream stream, PDType0Font font, String text,
                               float size, Color color, float x, float y, float width, float lineHeight) throws IOException {
        String value = sanitize(text);
        if (value.isEmpty()) return y;
        float cursor = y;
        for (String line : wrap(value, font, size, width)) {
            if (cursor < 36) return cursor;
            stream.beginText();
            stream.setNonStrokingColor(color);
            stream.setFont(font, size);
            stream.newLineAtOffset(x, cursor);
            try {
                stream.showText(line);
            } catch (IllegalArgumentException error) {
                stream.showText(line.replaceAll("[^\\x20-\\x7E\\u00A0-\\uFFFF]", "?"));
            }
            stream.endText();
            cursor -= lineHeight;
        }
        return cursor;
    }

    private static List<String> wrap(String text, PDType0Font font, float size, float maxWidth) throws IOException {
        List<String> lines = new ArrayList<>();
        for (String paragraph : text.split("\\n", -1)) {
            String remaining = paragraph.trim();
            if (remaining.isEmpty()) continue;
            StringBuilder line = new StringBuilder();
            for (int offset = 0; offset < remaining.length(); ) {
                int codePoint = remaining.codePointAt(offset);
                String ch = new String(Character.toChars(codePoint));
                String candidate = line + ch;
                if (line.length() > 0 && widthOf(candidate, font, size) > maxWidth) {
                    lines.add(line.toString());
                    line.setLength(0);
                }
                line.append(ch);
                offset += Character.charCount(codePoint);
            }
            if (line.length() > 0) lines.add(line.toString());
        }
        return lines;
    }

    private static float widthOf(String text, PDType0Font font, float size) throws IOException {
        try {
            return font.getStringWidth(text) / 1000f * size;
        } catch (IllegalArgumentException error) {
            return text.length() * size * 0.6f;
        }
    }

    private static void drawLine(PDPageContentStream stream, float x1, float y, float x2) throws IOException {
        stream.setStrokingColor(LINE);
        stream.setLineWidth(0.6f);
        stream.moveTo(x1, y);
        stream.lineTo(x2, y);
        stream.stroke();
    }

    private static LoadedFont loadFont(PDDocument document) throws IOException {
        File simhei = new File("C:/Windows/Fonts/simhei.ttf");
        if (simhei.isFile()) {
            try (InputStream stream = new FileInputStream(simhei)) {
                return new LoadedFont(PDType0Font.load(document, stream, true), null);
            }
        }
        File msyh = new File("C:/Windows/Fonts/msyh.ttc");
        if (msyh.isFile()) {
            TrueTypeCollection collection = new TrueTypeCollection(msyh);
            TrueTypeFont[] chosen = new TrueTypeFont[1];
            collection.processAllFonts(font -> {
                if (chosen[0] == null) chosen[0] = font;
            });
            if (chosen[0] != null) {
                return new LoadedFont(PDType0Font.load(document, chosen[0], true), collection);
            }
            collection.close();
        }
        File noto = new File("/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc");
        if (noto.isFile()) {
            TrueTypeCollection collection = new TrueTypeCollection(noto);
            TrueTypeFont[] chosen = new TrueTypeFont[1];
            collection.processAllFonts(font -> {
                if (chosen[0] == null) chosen[0] = font;
            });
            if (chosen[0] != null) {
                return new LoadedFont(PDType0Font.load(document, chosen[0], true), collection);
            }
            collection.close();
        }
        throw new IllegalStateException("未找到可用的中文字体，无法导出 PDF。请安装微软雅黑 / 黑体后重试。");
    }

    private record LoadedFont(PDType0Font font, TrueTypeCollection collection) {}

    private record PdfResult(byte[] bytes, boolean overflow) {}

    private static void configurePage(XWPFDocument document) {
        CTSectPr sectPr = document.getDocument().getBody().isSetSectPr()
                ? document.getDocument().getBody().getSectPr()
                : document.getDocument().getBody().addNewSectPr();
        CTPageSz page = sectPr.isSetPgSz() ? sectPr.getPgSz() : sectPr.addNewPgSz();
        page.setW(BigInteger.valueOf(DOCX_MAX_WIDTH));
        page.setH(BigInteger.valueOf(DOCX_MAX_HEIGHT));
        CTPageMar margin = sectPr.isSetPgMar() ? sectPr.getPgMar() : sectPr.addNewPgMar();
        margin.setTop(BigInteger.valueOf(680));
        margin.setBottom(BigInteger.valueOf(680));
        margin.setLeft(BigInteger.valueOf(760));
        margin.setRight(BigInteger.valueOf(760));
        margin.setHeader(BigInteger.valueOf(0));
        margin.setFooter(BigInteger.valueOf(0));
        margin.setGutter(BigInteger.valueOf(0));
    }

    private static void addName(XWPFDocument document, TailoredResume resume) {
        String name = safe(resume.name());
        XWPFParagraph paragraph = paragraph(document);
        run(paragraph, name.isEmpty() ? "个人简历" : name, 18, true, "111827");
    }

    private static void addSection(XWPFDocument document, String title) {
        XWPFParagraph paragraph = paragraph(document);
        paragraph.setSpacingBefore(120);
        run(paragraph, title, 10, true, "111827");
        bottomBorder(paragraph);
    }

    private static void addBody(XWPFDocument document, String text) {
        String value = safe(text);
        if (value.isEmpty()) return;
        XWPFParagraph paragraph = paragraph(document);
        run(paragraph, value, 9, false, "374151");
    }

    private static void addBullets(XWPFDocument document, List<String> items) {
        for (String item : safeList(items)) {
            XWPFParagraph paragraph = paragraph(document);
            paragraph.setIndentFromLeft(200);
            run(paragraph, "• " + item, 8.8f, false, "4B5563");
        }
    }

    private static void addDivider(XWPFDocument document) {
        XWPFParagraph paragraph = paragraph(document);
        bottomBorder(paragraph);
    }

    private static XWPFParagraph paragraph(XWPFDocument document) {
        XWPFParagraph paragraph = document.createParagraph();
        paragraph.setSpacingBefore(0);
        paragraph.setSpacingAfter(0);
        paragraph.setSpacingBetween(1.05);
        return paragraph;
    }

    private static XWPFRun run(XWPFParagraph paragraph, String text, float size, boolean bold, String color) {
        XWPFRun run = paragraph.createRun();
        run.setText(sanitize(text));
        run.setBold(bold);
        run.setFontSize(size);
        run.setColor(color);
        run.setFontFamily("微软雅黑");
        run.setFontFamily("微软雅黑", XWPFRun.FontCharRange.eastAsia);
        run.setFontFamily("微软雅黑", XWPFRun.FontCharRange.hAnsi);
        return run;
    }

    private static void bottomBorder(XWPFParagraph paragraph) {
        CTP ctp = paragraph.getCTP();
        CTPPr properties = ctp.isSetPPr() ? ctp.getPPr() : ctp.addNewPPr();
        CTPBdr borders = properties.isSetPBdr() ? properties.getPBdr() : properties.addNewPBdr();
        CTBorder bottom = borders.isSetBottom() ? borders.getBottom() : borders.addNewBottom();
        bottom.setVal(STBorder.SINGLE);
        bottom.setSz(BigInteger.valueOf(4));
        bottom.setSpace(BigInteger.valueOf(1));
        bottom.setColor("D1D5DB");
    }

    private static String joinNonBlank(String separator, String... values) {
        List<String> parts = new ArrayList<>();
        for (String value : values) {
            String safeValue = safe(value);
            if (!safeValue.isEmpty()) parts.add(safeValue);
        }
        return String.join(separator, parts);
    }

    private static String safe(String value) {
        return value == null ? "" : sanitize(value).trim();
    }

    private static String sanitize(String value) {
        if (value == null) return "";
        return value.replace('\r', ' ').replace('\t', ' ').replace("\u00a0", " ").trim();
    }

    private static <T> List<T> safeList(List<T> values) {
        return values == null ? List.of() : values;
    }
}
