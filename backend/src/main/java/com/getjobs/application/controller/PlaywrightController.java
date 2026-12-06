package com.getjobs.application.controller;

import com.getjobs.worker.manager.PlaywrightManager;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.WaitUntilState;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Playwright管理控制器
 * 用于测试和管理Playwright实例
 */
@RestController
@RequestMapping("/api/playwright")
public class PlaywrightController {

    private final PlaywrightManager playwrightManager;

    public PlaywrightController(PlaywrightManager playwrightManager) {
        this.playwrightManager = playwrightManager;
    }

    /**
     * 获取Playwright状态信息
     */
    @GetMapping("/status")
    public ResponseEntity<Map<String, Object>> getStatus() {
        Map<String, Object> status = new HashMap<>();
        status.put("initialized", playwrightManager.isInitialized());
        status.put("cdpPort", playwrightManager.getCdpPort());
        status.put("hasBossPage", playwrightManager.getBossPage() != null);
        // 改用持久化上下文后没有独立的 Browser 对象，context 即代表浏览器本身
        status.put("hasBrowser", playwrightManager.getContext() != null);
        status.put("bossLoggedIn", playwrightManager.isLoggedIn("boss"));

        return ResponseEntity.ok(status);
    }

    /**
     * 指纹自检：确认当前浏览器有没有暴露自动化特征。
     * <p>
     * 期望值：
     * navigator.webdriver = false（真实 Chrome 就是 false，undefined 反而是老式 stealth 脚本的痕迹）；
     * userAgentData 必须存在且 platform/brands 与 UA 自洽；cdc_ 残留为空。
     */
    @GetMapping("/fingerprint")
    public ResponseEntity<Map<String, Object>> fingerprint() {
        try {
            // Playwright 调用必须走专用线程，不能直接在 http-nio 线程上调
            Object raw = playwrightManager.callOnPlaywright(() -> playwrightManager.getBossPage().evaluate("""
                    () => {
                        const uaData = navigator.userAgentData;
                        return {
                            'navigator.webdriver': String(navigator.webdriver),
                            'userAgent': navigator.userAgent,
                            'navigator.platform': navigator.platform,
                            'uaData.platform': uaData ? uaData.platform : '(缺失-异常)',
                            'uaData.brands': uaData && uaData.brands
                                ? uaData.brands.map(b => b.brand + ' ' + b.version).join(', ')
                                : '(缺失-异常)',
                            'cdc_残留': Object.keys(window).filter(k => k.startsWith('cdc_')).join(',') || '(无)',
                            'url': location.href
                        };
                    }"""));
            Map<String, Object> result = new HashMap<>();
            result.put("success", true);
            result.put("fingerprint", raw);
            return ResponseEntity.ok(result);
        } catch (Exception e) {
            Map<String, Object> error = new HashMap<>();
            error.put("success", false);
            error.put("error", e.getMessage());
            return ResponseEntity.internalServerError().body(error);
        }
    }

