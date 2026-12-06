package com.getjobs.application.plugin;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartFile;

import com.getjobs.application.service.BossResumeImageService;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 简历解析接口：上传文件 → 抽文本 → 让模型出草稿，并把纯文本与草稿存到本机数据库，
 * 下次打开简历页可以恢复，不需要重新上传。
 *
 * <p>返回的是草稿而不是直接写 AI 配置。写回由 {@code POST /api/ai/apply-draft} 负责，
 * 中间留一步给用户改——模型生成的自我介绍和招呼语，用户必须能过目。
 */
@RestController
@RequestMapping("/api/resume")
@CrossOrigin(origins = "*")
public class ResumeController {

    private static final Logger log = LoggerFactory.getLogger(ResumeController.class);

    private final ResumeTextExtractor extractor;
    private final ResumeDraftService draftService;
    private final ResumeEvaluateService evaluateService;
    private final ResumeImageRenderer imageRenderer;
    private final BossResumeImageService resumeImageService;
    private final ResumeTailorService tailorService;
    private final ResumeProfileService profileService;
    private final AutoTailorService autoTailorService;
    private final ResumeDocumentRenderer documentRenderer = new ResumeDocumentRenderer();
    private final ObjectMapper objectMapper = new ObjectMapper();

    public ResumeController(ResumeTextExtractor extractor,
                            ResumeDraftService draftService,
                            ResumeEvaluateService evaluateService,
                            ResumeImageRenderer imageRenderer,
                            BossResumeImageService resumeImageService,
                            ResumeTailorService tailorService,
                            ResumeProfileService profileService,
                            AutoTailorService autoTailorService) {
        this.extractor = extractor;
        this.draftService = draftService;
        this.evaluateService = evaluateService;
        this.imageRenderer = imageRenderer;
        this.resumeImageService = resumeImageService;
        this.tailorService = tailorService;
        this.profileService = profileService;
        this.autoTailorService = autoTailorService;
    }

    /** 上传并解析简历。 */
    @PostMapping(value = "/parse", consumes = "multipart/form-data")
    public ResponseEntity<Map<String, Object>> parse(
            @RequestParam(value = "file", required = false) MultipartFile file) {
        // required = false：缺参数时由这里给出可读提示，而不是让 Spring 抛参数异常变成 500
        if (file == null || file.isEmpty()) {
            return error(HttpStatus.BAD_REQUEST, "没有收到文件，请在表单的 file 字段上传简历。");
        }

        ResumeTextExtractor.ExtractResult extracted;
        try (InputStream stream = file.getInputStream()) {
            extracted = extractor.extract(file.getOriginalFilename(), file.getSize(), stream);
        } catch (ResumeTextExtractor.ScannedDocumentException error) {
            // 422：文件格式是对的，但内容没法处理——和"参数错误"要区分开
            return error(HttpStatus.UNPROCESSABLE_ENTITY, error.getMessage());
        } catch (ResumeTextExtractor.UnsupportedResumeException error) {
            return error(HttpStatus.BAD_REQUEST, error.getMessage());
        } catch (IOException error) {
            log.warn("读取上传文件失败: {}", error.getMessage());
            return error(HttpStatus.BAD_REQUEST, "读取文件失败：" + error.getMessage());
        }

        log.info("简历已抽取: format={}, pages={}, chars={}, truncated={}",
                extracted.format(), extracted.pages(), extracted.text().length(), extracted.truncated());

        ResumeDraftService.Draft draft = draftService.generate(extracted.text());

        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("format", extracted.format());
        meta.put("pages", extracted.pages());
        meta.put("chars", extracted.text().length());
        meta.put("truncated", extracted.truncated());

        Map<String, Object> draftBody = new LinkedHashMap<>();
        draftBody.put("introduce", draft.introduce());
        draftBody.put("prompt", draft.prompt());
        draftBody.put("sayHi", draft.sayHi());
        draftBody.put("keywords", draft.keywords());
        draftBody.put("cities", draft.cities());
        draftBody.put("notes", draft.notes());

        // 解析成功即保存纯文本和草稿：下次打开简历页可恢复，评估 / 定制 / 长图
        // 也能直接用这份文本，不需要用户重新上传。保存失败不影响本次解析结果。
        saveProfile(file.getOriginalFilename(), extracted.text(), draftBody, meta);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("draft", draftBody);
        body.put("meta", meta);
        return ResponseEntity.ok(body);
    }

