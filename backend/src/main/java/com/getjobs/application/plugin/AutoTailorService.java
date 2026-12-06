package com.getjobs.application.plugin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.getjobs.application.service.ConfigService;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * HR 要简历时自动生成适配简历（Boss 优先）。
 *
 * <p>链路：Boss 聊天列表扫描 → 识别"发一份简历"类请求 → 按公司找最近一条已投递岗位的 JD
 * → 用已保存的简历文本调用 {@link ResumeTailorService} → 渲染 DOCX/PDF → 写入结果表。
 *
 * <p>只生成、不自动发送；用户会在简历页看到结果并自己决定是否发给 HR。
 * 所有生成动作都受每日上限保护，避免关键词误判导致模型调用失控。
 */
@Service
public class AutoTailorService {

    private static final Logger log = LoggerFactory.getLogger(AutoTailorService.class);

    public static final String ENABLED_KEY = "AUTO_TAILOR_ON_RESUME_REQUEST";
    public static final String DAILY_LIMIT_KEY = "AUTO_TAILOR_DAILY_LIMIT";
    private static final int DEFAULT_DAILY_LIMIT = 5;
    private static final int MAX_DAILY_LIMIT = 20;
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final JdbcTemplate jdbc;
    private final ConfigService configService;
    private final ResumeProfileService profileService;
    private final ResumeTailorService tailorService;
    private final BossResumeRequestScanner scanner;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ResumeDocumentRenderer renderer = new ResumeDocumentRenderer();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "auto-tailor-scan");
        thread.setDaemon(true);
        return thread;
    });

    private volatile String lastScanAt;
    private volatile String lastScanMessage = "尚未扫描";
    private volatile int lastScanDetected = 0;
    private volatile int lastScanGenerated = 0;

    public AutoTailorService(JdbcTemplate jdbc,
                             ConfigService configService,
                             ResumeProfileService profileService,
                             ResumeTailorService tailorService,
                             BossResumeRequestScanner scanner) {
        this.jdbc = jdbc;
        this.configService = configService;
        this.profileService = profileService;
        this.tailorService = tailorService;
        this.scanner = scanner;
    }

    @PostConstruct
    public void initTables() {
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS resume_tailor_result (
                  id INTEGER PRIMARY KEY AUTOINCREMENT,
                  platform TEXT NOT NULL,
                  company TEXT,
                  job_name TEXT,
                  job_url TEXT,
                  jd TEXT,
                  content_json TEXT,
                  docx BLOB,
                  pdf BLOB,
                  source TEXT,
                  status TEXT,
                  error TEXT,
                  request_message TEXT,
                  created_at TEXT,
                  updated_at TEXT
                )
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS resume_auto_request (
                  id INTEGER PRIMARY KEY AUTOINCREMENT,
                  platform TEXT,
                  company TEXT,
                  message TEXT,
                  request_date TEXT,
                  created_at TEXT,
                  UNIQUE(platform, company, message, request_date)
                )
                """);
        if (configService.getConfigValue(DAILY_LIMIT_KEY) == null) {
            configService.updateConfig(DAILY_LIMIT_KEY, String.valueOf(DEFAULT_DAILY_LIMIT));
        }
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }

    public boolean isEnabled() {
        return "1".equals(configService.getConfigValue(ENABLED_KEY));
    }

    public void setEnabled(boolean enabled) {
        configService.updateConfig(ENABLED_KEY, enabled ? "1" : "0");
    }

    public int dailyLimit() {
        String raw = configService.getConfigValue(DAILY_LIMIT_KEY);
        try {
            int value = Integer.parseInt(raw == null ? "" : raw.trim());
            return Math.max(1, Math.min(MAX_DAILY_LIMIT, value));
        } catch (NumberFormatException ignored) {
            return DEFAULT_DAILY_LIMIT;
        }
    }

    public Map<String, Object> state() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("enabled", isEnabled());
        body.put("hasProfile", profileService.hasProfile());
        profileService.meta().ifPresent(meta -> {
            body.put("profileFilename", meta.filename());
            body.put("profileChars", meta.chars());
            body.put("profileUpdatedAt", meta.updatedAt());
        });
        body.put("dailyLimit", dailyLimit());
        body.put("todayGenerated", countToday());
        body.put("lastScanAt", lastScanAt);
        body.put("lastScanMessage", lastScanMessage);
        body.put("lastScanDetected", lastScanDetected);
        body.put("lastScanGenerated", lastScanGenerated);
        body.put("scanning", running.get());
        body.put("browserReady", scanner.isBrowserReady());
        body.put("results", listResults());
        return body;
    }

    /** 异步触发一轮扫描；返回是否成功提交。 */
    public ScanStart requestScan(boolean launchBrowser) {
        if (!isEnabled()) {
            return new ScanStart(false, "自动生成未开启");
        }
        if (running.get()) {
            return new ScanStart(false, "已有一轮扫描在运行");
        }
        executor.submit(() -> runScan(launchBrowser));
        return new ScanStart(true, "已开始扫描 Boss 聊天");
    }

    private void runScan(boolean launchBrowser) {
        if (!running.compareAndSet(false, true)) return;
        try {
            ResumeProfileService.Profile profile = profileService.load().orElse(null);
            if (profile == null) {
                lastScanMessage = "还没有保存用于自动生成的简历，请先在简历页开启并导入简历";
                return;
            }
            if (countToday() >= dailyLimit()) {
                lastScanMessage = "今日自动生成已达上限（" + dailyLimit() + " 份）";
                return;
            }

            if (launchBrowser) {
                scanner.ensureBrowserReady();
            }
            if (!scanner.isBrowserReady()) {
                lastScanMessage = "Boss 浏览器未启动，定时扫描已跳过；可点「立即扫描」拉起浏览器";
                return;
            }

            lastScanAt = now();
            lastScanMessage = "正在扫描 Boss 聊天…";
            List<BossResumeRequestScanner.DetectedRequest> requests = scanner.scan(30);
            lastScanDetected = requests.size();
            if (requests.isEmpty()) {
                lastScanGenerated = 0;
                lastScanMessage = "未发现要简历的请求";
                return;
            }

            int generated = 0;
            int failed = 0;
            for (BossResumeRequestScanner.DetectedRequest request : requests) {
                if (request.company().isBlank()) continue;
                if (countToday() >= dailyLimit()) {
                    lastScanMessage = "今日自动生成已达上限（" + dailyLimit() + " 份），剩余请求未处理";
                    break;
                }
                if (!markSeen(request)) {
                    continue;
                }
                JobContext job = findJobContext(request.company());
                if (job == null) {
                    saveFailure(request, "未找到对应的已投递岗位（公司名：" + request.company() + "）");
                    failed++;
                    continue;
                }
                try {
                    String jd = buildJd(job);
                    TailoredResume tailored = tailorService.tailor(
                            profile.content(), jd, job.jobName(), request.company());
                    byte[] docx = renderer.docx(tailored);
                    byte[] pdf = renderer.pdf(tailored);
                    saveSuccess(request, job, jd, tailored, docx, pdf);
                    generated++;
                } catch (Exception error) {
                    log.warn("自动生成定制简历失败 | 公司：{} | {}", request.company(), error.getMessage());
                    saveFailure(request, error.getMessage());
                    failed++;
                }
            }
            lastScanGenerated = generated;
            lastScanMessage = "扫描完成：发现 " + requests.size() + " 个请求，生成 " + generated + " 份"
                    + (failed > 0 ? "，失败 " + failed + " 份" : "");
        } catch (Exception error) {
            lastScanMessage = "扫描失败：" + error.getMessage();
            log.warn("自动扫描简历请求失败: {}", error.getMessage());
        } finally {
            running.set(false);
        }
    }

    /** 定时扫描：只在已开启且浏览器已启动时执行，不会主动拉起浏览器。 */
    @Scheduled(fixedDelay = 300_000, initialDelay = 120_000)
    public void scheduledScan() {
        try {
            if (!isEnabled() || !scanner.isBrowserReady()) return;
            requestScan(false);
        } catch (RuntimeException error) {
            log.debug("定时扫描检查异常: {}", error.getMessage());
        }
    }

    /**
     * 手动重试一条失败结果。
     *
     * @return 重试后的状态说明
     */
    public RetryResult retry(long id) {
        List<RetryRow> rows = jdbc.query(
                "SELECT company, job_name, request_message, status FROM resume_tailor_result WHERE id = ?",
                (rs, rowNum) -> new RetryRow(
                        rs.getString("company"),
                        rs.getString("job_name"),
                        rs.getString("request_message"),
                        rs.getString("status")),
                id);
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("结果不存在: " + id);
        }
        RetryRow row = rows.get(0);
        ResumeProfileService.Profile profile = profileService.load()
                .orElseThrow(() -> new IllegalStateException("还没有保存用于自动生成的简历"));
        JobContext job = findJobContext(row.company());
        if (job == null) {
            String message = "未找到对应的已投递岗位（公司名：" + row.company() + "）";
            updateFailure(id, message);
            return new RetryResult(false, message);
        }
        try {
            String jd = buildJd(job);
            TailoredResume tailored = tailorService.tailor(
                    profile.content(), jd, job.jobName(), row.company());
            byte[] docx = renderer.docx(tailored);
            byte[] pdf = renderer.pdf(tailored);
            String json = objectMapper.writeValueAsString(tailored);
            jdbc.update("""
                    UPDATE resume_tailor_result
                    SET job_name = ?, job_url = ?, jd = ?, content_json = ?, docx = ?, pdf = ?,
                        status = 'success', error = NULL, updated_at = datetime('now', 'localtime')
                    WHERE id = ?
                    """, job.jobName(), job.jobUrl(), jd, json, docx, pdf, id);
            return new RetryResult(true, "已重新生成");
        } catch (Exception error) {
            updateFailure(id, error.getMessage());
            return new RetryResult(false, error.getMessage());
        }
    }

    public AutoFile file(long id, String format) {
        String column = "pdf".equalsIgnoreCase(format) ? "pdf" : "docx";
        List<AutoFile> rows = jdbc.query(
                "SELECT company, job_name, " + column + " AS bytes FROM resume_tailor_result WHERE id = ?",
                (rs, rowNum) -> new AutoFile(
                        rs.getBytes("bytes"),
                        fileBaseName(rs.getString("company"), rs.getString("job_name")) + "." + column),
                id);
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("结果不存在: " + id);
        }
        AutoFile file = rows.get(0);
        if (file.bytes() == null || file.bytes().length == 0) {
            throw new IllegalArgumentException("这条结果没有 " + column.toUpperCase() + " 文件");
        }
        return file;
    }

    private List<Map<String, Object>> listResults() {
        return jdbc.query("""
                SELECT id, company, job_name, status, error, created_at,
                       (docx IS NOT NULL) AS has_docx,
                       (pdf IS NOT NULL) AS has_pdf
                FROM resume_tailor_result
                ORDER BY id DESC
                LIMIT 20
                """, (rs, rowNum) -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", rs.getLong("id"));
            item.put("company", rs.getString("company"));
            item.put("jobName", rs.getString("job_name"));
            item.put("status", rs.getString("status"));
            item.put("error", rs.getString("error"));
            item.put("createdAt", rs.getString("created_at"));
            item.put("hasDocx", rs.getInt("has_docx") == 1);
            item.put("hasPdf", rs.getInt("has_pdf") == 1);
            return item;
        });
    }

    private JobContext findJobContext(String company) {
        String sql = """
                SELECT job_name, job_description, job_url, salary, location, experience, degree
                FROM boss_data
                WHERE delivery_status = '已投递' AND company_name = ?
                ORDER BY COALESCE(updated_at, created_at) DESC
                LIMIT 1
                """;
        List<JobContext> rows = jdbc.query(sql, (rs, rowNum) -> mapJob(rs), company);
        if (rows.isEmpty() && company != null && !company.isBlank()) {
            rows = jdbc.query(sql.replace("company_name = ?", "company_name LIKE ?"),
                    (rs, rowNum) -> mapJob(rs), "%" + company + "%");
        }
        return rows.stream().findFirst().orElse(null);
    }

    private static JobContext mapJob(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new JobContext(
                rs.getString("job_name"),
                rs.getString("job_description"),
                rs.getString("job_url"),
                rs.getString("salary"),
                rs.getString("location"),
                rs.getString("experience"),
                rs.getString("degree")
        );
    }

    private static String buildJd(JobContext job) {
        if (job.jobDescription() != null && job.jobDescription().trim().length() >= 20) {
            return job.jobDescription().trim();
        }
        List<String> lines = new ArrayList<>();
        lines.add("岗位名称：" + safe(job.jobName()));
        lines.add("薪资：" + safe(job.salary()));
        lines.add("地点：" + safe(job.location()));
        lines.add("经验：" + safe(job.experience()));
        lines.add("学历：" + safe(job.degree()));
        lines.add("（Boss 详情页 JD 未抓取，以上为已入库字段；请按岗位名称和技能要求判断匹配。）");
        return String.join("\n", lines);
    }

    private boolean markSeen(BossResumeRequestScanner.DetectedRequest request) {
        int inserted = jdbc.update("""
                INSERT OR IGNORE INTO resume_auto_request
                    (platform, company, message, request_date, created_at)
                VALUES ('boss', ?, ?, date('now', 'localtime'), datetime('now', 'localtime'))
                """, request.company(), request.message());
        return inserted > 0;
    }

    private void saveSuccess(BossResumeRequestScanner.DetectedRequest request,
                             JobContext job,
                             String jd,
                             TailoredResume tailored,
                             byte[] docx,
                             byte[] pdf) throws Exception {
        String json = objectMapper.writeValueAsString(tailored);
        jdbc.update("""
                INSERT INTO resume_tailor_result
                    (platform, company, job_name, job_url, jd, content_json, docx, pdf,
                     source, status, error, request_message, created_at, updated_at)
                VALUES ('boss', ?, ?, ?, ?, ?, ?, ?, 'auto', 'success', NULL, ?,
                        datetime('now', 'localtime'), datetime('now', 'localtime'))
                """, request.company(), job.jobName(), job.jobUrl(), jd, json, docx, pdf, request.message());
    }

    private void saveFailure(BossResumeRequestScanner.DetectedRequest request, String message) {
        jdbc.update("""
                INSERT INTO resume_tailor_result
                    (platform, company, job_name, job_url, jd, content_json, docx, pdf,
                     source, status, error, request_message, created_at, updated_at)
                VALUES ('boss', ?, NULL, NULL, NULL, NULL, NULL, NULL, 'auto', 'failed', ?, ?,
                        datetime('now', 'localtime'), datetime('now', 'localtime'))
                """, request.company(), message, request.message());
    }

    private void updateFailure(long id, String message) {
        jdbc.update("""
                UPDATE resume_tailor_result
                SET status = 'failed', error = ?, updated_at = datetime('now', 'localtime')
                WHERE id = ?
                """, message, id);
    }

    private int countToday() {
        try {
            Integer value = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM resume_tailor_result
                    WHERE source = 'auto' AND date(created_at) = date('now', 'localtime')
                    """, Integer.class);
            return value == null ? 0 : value;
        } catch (RuntimeException error) {
            return 0;
        }
    }

    private static String fileBaseName(String company, String jobName) {
        String base = "定制简历-" + safe(company) + (safe(jobName).isEmpty() ? "" : "-" + safe(jobName));
        return base.replaceAll("[\\\\/:*?\"<>|\\s]+", "_");
    }

    private static String safe(String value) {
        return value == null ? "" : value.trim();
    }

    private static String now() {
        return LocalDateTime.now().format(TIME_FORMAT);
    }

    public record ScanStart(boolean started, String message) {}

    public record RetryResult(boolean success, String message) {}

    public record AutoFile(byte[] bytes, String filename) {}

    private record JobContext(String jobName, String jobDescription, String jobUrl,
                              String salary, String location, String experience, String degree) {}

    private record RetryRow(String company, String jobName, String requestMessage, String status) {}
}
