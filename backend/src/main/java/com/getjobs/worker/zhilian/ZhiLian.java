package com.getjobs.worker.zhilian;

import com.getjobs.application.entity.ZhilianJobDataEntity;
import com.getjobs.application.service.AiJobMatchService;
import com.getjobs.application.service.ZhilianService;
import com.getjobs.worker.utils.Job;
import com.getjobs.worker.utils.JobUtils;
import com.getjobs.worker.utils.PlaywrightUtil;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * @author mattan
 * 智联招聘自动投递 - Playwright版本
 */
@Slf4j
@Component
@Scope("prototype")
@RequiredArgsConstructor
public class ZhiLian {

    @Setter
    private Page page;

    @Setter
    private ZhilianConfig config;

    @Setter
    private ProgressCallback progressCallback;

    @Setter
    private Supplier<Boolean> shouldStopCallback;

    private final List<Job> resultList = new ArrayList<>();
    private boolean isLimit = false;
    private int maxPage = 500;

    private static final String HOME_URL = "https://www.zhaopin.com/sou/";

    private final ZhilianService zhilianService;
    private final AiJobMatchService aiJobMatchService;

    /** 匹配分缓存有效期：同一岗位 7 天内不重复调用模型。 */
    private static final int MATCH_CACHE_DAYS = 7;

    private static class PageJob {
        int index;
        String jobId;
        String jobTitle;
        String companyName;
        String jobLink;
        String salary;
        String location;
        String experience;
        String degree;

        PageJob(int index, String jobId, String jobTitle, String companyName, String jobLink,
                String salary, String location, String experience, String degree) {
            this.index = index;
            this.jobId = jobId;
            this.jobTitle = jobTitle;
            this.companyName = companyName;
            this.jobLink = jobLink;
            this.salary = salary;
            this.location = location;
            this.experience = experience;
            this.degree = degree;
        }
    }

    /**
     * 进度回调接口
     */
    @FunctionalInterface
    public interface ProgressCallback {
        void accept(String message, Integer current, Integer total);
    }

    /**
     * 准备工作：加载配置、初始化数据
     */
    public void prepare() {
        log.info("智联招聘准备工作开始...");
        resultList.clear();
        isLimit = false;
        log.info("智联招聘准备工作完成");
    }

    /**
     * 执行投递任务
     * @return 投递数量
     */
    public int execute() {
        log.info("智联招聘投递任务开始...");
        long startTime = System.currentTimeMillis();

        try {
            // 遍历所有关键词进行投递
            for (String keyword : config.getKeywords()) {
                if (shouldStop() || isLimit) {
                    sendProgress("用户取消投递或已达上限", null, null);
                    break;
                }

                String baseUrl = buildBaseUrl(1);
                deliverByKeyword(keyword, baseUrl);
            }

            long duration = System.currentTimeMillis() - startTime;
            String message = String.format("智联招聘投递完成，共投递%d个岗位，用时%s",
                resultList.size(), formatDuration(duration));
            log.info(message);
            sendProgress(message, null, null);

            if (!resultList.isEmpty()) {
                log.info("新投递公司如下:");
                resultList.forEach(job -> log.info(job.toString()));
            } else {
                log.info("未投递新的岗位...");
            }

        } catch (Exception e) {
            log.error("智联招聘投递过程出现异常", e);
            sendProgress("投递出现异常: " + e.getMessage(), null, null);
        }

        return resultList.size();
    }