    private void saveProfile(String filename, String text,
                             Map<String, Object> draftBody, Map<String, Object> meta) {
        Map<String, Object> stored = new LinkedHashMap<>();
        stored.put("draft", draftBody);
        stored.put("meta", meta);
        try {
            profileService.save(filename, text, objectMapper.writeValueAsString(stored));
        } catch (JsonProcessingException error) {
            log.warn("序列化简历解析草稿失败: {}", error.getMessage());
            saveProfileText(filename, text);
        } catch (DataAccessException error) {
            // 存不进去也不该让已经解析成功的草稿白费，下次导入会再尝试
            log.warn("保存简历失败: {}", error.getMessage());
        }
    }

    private void saveProfileText(String filename, String text) {
        try {
            profileService.save(filename, text);
        } catch (DataAccessException error) {
            log.warn("保存简历文本失败: {}", error.getMessage());
        }
    }

    /**
     * 已保存的简历：页面打开时用来恢复文件名、解析草稿和后续操作。
     *
     * <p>只返回文件名、字数、时间和解析草稿，不把简历正文吐给前端——正文只在
     * 后端给评估 / 定制 / 长图使用。
     */
    @GetMapping("/profile")
    public ResponseEntity<Map<String, Object>> profile() {
        Optional<ResumeProfileService.Profile> saved = profileService.load();
        Map<String, Object> body = new LinkedHashMap<>();
        if (saved.isEmpty()) {
            body.put("exists", false);
            return ResponseEntity.ok(body);
        }
        ResumeProfileService.Profile profile = saved.get();
        body.put("exists", true);
        body.put("filename", profile.filename());
        body.put("chars", profile.content().length());
        body.put("updatedAt", profile.updatedAt());
        profileService.draftJson().ifPresent(json -> {
            try {
                Map<String, Object> stored = objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {});
                if (stored.containsKey("draft")) body.put("draft", stored.get("draft"));
                if (stored.containsKey("meta")) body.put("meta", stored.get("meta"));
            } catch (JsonProcessingException error) {
                log.warn("读取简历解析草稿失败: {}", error.getMessage());
            }
        });
        return ResponseEntity.ok(body);
    }

    /**
     * 取简历文本：优先用本次上传的文件；没带文件时回退到本机保存的最近一份简历。
     *
     * <p>页面重开后前端手里没有原始 File，但后端存了提取后的纯文本，评估 / 定制 /
     * 长图都能直接继续，不需要用户再上传一次。
     */
    private ResumeTextExtractor.ExtractResult resolveResume(MultipartFile file) throws IOException {
        if (file != null && !file.isEmpty()) {
            try (InputStream stream = file.getInputStream()) {
                return extractor.extract(file.getOriginalFilename(), file.getSize(), stream);
            }
        }
        ResumeProfileService.Profile saved = profileService.load()
                .orElseThrow(() -> new ResumeTextExtractor.UnsupportedResumeException("没有收到文件，请先导入一份简历。"));
        return new ResumeTextExtractor.ExtractResult(saved.content(), false, "已保存简历", 0);
    }

    /**
     * 评估简历并打分。
     *
     * <p>和 /parse 分开：解析只出草稿、几乎必成功；评估要模型给结构化评分，
     * 可能因为模型不听话而失败，所以单独一个端点、单独的错误码（502），
     * 前端可以只把这张卡片标红，不影响已经解析出来的草稿。
     */
    @PostMapping("/evaluate")
    public ResponseEntity<Map<String, Object>> evaluate(
            @RequestParam(value = "file", required = false) MultipartFile file) {
        ResumeTextExtractor.ExtractResult extracted;
        try {
            extracted = resolveResume(file);
        } catch (ResumeTextExtractor.ScannedDocumentException error) {
            return error(HttpStatus.UNPROCESSABLE_ENTITY, error.getMessage());
        } catch (ResumeTextExtractor.UnsupportedResumeException error) {
            return error(HttpStatus.BAD_REQUEST, error.getMessage());
        } catch (IOException error) {
            log.warn("读取上传文件失败: {}", error.getMessage());
            return error(HttpStatus.BAD_REQUEST, "读取文件失败：" + error.getMessage());
        }

        try {
            Map<String, Object> evaluation = evaluateService.evaluate(extracted.text());

            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("format", extracted.format());
            meta.put("pages", extracted.pages());
            meta.put("chars", extracted.text().length());
            meta.put("truncated", extracted.truncated());

            Map<String, Object> body = new LinkedHashMap<>();
            body.put("evaluation", evaluation);
            body.put("meta", meta);
            return ResponseEntity.ok(body);
        } catch (IllegalStateException error) {
            // 502：上游模型的问题，不是用户文件的问题
            return error(HttpStatus.BAD_GATEWAY, error.getMessage());
        }
    }

    /**
     * 把简历排成一张长图，并直接写入 Boss 图片简历。
     *
     * <p>"一站式"就体现在这里：生成完立刻调用 {@link BossResumeImageService#saveBytes}，
     * 落盘位置和面板里手动上传的图片简历完全一致 —— 投递时 {@code sendImgResume} 打开就会发这张图，
     * 不需要用户再手动去投递配置页传一次。
     */
    @PostMapping("/image")
    public ResponseEntity<Map<String, Object>> image(
            @RequestParam(value = "file", required = false) MultipartFile file) {
        ResumeTextExtractor.ExtractResult extracted;
        try {
            extracted = resolveResume(file);
        } catch (ResumeTextExtractor.ScannedDocumentException error) {
            return error(HttpStatus.UNPROCESSABLE_ENTITY, error.getMessage());
        } catch (ResumeTextExtractor.UnsupportedResumeException error) {
            return error(HttpStatus.BAD_REQUEST, error.getMessage());
        } catch (IOException error) {
            log.warn("读取上传文件失败: {}", error.getMessage());
            return error(HttpStatus.BAD_REQUEST, "读取文件失败：" + error.getMessage());
        }

        try {
            ResumeImageRenderer.Rendered rendered = imageRenderer.render(extracted.text());
            BossResumeImageService.ResumeImageInfo info = resumeImageService.saveBytes(rendered.bytes(), "resume-render");

            Map<String, Object> image = new LinkedHashMap<>();
            image.put("width", rendered.width());
            image.put("height", rendered.height());
            image.put("format", rendered.format());
            image.put("fontSize", rendered.fontSize());
            image.put("size", info.size());
            image.put("contentType", info.contentType());
            image.put("previewUrl", BossResumeImageService.PREVIEW_URL);
            image.put("truncated", rendered.truncated());
            image.put("updatedAt", info.updatedAt());

            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("format", extracted.format());
            meta.put("pages", extracted.pages());
            meta.put("chars", extracted.text().length());
            meta.put("truncated", extracted.truncated());

            Map<String, Object> body = new LinkedHashMap<>();
            body.put("image", image);
            body.put("meta", meta);
            body.put("savedToBoss", true);
            return ResponseEntity.ok(body);
        } catch (IllegalArgumentException error) {
            return error(HttpStatus.BAD_REQUEST, error.getMessage());
        } catch (IllegalStateException error) {
            return error(HttpStatus.INTERNAL_SERVER_ERROR, error.getMessage());
        } catch (IOException error) {
            log.warn("保存简历长图失败: {}", error.getMessage());
            return error(HttpStatus.INTERNAL_SERVER_ERROR, "保存图片失败：" + error.getMessage());
        }
    }

    /** 自动生成状态 + 最近结果。 */
    @GetMapping("/auto")
    public ResponseEntity<Map<String, Object>> autoState() {
        return ResponseEntity.ok(autoTailorService.state());
    }

    /**
     * 开启/关闭「HR 要简历时自动生成」。
     *
     * <p>开启时如果带了 file，会同时把这份简历提取后的纯文本保存到本机数据库；
     * 不带 file 则要求之前已经保存过。关闭只改开关，不删除已保存的简历文本。
     */
    @PostMapping(value = "/auto", consumes = "multipart/form-data")
    public ResponseEntity<Map<String, Object>> autoToggle(
            @RequestParam(value = "file", required = false) MultipartFile file,
            @RequestParam(value = "enabled", required = false) String enabled) {
        if (enabled == null) {
            return error(HttpStatus.BAD_REQUEST, "缺少 enabled 参数。");
        }
        boolean on = "true".equalsIgnoreCase(enabled) || "1".equals(enabled);
        if (on) {
            if (file != null && !file.isEmpty()) {
                ResumeTextExtractor.ExtractResult extracted;
                try (InputStream stream = file.getInputStream()) {
                    extracted = extractor.extract(file.getOriginalFilename(), file.getSize(), stream);
                } catch (ResumeTextExtractor.ScannedDocumentException error) {
                    return error(HttpStatus.UNPROCESSABLE_ENTITY, error.getMessage());
                } catch (ResumeTextExtractor.UnsupportedResumeException error) {
                    return error(HttpStatus.BAD_REQUEST, error.getMessage());
                } catch (IOException error) {
                    return error(HttpStatus.BAD_REQUEST, "读取文件失败：" + error.getMessage());
                }
                if (extracted.text() == null || extracted.text().isBlank()) {
                    return error(HttpStatus.BAD_REQUEST, "简历没有可提取的文字，无法用于自动生成。");
                }
                profileService.save(file.getOriginalFilename(), extracted.text());
            }
            if (!profileService.hasProfile()) {
                return error(HttpStatus.BAD_REQUEST, "开启自动生成前请先导入一份简历。");
            }
            autoTailorService.setEnabled(true);
        } else {
            autoTailorService.setEnabled(false);
        }
        return ResponseEntity.ok(autoTailorService.state());
    }

    /** 清除已保存的简历文本，并顺带关闭自动生成。 */
    @DeleteMapping("/auto/profile")
    public ResponseEntity<Map<String, Object>> clearAutoProfile() {
        profileService.clear();
        autoTailorService.setEnabled(false);
        return ResponseEntity.ok(autoTailorService.state());
    }

    /** 手动触发一轮 Boss 聊天扫描；会拉起浏览器（如果还没启动）。 */
    @PostMapping("/auto/scan")
    public ResponseEntity<Map<String, Object>> scanAuto() {
        AutoTailorService.ScanStart start = autoTailorService.requestScan(true);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("started", start.started());
        body.put("message", start.message());
        body.put("state", autoTailorService.state());
        return start.started() ? ResponseEntity.ok(body) : ResponseEntity.badRequest().body(body);
    }

    /** 手动重试一条失败结果。 */
    @PostMapping("/auto/{id}/retry")
    public ResponseEntity<Map<String, Object>> retryAuto(@PathVariable long id) {
        try {
            AutoTailorService.RetryResult result = autoTailorService.retry(id);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("success", result.success());
            body.put("message", result.message());
            body.put("state", autoTailorService.state());
            return result.success() ? ResponseEntity.ok(body) : ResponseEntity.badRequest().body(body);
        } catch (IllegalArgumentException error) {
            return error(HttpStatus.NOT_FOUND, error.getMessage());
        } catch (IllegalStateException error) {
            return error(HttpStatus.BAD_REQUEST, error.getMessage());
        }
    }

    @GetMapping("/auto/{id}/docx")
    public ResponseEntity<byte[]> autoDocx(@PathVariable long id) {
        return autoFile(id, "docx");
    }

    @GetMapping("/auto/{id}/pdf")
    public ResponseEntity<byte[]> autoPdf(@PathVariable long id) {
        return autoFile(id, "pdf");
    }

    private ResponseEntity<byte[]> autoFile(long id, String format) {
        try {
            AutoTailorService.AutoFile file = autoTailorService.file(id, format);
            String contentType = "pdf".equals(format)
                    ? "application/pdf"
                    : "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.parseMediaType(contentType));
            headers.setContentDisposition(ContentDisposition.attachment()
                    .filename(file.filename(), StandardCharsets.UTF_8)
                    .build());
            headers.setContentLength(file.bytes().length);
            return new ResponseEntity<>(file.bytes(), headers, HttpStatus.OK);
        } catch (IllegalArgumentException error) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .contentType(MediaType.TEXT_PLAIN)
                    .body(error.getMessage().getBytes(StandardCharsets.UTF_8));
        }
    }

    /**
     * 按目标 JD 定制简历：上传原始简历（或使用已保存简历）+ JD，返回结构化的一页纸内容。
     *
     * <p>只返回内容，不落盘；导出由下面两个端点按前端传回的结构化 JSON 生成，
     * 这样用户可以在预览里确认后再下载，也不会在服务端留下简历副本。
     */
    @PostMapping(value = "/tailor", consumes = "multipart/form-data")
    public ResponseEntity<Map<String, Object>> tailor(
            @RequestParam(value = "file", required = false) MultipartFile file,
            @RequestParam(value = "jd", required = false) String jd,
            @RequestParam(value = "jobTitle", required = false) String jobTitle,
            @RequestParam(value = "company", required = false) String company) {
        if (jd == null || jd.trim().length() < 10) {
            return error(HttpStatus.BAD_REQUEST, "JD 太短，请粘贴完整的岗位描述（至少 10 个字）。");
        }

        ResumeTextExtractor.ExtractResult extracted;
        try {
            extracted = resolveResume(file);
        } catch (ResumeTextExtractor.ScannedDocumentException error) {
            return error(HttpStatus.UNPROCESSABLE_ENTITY, error.getMessage());
        } catch (ResumeTextExtractor.UnsupportedResumeException error) {
            return error(HttpStatus.BAD_REQUEST, error.getMessage());
        } catch (IOException error) {
            log.warn("读取上传文件失败: {}", error.getMessage());
            return error(HttpStatus.BAD_REQUEST, "读取文件失败：" + error.getMessage());
        }

        try {
            TailoredResume tailored = tailorService.tailor(extracted.text(), jd, jobTitle, company);

            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("format", extracted.format());
            meta.put("pages", extracted.pages());
            meta.put("chars", extracted.text().length());
            meta.put("truncated", extracted.truncated());

            Map<String, Object> body = new LinkedHashMap<>();
            body.put("resume", tailored);
            body.put("meta", meta);
            body.put("generatedAt", java.time.LocalDateTime.now()
                    .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")));
            return ResponseEntity.ok(body);
        } catch (IllegalArgumentException error) {
            return error(HttpStatus.BAD_REQUEST, error.getMessage());
        } catch (IllegalStateException error) {
            return error(HttpStatus.BAD_GATEWAY, error.getMessage());
        }
    }

    /** 导出定制简历 DOCX。 */
    @PostMapping("/tailor/docx")
    public ResponseEntity<byte[]> tailorDocx(@RequestBody TailorExportRequest request) {
        return export(request, "docx");
    }

    /** 导出定制简历 PDF。 */
    @PostMapping("/tailor/pdf")
    public ResponseEntity<byte[]> tailorPdf(@RequestBody TailorExportRequest request) {
        return export(request, "pdf");
    }

    private ResponseEntity<byte[]> export(TailorExportRequest request, String format) {
        if (request == null || request.resume() == null) {
            return ResponseEntity.badRequest()
                    .contentType(MediaType.TEXT_PLAIN)
                    .body("缺少简历内容。".getBytes(StandardCharsets.UTF_8));
        }
        try {
            byte[] bytes = "pdf".equals(format)
                    ? documentRenderer.pdf(request.resume())
                    : documentRenderer.docx(request.resume());
            String contentType = "pdf".equals(format)
                    ? "application/pdf"
                    : "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.parseMediaType(contentType));
            headers.setContentDisposition(ContentDisposition.attachment()
                    .filename(fileName(request, format), StandardCharsets.UTF_8)
                    .build());
            headers.setContentLength(bytes.length);
            return new ResponseEntity<>(bytes, headers, HttpStatus.OK);
        } catch (IllegalArgumentException error) {
            return ResponseEntity.badRequest()
                    .contentType(MediaType.TEXT_PLAIN)
                    .body(error.getMessage().getBytes(StandardCharsets.UTF_8));
        } catch (IOException | IllegalStateException error) {
            log.warn("导出定制简历失败: {}", error.getMessage());
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .contentType(MediaType.TEXT_PLAIN)
                    .body(("导出失败：" + error.getMessage()).getBytes(StandardCharsets.UTF_8));
        }
    }

    private static String fileName(TailorExportRequest request, String format) {
        StringBuilder base = new StringBuilder("定制简历");
        if (request.company() != null && !request.company().isBlank()) {
            base.append('-').append(request.company().trim());
        }
        if (request.jobTitle() != null && !request.jobTitle().isBlank()) {
            base.append('-').append(request.jobTitle().trim());
        }
        return base.toString().replaceAll("[\\\\/:*?\"<>|\\s]+", "_") + "." + format;
    }

    /** 前端把 AI 返回的结构化简历原样传回来导出。 */
    public record TailorExportRequest(TailoredResume resume, String jobTitle, String company) {}

    /** 超过 multipart 上限时给一条明确提示；默认实现会返回 500，前端只能看到"解析失败"。 */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Map<String, Object>> handleTooLarge(MaxUploadSizeExceededException error) {
        return error(HttpStatus.PAYLOAD_TOO_LARGE, "文件超过 10 MB，请压缩后再导入。");
    }

    private static ResponseEntity<Map<String, Object>> error(HttpStatus status, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("message", message == null ? "未知错误" : message);
        return ResponseEntity.status(status).body(body);
    }
}