    /**
     * 诊断：对比"常驻的 bossPage 标签页"和"新开的受控标签页"加载同一地址的表现。
     * <p>
     * 现象是 bossPage 一直转圈加载不完，但在同一个浏览器里手动新开标签页打开同样的地址却正常。
     * 同浏览器同 profile 同指纹，差别只可能在标签页本身，这里把这个变量隔离出来。
     */
    @GetMapping("/diagnose")
    public ResponseEntity<Map<String, Object>> diagnose(
            @RequestParam(defaultValue = "https://www.zhipin.com/web/geek/jobs?query=Java&city=101020100") String url) {
        Map<String, Object> out = new LinkedHashMap<>();
        String probeJs = """
                () => {
                  const clean = (el) => (el.textContent || '').replace(/\\s+/g, ' ').trim().slice(0, 80);
                  const cls = (el) => typeof el.className === 'string' ? el.className : '';
                  const all = Array.from(document.querySelectorAll('body *'));
                  const cityLike = all
                    .filter(el => el.children.length === 0 && /吉林|全国|北京|上海|深圳|广州|杭州/.test(clean(el)))
                    .slice(0, 20)
                    .map(el => ({tag: el.tagName, cls: cls(el), text: clean(el)}));
                  const inputs = Array.from(document.querySelectorAll('input')).slice(0, 12)
                    .map(el => ({type: el.type, cls: cls(el), placeholder: el.placeholder || '', value: el.value || ''}));
                  const buttons = Array.from(document.querySelectorAll('button, a'))
                    .filter(el => /搜索|全国|吉林|投递|立即|申请/.test(clean(el)))
                    .slice(0, 20)
                    .map(el => ({tag: el.tagName, cls: cls(el), text: clean(el), href: el.getAttribute('href') || ''}));
                  const links = Array.from(document.querySelectorAll('a[href*="jobdetail"], a[href*="/jobs/"]')).slice(0, 12)
                    .map(el => ({text: clean(el), href: el.getAttribute('href') || '', cls: cls(el), parent: el.parentElement ? cls(el.parentElement) : ''}));
                  const jobish = Array.from(document.querySelectorAll('[class*="job"], [class*="position"]'))
                    .filter(el => clean(el).length > 4)
                    .slice(0, 20)
                    .map(el => ({tag: el.tagName, cls: cls(el), text: clean(el)}));
                  return {
                    readyState: document.readyState,
                    title: document.title,
                    url: location.href,
                    bodyLength: document.body ? document.body.innerHTML.length : 0,
                    jobCards: document.querySelectorAll('li.job-card-box, li.job-card-wrapper').length,
                    listContainers: document.querySelectorAll('ul.rec-job-list, ul.job-list-box, .job-list-box').length,
                    checkboxes: document.querySelectorAll('div.ick').length,
                    applyButtons: document.querySelectorAll('button.btn.apply').length,
                    jobItems: document.querySelectorAll('div.joblist-item').length,
                    firstJobHtml: document.querySelector('div.joblist-item') ? document.querySelector('div.joblist-item').outerHTML.slice(0, 1500) : '',
                    cityLike, inputs, buttons, links, jobish,
                    bodyText: document.body ? document.body.innerText.slice(0, 1500) : '',
                    pending: performance.getEntriesByType('resource')
                      .filter(r => r.responseEnd === 0).map(r => r.name).slice(0, 8)
                  };
                }""";
        // 刻意不碰常驻的 bossPage：它一旦卡在"永久加载"，evaluate 会无限期阻塞（没有默认超时），
        // 整个诊断请求也会跟着挂死。这里只用全新的受控标签页做对照。
        String[] targets = {"https://www.zhipin.com", url};
        try {
            playwrightManager.callOnPlaywright(() -> {
                for (String target : targets) {
                    Map<String, Object> result = new LinkedHashMap<>();
                    Page probe = null;
                    long start = System.currentTimeMillis();
                    try {
                        probe = playwrightManager.getContext().newPage();
                        probe.setDefaultTimeout(20_000);
                        probe.navigate(target, new Page.NavigateOptions()
                                .setTimeout(20_000)
                                .setWaitUntil(WaitUntilState.DOMCONTENTLOADED));
                        result.put("navigateMs", System.currentTimeMillis() - start);
                        probe.waitForTimeout(5_000);
                        result.put("currentUrl", probe.url());
                        result.put("probe", probe.evaluate(probeJs));
                    } catch (Exception e) {
                        result.put("elapsedMs", System.currentTimeMillis() - start);
                        result.put("error", e.getMessage() == null ? e.toString()
                                : e.getMessage().split("\n")[0]);
                    } finally {
                        if (probe != null) {
                            try {
                                probe.close();
                            } catch (Exception ignored) {
                            }
                        }
                    }
                    out.put(target, result);
                }
                return null;
            });
            out.put("success", true);
        } catch (Exception e) {
            out.put("success", false);
            out.put("error", e.getMessage());
        }
        return ResponseEntity.ok(out);
    }