    /**
     * 按关键词投递
     */
    private void deliverByKeyword(String keyword, String baseUrl) {
        if (isLimit) return;
        try {
            log.info("开始投递关键词: {}", keyword);
            sendProgress("正在搜索关键词: " + keyword, null, null);

            page.navigate(baseUrl);
            PlaywrightUtil.sleep(2);
            log.info("搜索页已打开：{} | {}", page.url(), page.title());

            // 新版智联：input.query-sug__input + button.query-sug__button
            Locator keywordInput = page.locator("input.query-sug__input").first();
            if (keywordInput.count() == 0) {
                log.warn("未找到新版搜索输入框，当前URL：{}", page.url());
                sendProgress("未找到搜索输入框，可能页面结构变化", null, null);
                return;
            }
            keywordInput.click();
            keywordInput.fill("");
            keywordInput.fill(keyword);
            Locator searchButton = page.locator("button.query-sug__button").first();
            if (searchButton.count() > 0 && searchButton.isVisible()) {
                searchButton.click();
            } else {
                keywordInput.press("Enter");
            }
            PlaywrightUtil.sleep(2);

            try {
                page.waitForSelector("div.job-card",
                        new Page.WaitForSelectorOptions().setTimeout(12_000));
            } catch (Exception error) {
                String body = "";
                try { body = page.locator("body").innerText(); } catch (Exception ignored) { }
                if (body.contains("暂无") || body.contains("未找到") || body.contains("没有找到")) {
                    sendProgress("该关键词暂无职位，跳过：" + keyword, null, null);
                } else {
                    sendProgress("未找到岗位卡片，可能页面结构变化：" + keyword, null, null);
                }
                log.warn("关键词【{}】未加载到岗位卡片，当前URL：{}", keyword, page.url());
                return;
            }

            int count = page.locator("div.job-card").count();
            log.info("关键词【{}】搜索到 {} 个岗位卡片，URL：{}", keyword, count, page.url());
            sendProgress("搜索到 " + count + " 个岗位，开始投递", null, null);
            deliverNewPage(keyword);
            log.info("关键词【{}】投递完成", keyword);
        } catch (Exception e) {
            log.error("投递关键词【{}】时出现异常", keyword, e);
        }
    }

