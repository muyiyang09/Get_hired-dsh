package com.getjobs.application.plugin;

import com.getjobs.worker.manager.PlaywrightManager;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.LoadState;
import com.microsoft.playwright.options.WaitUntilState;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 扫描 Boss 聊天列表的最后一条消息，识别"向我要简历"的请求。
 *
 * <p>只读列表，不打开会话、不发送消息。Boss 的聊天列表在分页/滚动时 DOM 会变化，
 * 所以只扫描最近 {@code limit} 条，失败的单条直接跳过，不影响整轮。
 *
 * <p>这个扫描会导航 Boss 标签页，并可能把未读消息标记为已读；只在用户显式开启
 * 自动生成后才会执行。
 */
@Service
public class BossResumeRequestScanner {

    private static final String CHAT_URL = "https://www.zhipin.com/web/geek/chat";
    private static final String CHAT_LIST_ITEM = "//li[@role='listitem']";
    private static final String COMPANY_NAME_IN_CHAT =
            "//div[@class='title-box']/span[@class='name-box']//span[2]";
    private static final String LAST_MESSAGE =
            "//div[@class='gray last-msg']/span[@class='last-msg-text']";

    /**
     * 只认"发/提供/给/传 + 简历"这类明确请求；"简历已收到/不需要简历"等否定或完成语
     * 在 {@link #isResumeRequest(String)} 里排除。
     */
    private static final Pattern REQUEST = Pattern.compile(
            "(发|提供|给|传).{0,10}(简历|附件简历|附简历)"
                    + "|(简历|附件简历).{0,10}(发|提供|给|传)"
                    + "|方便.{0,8}(发|提供|给).{0,6}简历",
            Pattern.CASE_INSENSITIVE);

    private final PlaywrightManager playwrightManager;

    public BossResumeRequestScanner(PlaywrightManager playwrightManager) {
        this.playwrightManager = playwrightManager;
    }

    public boolean isBrowserReady() {
        return playwrightManager.isInitialized();
    }

    /** 手动扫描时允许把浏览器拉起来；定时扫描不会调这个。 */
    public void ensureBrowserReady() {
        playwrightManager.ensureReady();
    }

    /**
     * 扫描最近聊天。
     *
     * @throws IllegalStateException 浏览器不可用、正在投递、未登录或页面打不开
     */
    public List<DetectedRequest> scan(int limit) {
        if (!playwrightManager.isInitialized()) {
            throw new IllegalStateException("浏览器还没启动，请先点「立即扫描」或跑一次投递。");
        }
        if (playwrightManager.isPlaywrightBusy()) {
            throw new IllegalStateException("浏览器正在投递或初始化，稍后再试。");
        }

        playwrightManager.pauseBossMonitoring();
        try {
            return playwrightManager.callOnPlaywright(() -> {
                Page page = playwrightManager.getBossPage();
                if (page == null || page.isClosed()) {
                    throw new IllegalStateException("Boss 页面不可用，请重新打开浏览器。");
                }
                try {
                    page.bringToFront();
                } catch (Exception ignored) {
                }

                try {
                    page.navigate(CHAT_URL, new Page.NavigateOptions()
                            .setTimeout(45_000)
                            .setWaitUntil(WaitUntilState.DOMCONTENTLOADED));
                } catch (Exception error) {
                    String url = null;
                    try { url = page.url(); } catch (Exception ignored) { }
                    if (url == null || !url.contains("/web/geek/chat")) {
                        throw new IllegalStateException("打开 Boss 聊天页失败：" + error.getMessage(), error);
                    }
                }

                try {
                    page.waitForLoadState(LoadState.DOMCONTENTLOADED,
                            new Page.WaitForLoadStateOptions().setTimeout(10_000));
                } catch (Exception ignored) {
                }

                String url = null;
                try { url = page.url(); } catch (Exception ignored) { }
                if (url != null && url.contains("/web/user/")) {
                    throw new IllegalStateException("Boss 未登录，请先在运行页登录后再扫描。");
                }

                Locator items = page.locator(CHAT_LIST_ITEM);
                int count = 0;
                // 聊天列表偶尔比 DOMContentLoaded 晚一点渲染，最多等 3 轮
                for (int attempt = 0; attempt < 3; attempt++) {
                    try {
                        count = items.count();
                    } catch (Exception ignored) {
                        count = 0;
                    }
                    if (count > 0) break;
                    try { page.waitForTimeout(1_200); } catch (Exception ignored) { break; }
                }

                List<DetectedRequest> found = new ArrayList<>();
                int max = Math.min(count, Math.max(1, limit));
                for (int i = 0; i < max; i++) {
                    try {
                        String company = text(page.locator(COMPANY_NAME_IN_CHAT).nth(i));
                        String message = text(page.locator(LAST_MESSAGE).nth(i));
                        if (company != null && message != null && isResumeRequest(message)) {
                            found.add(new DetectedRequest(clean(company), clean(message)));
                        }
                    } catch (Exception ignored) {
                        // 单条 DOM 变化不影响整轮扫描
                    }
                }
                return found;
            });
        } finally {
            playwrightManager.resumeBossMonitoring();
        }
    }

    /** 包级可见，便于单元测试。 */
    static boolean isResumeRequest(String message) {
        if (message == null) return false;
        String text = message.replaceAll("\\s+", "");
        if (text.isEmpty()) return false;
        if (text.contains("简历已收到") || text.contains("收到简历") || text.contains("简历收到")
                || text.contains("简历已查看") || text.contains("已查看简历")
                || text.contains("不需要简历") || text.contains("不用发简历")
                || text.contains("简历不合适") || text.contains("简历未通过")
                || text.contains("我发你") || text.contains("发你简历") || text.contains("发你一份简历")
                || text.contains("我发您") || text.contains("发您简历") || text.contains("发您一份简历")
                || text.contains("简历已发") || text.contains("已发简历") || text.contains("发了简历")
                || text.contains("简历已发送") || text.contains("已发送简历")) {
            return false;
        }
        return REQUEST.matcher(text).find();
    }

    private static String text(Locator locator) {
        try {
            return locator.textContent(new Locator.TextContentOptions().setTimeout(3_000));
        } catch (Exception error) {
            return null;
        }
    }

    private static String clean(String value) {
        if (value == null) return "";
        return value.replace("...", "").replace("…", "").replaceAll("\\s+", " ").trim();
    }

    public record DetectedRequest(String company, String message) {}
}