    /**
     * 智联新版城市选择诊断：打开 /jobs/，点城市输入框，读下拉选项，尝试选“全国”。
     * 只做只读探测 + 一次选择，方便确认新版城市的交互方式。
     */
    @GetMapping("/zhilian-city")
    public ResponseEntity<Map<String, Object>> zhilianCity() {
        Map<String, Object> out = new LinkedHashMap<>();
        try {
            playwrightManager.callOnPlaywright(() -> {
                Page page = null;
                try {
                    page = playwrightManager.getContext().newPage();
                    page.setDefaultTimeout(15_000);
                    page.navigate("https://www.zhaopin.com/jobs/", new Page.NavigateOptions()
                            .setTimeout(30_000)
                            .setWaitUntil(WaitUntilState.DOMCONTENTLOADED));
                    page.waitForTimeout(3_000);
                    out.put("url", page.url());
                    out.put("title", page.title());

                    Locator cityInput = page.locator("input.s-input__inner[placeholder*='城市']").first();
                    out.put("cityInputCount", cityInput.count());
                    if (cityInput.count() > 0) {
                        cityInput.click();
                        page.waitForTimeout(1_000);
                        out.put("optionsAfterClick", optionTexts(page));
                        cityInput.fill("全国");
                        page.waitForTimeout(1_000);
                        out.put("optionsAfterFill", optionTexts(page));

                        Locator nationwide = page.locator(".s-cascader__option-content")
                                .filter(new Locator.FilterOptions().setHasText("全国"))
                                .first();
                        out.put("nationwideCount", nationwide.count());
                        if (nationwide.count() > 0) {
                            nationwide.click();
                            page.waitForTimeout(2_000);
                            out.put("afterSelectUrl", page.url());
                            out.put("afterSelectTitle", page.title());
                            String text = page.locator("body").innerText();
                            out.put("afterSelectText", text == null ? "" : text.substring(0, Math.min(300, text.length())));
                        }
                    }
                } catch (Exception error) {
                    out.put("error", error.getMessage());
                } finally {
                    if (page != null) {
                        try { page.close(); } catch (Exception ignored) { }
                    }
                }
                return null;
            });
            out.put("success", true);
        } catch (Exception error) {
            out.put("success", false);
            out.put("error", error.getMessage());
        }
        return ResponseEntity.ok(out);
    }

    /**
     * 51job 批量投递条诊断：打开搜索页，勾选第一个岗位，检查是否出现批量投递按钮。
     * 只勾选，不点投递。
     */
    @GetMapping("/job51-batch-probe")
    public ResponseEntity<Map<String, Object>> job51BatchProbe(
            @RequestParam(defaultValue = "Java实习") String keyword) {
        Map<String, Object> out = new LinkedHashMap<>();
        try {
            playwrightManager.callOnPlaywright(() -> {
                Page page = null;
                try {
                    page = playwrightManager.getContext().newPage();
                    page.setDefaultTimeout(15_000);
                    String url = "https://we.51job.com/pc/search?keyword="
                            + java.net.URLEncoder.encode(keyword, java.nio.charset.StandardCharsets.UTF_8);
                    page.navigate(url, new Page.NavigateOptions()
                            .setTimeout(30_000)
                            .setWaitUntil(WaitUntilState.DOMCONTENTLOADED));
                    page.waitForTimeout(3_000);
                    out.put("url", page.url());
                    out.put("title", page.title());
                    out.put("jobItems", page.locator("div.joblist-item").count());
                    out.put("checkboxes", page.locator("div.ick").count());
                    out.put("applyButtons", page.locator("button.btn.apply").count());

                    Locator checkbox = page.locator("div.ick").first();
                    out.put("firstCheckboxCount", checkbox.count());
                    if (checkbox.count() > 0) {
                        // 51job 的 checkbox 实际不可见，旧实现用 JS click 勾选
                        checkbox.evaluate("el => el.click()");
                        page.waitForTimeout(1_500);
                        out.put("pButCount", page.locator("div.tabs_in button.p_but").count());
                        out.put("batchButtons", page.locator("div.tabs_in button").allInnerTexts());
                        out.put("visibleApplyTexts", page.locator("button.btn.apply:visible").allInnerTexts());
                    }
                } catch (Exception error) {
                    out.put("error", error.getMessage());
                } finally {
                    if (page != null) {
                        try { page.close(); } catch (Exception ignored) { }
                    }
                }
                return null;
            });
            out.put("success", true);
        } catch (Exception error) {
            out.put("success", false);
            out.put("error", error.getMessage());
        }
        return ResponseEntity.ok(out);
    }