    /**
     * 新版智联是「左侧岗位列表 + 右侧详情」的分栏页：
     * 逐个点击 div.job-card，右侧出现「立即投递」按钮，再点击投递。
     */
    private void deliverNewPage(String keyword) {
        final int cap = 40;
        int processed = 0;
        java.util.Set<String> seen = new java.util.HashSet<>();

        for (int round = 0; round < 6 && processed < cap; round++) {
            int count = page.locator("div.job-card").count();
            if (count == 0) break;

            for (int i = 0; i < count && processed < cap; i++) {
                if (shouldStop() || isLimit) return;

                Locator card = page.locator("div.job-card").nth(i);
                String title = firstNonBlank(
                        safeGetText(card, ".job-card__title-main"),
                        safeGetText(card, ".job-card__title-clamp"));
                String company = firstNonBlank(
                        safeGetText(card, ".job-card__company"),
                        safeGetText(card, ".job-card__company-name"));
                if (title.isBlank()) continue;

                String key = title.trim() + "|" + company.trim();
                if (!seen.add(key)) continue;

                try {
                    card.click();
                } catch (Exception error) {
                    try {
                        card.locator(".job-card__title-main, .job-card__title-clamp").first().click();
                    } catch (Exception ignored) {
                        continue;
                    }
                }
                PlaywrightUtil.sleep(1);
                try {
                    page.waitForSelector("button.job-detail-summary__apply",
                            new Page.WaitForSelectorOptions().setTimeout(6_000));
                } catch (Exception ignored) { }

                String jobLink = null;
                try {
                    jobLink = page.locator("a[href*='/jobdetail/']").first().getAttribute("href");
                } catch (Exception ignored) { }
                jobLink = normalizeUrl(jobLink);
                String jobId = extractJobIdFromLink(jobLink);
                if (jobId == null || jobId.isBlank()) {
                    jobId = "zhaopin-" + Integer.toHexString(key.hashCode());
                }

                String salary = safeGetText(card, ".job-card__salary");
                String companyRow = safeGetText(card, ".job-card__company-row");
                String location = companyRow.replace(company, "").trim();
                PageJob job = new PageJob(i, jobId, title, company, jobLink, salary, location, "", "");

                ZhilianJobDataEntity existing = null;
                try { existing = zhilianService.getByJobId(jobId); } catch (Exception ignored) { }
                if (existing == null) {
                    try {
                        ZhilianJobDataEntity entity = new ZhilianJobDataEntity();
                        entity.setJobId(jobId);
                        entity.setJobTitle(title);
                        entity.setJobLink(jobLink);
                        entity.setSalary(salary);
                        entity.setLocation(location);
                        entity.setExperience("");
                        entity.setDegree("");
                        entity.setCompanyName(company);
                        entity.setDeliveryStatus("未投递");
                        zhilianService.insertJob(entity);
                    } catch (Exception error) {
                        log.warn("保存岗位数据失败: {}", error.getMessage());
                    }
                } else if ("已投递".equals(existing.getDeliveryStatus())) {
                    log.info("已投递，跳过：{} | {}", title, company);
                    continue;
                }

                if (aiJobMatchService.enabled()) {
                    AiJobMatchService.MatchResult match = evaluateMatch(job);
                    if (match != null) {
                        int minScore = aiJobMatchService.minScore();
                        if (match.shouldSkip(minScore)) {
                            String reason = "AI匹配分 " + match.score() + "（阈值 " + minScore + "）"
                                    + (match.reason().isEmpty() ? "" : "：" + match.reason());
                            try { zhilianService.markFilteredByJobId(jobId, reason); } catch (Exception ignored) { }
                            log.info("AI 匹配不足，跳过：{} | {}", title, reason);
                            sendProgress("AI 匹配不足，跳过：" + title, processed, cap);
                            continue;
                        }
                    }
                }

                Locator apply = page.locator("button.job-detail-summary__apply").first();
                if (apply.count() == 0) {
                    log.info("岗位【{}】未找到立即投递按钮，跳过", title);
                    continue;
                }
                String applyText = "";
                try { applyText = apply.innerText(); } catch (Exception ignored) { }
                if (applyText != null && (applyText.contains("已投递") || applyText.contains("继续沟通"))) {
                    log.info("岗位【{}】状态为【{}】，跳过", title, applyText.trim());
                    continue;
                }

                try {
                    apply.click();
                    PlaywrightUtil.sleep(1);
                    handleNewApplyDialog();
                    try { zhilianService.markDeliveredByJobId(jobId); } catch (Exception ignored) { }
                    processed++;
                    log.info("已投递：{} | {} | jobId={}", title, company, jobId);
                    sendProgress("已投递：" + title, processed, cap);
                } catch (Exception error) {
                    log.warn("投递失败，继续下一个岗位：{} | {}", title, error.getMessage());
                }

                if (checkIsLimit()) {
                    sendProgress("用户取消投递或已达上限", null, null);
                    return;
                }
            }

            if (processed >= cap) break;
            int before = page.locator("div.job-card").count();
            loadMoreCards();
            PlaywrightUtil.sleep(2);
            int after = page.locator("div.job-card").count();
            if (after <= before) break;
        }
    }

    private void handleNewApplyDialog() {
        try {
            Locator dialogs = page.locator(".el-dialog, .s-dialog, [role='dialog']");
            int count = Math.min(dialogs.count(), 3);
            for (int d = 0; d < count; d++) {
                Locator buttons = dialogs.nth(d).locator("button");
                for (int i = 0; i < buttons.count(); i++) {
                    Locator button = buttons.nth(i);
                    if (!button.isVisible()) continue;
                    String text = button.innerText();
                    if (text != null && (text.contains("确定") || text.contains("确认") || text.contains("投递"))) {
                        button.click();
                        PlaywrightUtil.sleep(1);
                        return;
                    }
                }
            }
        } catch (Exception ignored) { }
    }

    private void loadMoreCards() {
        try {
            Locator more = page.getByText("加载更多", new Page.GetByTextOptions().setExact(true)).first();
            if (more.count() > 0 && more.isVisible()) {
                more.click();
                return;
            }
            Locator next = page.locator("button:has-text('下一页'), a:has-text('下一页')").first();
            if (next.count() > 0 && next.isVisible()) {
                next.click();
                return;
            }
            Locator panel = page.locator(".job-list-panel, .jobs-split-page__body").first();
            if (panel.count() > 0) {
                panel.evaluate("el => el.scrollTo(0, el.scrollHeight)");
            } else {
                page.evaluate("window.scrollTo(0, document.body.scrollHeight)");
            }
        } catch (Exception ignored) { }
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) return value.trim();
        }
        return "";
    }

    private static String normalizeUrl(String url) {
        if (url == null || url.isBlank()) return null;
        String value = url.trim();
        if (value.startsWith("//")) return "https:" + value;
        if (value.startsWith("/")) return "https://www.zhaopin.com" + value;
        return value;
    }

    /**
     * 投递当前页面的所有职位
     * @return 是否继续投递下一页
     */
    private boolean deliverCurrentPage(String keyword) {
        try {
            page.waitForSelector("div.joblist-box__item",
                    new Page.WaitForSelectorOptions().setTimeout(15000));

            if (checkIsLimit()) {
                sendProgress("用户取消投递或已达上限", null, null);
                return false;
            }

            Locator cards = page.locator("div.joblist-box__item");
            int count = cards.count();
            log.info("检测到当前页岗位数量: {}", count);

            List<PageJob> jobs = new ArrayList<>();
            // 统一采集当前页岗位后再保存（不在循环中逐个入库）
            List<ZhilianJobDataEntity> toInsert = new ArrayList<>();

            for (int i = 0; i < count; i++) {
                if (shouldStop()) {
                    sendProgress("用户取消投递或已达上限", null, null);
                    return false;
                }

                Locator card = cards.nth(i);
                String jobTitle = safeGetText(card, "a.jobinfo__name");
                String jobLink = null;
                try { jobLink = card.locator("a.jobinfo__name").getAttribute("href"); } catch (Exception ignored) {}
                String salary = safeGetText(card, "p.jobinfo__salary");
                String location = safeGetText(card, "div.jobinfo__other-info div.jobinfo__other-info-item > span");
                String experience = safeGetText(card, "div.jobinfo__other-info-item:nth-child(2)");
                String degree = safeGetText(card, "div.jobinfo__other-info-item:nth-child(3)");
                String companyName = safeGetText(card, "div.companyinfo__name");

                String jobId = extractJobIdFromLink(jobLink);

                try {
                    String jid = jobId == null ? "" : jobId.trim();
                    String jtitle = jobTitle == null ? "" : jobTitle.trim();
                    if (jid.isEmpty() || jtitle.isEmpty()) {
                        log.info("岗位缺少jobId或jobTitle，跳过采集：title={}，company={}", jtitle, companyName);
                    } else {
                        boolean exists = false;
                        try { exists = zhilianService.existsByJobId(jid); } catch (Exception checkEx) {
                            log.warn("查询jobId是否已存在失败: {}", checkEx.getMessage());
                        }
                        if (exists) {
                            log.info("jobId已存在，跳过采集：jobId={}，title={}", jid, jtitle);
                        } else {
                            ZhilianJobDataEntity entity = new ZhilianJobDataEntity();
                            entity.setJobId(jid);
                            entity.setJobTitle(jtitle);
                            entity.setJobLink(jobLink);
                            entity.setSalary(salary);
                            entity.setLocation(location);
                            entity.setExperience(experience);
                            entity.setDegree(degree);
                            entity.setCompanyName(companyName);
                            entity.setDeliveryStatus("未投递");
                            toInsert.add(entity);
                        }
                    }
                } catch (Exception ex) {
                    log.warn("采集岗位数据失败: {}", ex.getMessage());
                }

                jobs.add(new PageJob(i, jobId, jobTitle, companyName, jobLink,
                        salary, location, experience, degree));
            }

            // 统一保存采集到的一整页岗位
            if (!toInsert.isEmpty()) {
                for (ZhilianJobDataEntity entity : toInsert) {
                    try {
                        zhilianService.insertJob(entity);
                        log.info("已保存岗位数据：jobId={}，title={}，company={}", entity.getJobId(), entity.getJobTitle(), entity.getCompanyName());
                    } catch (Exception ex) {
                        log.warn("保存岗位数据失败: {}", ex.getMessage());
                    }
                }
            }

            for (PageJob pj : jobs) {
                if (shouldStop()) {
                    sendProgress("用户取消投递或已达上限", null, null);
                    return false;
                }

                Locator card = page.locator("div.joblist-box__item").nth(pj.index);
                Locator applyBtn = card.locator("button.collect-and-apply__btn");
                if (applyBtn.count() == 0) {
                    log.info("岗位【{}】未找到立即投递按钮，跳过", pj.jobTitle);
                    continue;
                }

                // 投递前先做 AI 匹配打分：低分岗位不点投递按钮，结果落库供数据页展示
                if (aiJobMatchService.enabled()) {
                    AiJobMatchService.MatchResult match = evaluateMatch(pj);
                    if (match != null) {
                        int minScore = aiJobMatchService.minScore();
                        if (match.shouldSkip(minScore)) {
                            String reason = "AI匹配分 " + match.score() + "（阈值 " + minScore + "）"
                                    + (match.reason().isEmpty() ? "" : "：" + match.reason());
                            try {
                                zhilianService.markFilteredByJobId(pj.jobId, reason);
                            } catch (Exception markEx) {
                                log.warn("标记 AI 过滤失败: {}", markEx.getMessage());
                            }
                            log.info("AI 匹配分 {} 低于阈值 {}，跳过岗位：{} | 公司：{} | 原因：{}",
                                    match.score(), minScore, pj.jobTitle, pj.companyName, match.reason());
                            sendProgress("AI 匹配不足，跳过：" + pj.jobTitle, pj.index + 1, jobs.size());
                            continue;
                        }
                        log.info("AI 匹配分 {}，继续投递：{} | 公司：{}",
                                match.score(), pj.jobTitle, pj.companyName);
                    }
                }

                try {
                    // 点击前：注册监听器，统一关闭由当前页面打开的新窗口（弹出页）
                    java.util.function.Consumer<Page> closer = (Page newPage) -> {
                        try {
                            // 只关闭由当前 page 打开的子窗口，避免误伤
                            if (newPage.opener() == page) {
                                try { newPage.waitForLoadState(); } catch (Exception ignored) {}
                                try { PlaywrightUtil.sleep(200); } catch (Exception ignored) {}
                                try { newPage.close(); } catch (Exception ignored) {}
                            }
                        } catch (Exception ignored) {}
                    };
                    page.context().onPage(closer);

                    // 仅通过监听器捕捉并关闭由当前页打开的新窗口，避免与 waitForPopup 产生竞态
                    try {
                        applyBtn.click(); /* 点击投递按钮（关键定位注释：delivery-click-line）*/
                    } finally {
                        // 取消监听，避免影响后续流程
                        try { page.context().offPage(closer); } catch (Exception ignored) {}
                    }

                    try {
                        if (pj.jobId != null && !pj.jobId.isEmpty()) {
                            zhilianService.markDeliveredByJobId(pj.jobId);
                            log.info("已标记投递：jobId={}，title={}，company={}", pj.jobId, pj.jobTitle, pj.companyName);
                        } else if (pj.jobTitle != null && pj.companyName != null) {
                            zhilianService.markDeliveredByTitleAndCompany(pj.jobTitle, pj.companyName);
                            log.info("已标记投递：title={}，company={}", pj.jobTitle, pj.companyName);
                        }
                    } catch (Exception ex) {
                        log.warn("更新投递状态失败: {}", ex.getMessage());
                    }
                } catch (Exception clickEx) {
                    log.warn("投递失败，继续下一个岗位: {}", clickEx.getMessage());
                }

                if (checkIsLimit()) {
                    sendProgress("用户取消投递或已达上限", null, null);
                    return false;
                }
            }

            return true;
        } catch (Exception e) {
            log.error("投递当前页面失败", e);
            try {
                saveCurrentPageHtml();
                log.info("已保存当前页面到 src/main/java/com/getjobs/worker/zhilian/page.html 以便排查");
            } catch (Exception saveEx) {
                log.warn("保存当前页面HTML失败: {}", saveEx.getMessage());
            }
            return false;
        }
    }

    /**
     * 评估一个岗位：优先复用 7 天内的打分结果，否则抓 JD 后调用模型。
     *
     * <p>JD 抓取失败（详情页打不开、选择器变化）时退回用标题/公司/薪资等
     * 列表字段打分，不阻塞投递。
     */
    private AiJobMatchService.MatchResult evaluateMatch(PageJob job) {
        ZhilianJobDataEntity existing = zhilianService.getByJobId(job.jobId);
        if (existing != null && existing.getMatchScore() != null && existing.getMatchAt() != null
                && existing.getMatchAt().isAfter(LocalDateTime.now().minusDays(MATCH_CACHE_DAYS))) {
            return new AiJobMatchService.MatchResult(
                    existing.getMatchScore(),
                    existing.getMatchRecommend() == null || existing.getMatchRecommend() == 1,
                    existing.getMatchReason() == null ? "" : existing.getMatchReason(),
                    splitKeywords(existing.getMatchKeywords()),
                    splitKeywords(existing.getMatchMissing())
            );
        }
        String jd = fetchJobDescription(job.jobLink);
        AiJobMatchService.MatchResult result = aiJobMatchService.evaluate(
                job.jobTitle, job.companyName, job.salary, job.location, job.experience, job.degree, jd);
        if (result != null) {
            try {
                zhilianService.markMatchResult(job.jobId, result.score(), result.recommend(),
                        result.reason(), result.matchedText(), result.missingText());
            } catch (Exception error) {
                log.warn("保存 AI 匹配结果失败: {}", error.getMessage());
            }
        }
        return result;
    }

    /** 打开岗位详情页读取 JD；只读操作，失败返回空串。 */
    private String fetchJobDescription(String link) {
        if (link == null || link.isBlank()) return "";
        String url = link.trim();
        if (url.startsWith("//")) url = "https:" + url;
        else if (url.startsWith("/")) url = "https://www.zhaopin.com" + url;
        Page detail = null;
        try {
            detail = page.context().newPage();
            detail.navigate(url, new Page.NavigateOptions().setTimeout(15_000));
            Locator box = detail.locator(".describtion-card").first();
            if (box.count() == 0) {
                box = detail.locator(".job-detail__content, .describtion, [class*='describtion']").first();
            }
            if (box.count() == 0) return "";
            box.waitFor(new Locator.WaitForOptions().setTimeout(6_000));
            String text = box.innerText();
            return text == null ? "" : text.trim();
        } catch (Exception error) {
            log.debug("读取岗位 JD 失败: {} - {}", url, error.getMessage());
            return "";
        } finally {
            if (detail != null) {
                try { detail.close(); } catch (Exception ignored) { }
            }
        }
    }

    private static List<String> splitKeywords(String text) {
        if (text == null || text.isBlank()) return List.of();
        return java.util.Arrays.stream(text.split("[、,，]"))
                .map(String::trim)
                .filter(item -> !item.isEmpty())
                .limit(8)
                .toList();
    }

    /**
     * 处理投递弹窗
     */
    private void handleDeliveryDialog() {
        try {
            // 获取所有页面
            List<Page> pages = page.context().pages();
            if (pages.size() < 2) {
                log.warn("未检测到投递弹窗页面");
                return;
            }

            // 切换到最新打开的页面（投递弹窗）
            Page dialogPage = pages.get(pages.size() - 1);

            try {
                // 检查投递结果（CSS选择器）
                Locator deliverResult = dialogPage.locator("div.deliver-dialog");
                if (deliverResult.count() > 0) {
                    String text = deliverResult.textContent();
                    if (text != null && text.contains("申请成功")) {
                        log.info("岗位申请成功！");
                    }
                }
            } catch (Exception e) {
                log.debug("读取投递结果失败: {}", e.getMessage());
            }

            // 关闭弹窗
            try {
                Locator closeButton = dialogPage.locator("img[title='close-icon']");
                if (closeButton.count() > 0) {
                    closeButton.click();
                    PlaywrightUtil.sleep(1);
                }
            } catch (Exception e) {
                log.debug("关闭投递弹窗失败: {}", e.getMessage());
                if (checkIsLimit()) {
                    return;
                }
            }

            // 投递相似职位
            deliverSimilarJobs(dialogPage);

            // 关闭弹窗页面
            try {
                dialogPage.close();
            } catch (Exception e) {
                log.debug("关闭弹窗页面失败: {}", e.getMessage());
            }

        } catch (Exception e) {
            log.error("处理投递弹窗失败", e);
        }
    }

    /**
     * 投递相似职位
     */
    private void deliverSimilarJobs(Page dialogPage) {
        try {
            // 全选相似职位
            Locator selectAllCheckbox = dialogPage.locator("div.applied-select-all input");
            if (selectAllCheckbox.count() > 0 && !selectAllCheckbox.isChecked()) {
                selectAllCheckbox.click();
                PlaywrightUtil.sleep(1);
            }

            // 获取相似职位列表
            Locator jobs = dialogPage.locator("div.recommend-job");
            int jobCount = jobs.count();

            if (jobCount == 0) {
                log.info("没有匹配到相似职位");
                return;
            }

            // 记录相似职位信息
            for (int i = 0; i < jobCount; i++) {
                try {
                    Locator jobElement = jobs.nth(i);
                    String jobName = safeGetText(jobElement, ".recommend-job__position");
                    String salary = safeGetText(jobElement, "span.recommend-job__demand__salary");
                    String years = safeGetText(jobElement, "span.recommend-job__demand__experience").replace("\n", " ");
                    String education = safeGetText(jobElement, "span.recommend-job__demand__educational").replace("\n", " ");
                    String companyName = safeGetText(jobElement, ".recommend-job__cname");
                    String companyTag = safeGetText(jobElement, ".recommend-job__demand__cinfo").replace("\n", " ");

                    Job job = new Job();
                    job.setJobName(jobName);
                    job.setSalary(salary);
                    job.setCompanyTag(companyTag);
                    job.setCompanyName(companyName);
                    job.setJobInfo(years + "·" + education);

                    log.info("投递【{}】公司【{}】岗位，薪资【{}】，要求【{}·{}】，规模【{}】",
                        companyName, jobName, salary, years, education, companyTag);
                    resultList.add(job);
                } catch (Exception e) {
                    log.debug("记录相似职位信息失败: {}", e.getMessage());
                }
            }

            // 点击投递按钮
            Locator postButton = dialogPage.locator("div.applied-select-all button");
            if (postButton.count() > 0) {
                postButton.click();
                PlaywrightUtil.sleep(2);
                log.info("相似职位投递成功！");
            }

        } catch (Exception e) {
            log.error("投递相似职位异常: {}", e.getMessage());
        }
    }

    /**
     * 检查是否达到投递上限
     */
    private boolean checkIsLimit() {
        try {
            PlaywrightUtil.sleep(1);
            Locator result = page.locator("//div[@class='a-job-apply-workflow']");
            if (result.count() > 0) {
                String text = result.textContent();
                if (text != null && text.contains("达到上限")) {
                    log.info("今日投递已达上限！");
                    isLimit = true;
                    return true;
                }
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 设置最大页数（已废弃：使用“下一页不可点击”+最多50页）
     */
    private void setMaxPages() {
        // 保留方法避免旧调用报错，但不再依赖输入框改页码
        maxPage = 50;
    }

    /**
     * 构建基础搜索URL（不含关键词，由搜索框触发）
     */
    private String buildBaseUrl(int pageNum) {
        // 新版智联：/jobs/?jl=<城市码>。
        // 旧配置里的“不限”是 0，但新版站点会把 jl=0 落到当前城市（这里是吉林），
        // 全国需要用 489；具体城市仍用原来的 530/538/765 等代码。
        String code = config.getCityCode() == null ? "" : config.getCityCode().trim();
        if (code.isEmpty() || "0".equals(code)) {
            code = "489";
        }
        StringBuilder url = new StringBuilder("https://www.zhaopin.com/jobs/?jl=").append(code);
        if ("489".equals(code)) {
            url.append("&jt=20000200000000&order=4");
        }
        return url.toString();
    }

    /**
     * 查找搜索关键词输入框（多候选选择器，提高鲁棒性）
     */
    private Locator findKeywordInput() {
        String[] candidates = new String[] {
            "input[placeholder*='职位']",
            "input[placeholder*='公司']",
            "input[name='kw']",
            "input[type='text']",
            "input[class*='search'], input[class*='sou'], input[class*='input']"
        };
        for (String sel : candidates) {
            try {
                Locator lc = page.locator(sel);
                if (lc != null && lc.count() > 0) {
                    return lc.first();
                }
            } catch (Exception ignored) {}
        }
        return null;
    }

    /**
     * 判断“下一页”是否不可点击
     */
    private boolean isNextDisabled() {
        try {
            Locator nextBtn = page.locator("a.soupager__btn:has-text(\"下一页\")");
            if (nextBtn.count() == 0) return true;
            String cls = null;
            try { cls = nextBtn.first().getAttribute("class"); } catch (Exception ignored) {}
            String disabledAttr = null;
            try { disabledAttr = nextBtn.first().getAttribute("disabled"); } catch (Exception ignored) {}
            if (cls != null && cls.contains("soupager__btn--disable")) return true;
            return disabledAttr != null && ("disabled".equalsIgnoreCase(disabledAttr) || "true".equalsIgnoreCase(disabledAttr));
        } catch (Exception e) {
            return false;
        }
    }

    private String extractJobIdFromLink(String link) {
        if (link == null) return null;
        try {
            int i = link.indexOf("jobdetail/");
            int j = link.lastIndexOf(".htm");
            if (i >= 0 && j > i) {
                return link.substring(i + "jobdetail/".length(), j);
            }
        } catch (Exception ignored) {}
        return null;
    }

    /**
     * 安全获取文本内容
     */
    private String safeGetText(Locator parent, String selector) {
        try {
            Locator element = parent.locator(selector);
            if (element.count() > 0) {
                return element.textContent();
            }
        } catch (Exception e) {
            log.debug("获取文本失败: {}", e.getMessage());
        }
        return "";
    }

    /**
     * 格式化时长
     */
    private String formatDuration(long millis) {
        long seconds = millis / 1000;
        long minutes = seconds / 60;
        long hours = minutes / 60;

        if (hours > 0) {
            return String.format("%d小时%d分钟", hours, minutes % 60);
        } else if (minutes > 0) {
            return String.format("%d分钟%d秒", minutes, seconds % 60);
        } else {
            return String.format("%d秒", seconds);
        }
    }

    /**
     * 将当前页面内容保存到项目内 page.html，覆盖原文件
     */
    private void saveCurrentPageHtml() {
        try {
            String html = page.content();
            java.nio.file.Path path = java.nio.file.Paths.get("src/main/java/com/getjobs/worker/zhilian/page.html");
            java.nio.file.Files.createDirectories(path.getParent());
            java.nio.file.Files.write(path, html.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new RuntimeException("写入 page.html 失败", e);
        }
    }

    /**
     * 发送进度消息
     */
    private void sendProgress(String message, Integer current, Integer total) {
        if (progressCallback != null) {
            progressCallback.accept(message, current, total);
        }
    }

    /**
     * 检查是否应该停止
     */
    private boolean shouldStop() {
        return shouldStopCallback != null && shouldStopCallback.get();
    }
}