    /**
     * 智联新版搜索链路诊断：全国 URL → 输入关键词 → 点搜索 → 读第一张岗位卡片 → 点开详情。
     * 只读取，不点“立即投递”，避免诊断时误投。
     */
    @GetMapping("/zhilian-search")
    public ResponseEntity<Map<String, Object>> zhilianSearch(
            @RequestParam(defaultValue = "Java") String keyword) {
        Map<String, Object> out = new LinkedHashMap<>();
        try {
            playwrightManager.callOnPlaywright(() -> {
                Page page = null;
                try {
                    page = playwrightManager.getContext().newPage();
                    page.setDefaultTimeout(15_000);
                    page.navigate("https://www.zhaopin.com/jobs/?jl=489&jt=20000200000000&order=4",
                            new Page.NavigateOptions()
                                    .setTimeout(30_000)
                                    .setWaitUntil(WaitUntilState.DOMCONTENTLOADED));
                    page.waitForTimeout(3_000);
                    out.put("listUrl", page.url());
                    out.put("listTitle", page.title());

                    Locator input = page.locator("input.query-sug__input").first();
                    out.put("inputCount", input.count());
                    if (input.count() > 0) {
                        input.click();
                        input.fill("");
                        input.fill(keyword);
                        Locator button = page.locator("button.query-sug__button").first();
                        out.put("searchButtonCount", button.count());
                        if (button.count() > 0 && button.isVisible()) {
                            button.click();
                        } else {
                            input.press("Enter");
                        }
                        page.waitForTimeout(2_500);
                    }

                    try {
                        page.waitForSelector("div.job-card",
                                new Page.WaitForSelectorOptions().setTimeout(10_000));
                    } catch (Exception ignored) { }

                    int count = page.locator("div.job-card").count();
                    out.put("afterSearchUrl", page.url());
                    out.put("afterSearchTitle", page.title());
                    out.put("cardCount", count);
                    if (count > 0) {
                        Locator card = page.locator("div.job-card").first();
                        out.put("firstTitle", innerText(card, ".job-card__title-main"));
                        out.put("firstCompany", innerText(card, ".job-card__company, .job-card__company-name"));
                        out.put("firstSalary", innerText(card, ".job-card__salary"));
                        card.click();
                        page.waitForTimeout(1_200);
                        out.put("detailUrl", page.url());
                        Locator apply = page.locator("button.job-detail-summary__apply").first();
                        out.put("applyCount", apply.count());
                        out.put("applyText", apply.count() > 0 ? apply.innerText() : "");
                        out.put("jobLink", page.locator("a[href*='/jobdetail/']").first().getAttribute("href"));
                    }
                } catch (Exception error) {
                    out.put("error", error.getMessage());
                } finally {
                    if (page != null) {
                        try { page.close(); } catch (Exception ignored) { }
                    }
                }
                return null;
            });
            out.put("success", true);
        } catch (Exception error) {
            out.put("success", false);
            out.put("error", error.getMessage());
        }
        return ResponseEntity.ok(out);
    }

    private static String innerText(Locator parent, String selector) {
        try {
            Locator locator = parent.locator(selector).first();
            return locator.count() > 0 ? locator.innerText() : "";
        } catch (Exception error) {
            return "";
        }
    }

    private static List<String> optionTexts(Page page) {
        Locator options = page.locator(".s-cascader__option-content");
        int count = Math.min(options.count(), 60);
        List<String> texts = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            try {
                String text = options.nth(i).innerText();
                if (text != null && !text.isBlank()) texts.add(text.trim());
            } catch (Exception ignored) {
            }
        }
        return texts;
    }

    /**
     * 测试Boss导航功能
     */
    @GetMapping("/test-navigate")
    public ResponseEntity<Map<String, String>> testNavigate() {
        try {
            playwrightManager.getBossPage().navigate("https://www.zhipin.com");
            String title = playwrightManager.getBossPage().title();

            Map<String, String> result = new HashMap<>();
            result.put("success", "true");
            result.put("title", title);
            result.put("url", playwrightManager.getBossPage().url());

            return ResponseEntity.ok(result);
        } catch (Exception e) {
            Map<String, String> error = new HashMap<>();
            error.put("success", "false");
            error.put("error", e.getMessage());
            return ResponseEntity.internalServerError().body(error);
        }
    }
}
