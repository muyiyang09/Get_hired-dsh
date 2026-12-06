package com.getjobs.application.plugin;

import jakarta.annotation.PostConstruct;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;

/**
 * 最新一份导入简历的纯文本与解析草稿。
 *
 * <p>用户导入简历时就写入，打开简历页时据此恢复文件名、解析草稿和后续操作
 * （评估 / 按 JD 定制 / 长图），不需要重新上传。原始文件仍然不落盘，只保存
 * 提取后的文本；自动生成任务也复用同一份文本。用户可以随时在简历页清除。
 */
@Service
public class ResumeProfileService {

    private final JdbcTemplate jdbc;

    public ResumeProfileService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @PostConstruct
    public void initTable() {
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS resume_profile (
                  id INTEGER PRIMARY KEY CHECK (id = 1),
                  filename TEXT,
                  content TEXT NOT NULL,
                  draft_json TEXT,
                  updated_at TEXT
                )
                """);
        // 旧库升级：表已存在时 CREATE TABLE IF NOT EXISTS 不会补列，这里单独加。
        // SQLite 在列已存在时抛异常，忽略即可（兼容重复启动）。
        try {
            jdbc.execute("ALTER TABLE resume_profile ADD COLUMN draft_json TEXT");
        } catch (DataAccessException ignored) {
            // 列已存在
        }
    }

    /** 保存解析结果：纯文本 + 解析草稿（草稿 JSON 供页面重开时原样恢复）。 */
    public void save(String filename, String content, String draftJson) {
        jdbc.update("""
                INSERT OR REPLACE INTO resume_profile (id, filename, content, draft_json, updated_at)
                VALUES (1, ?, ?, ?, datetime('now', 'localtime'))
                """, filename, content, draftJson);
    }

    /** 只更新纯文本（如自动生成开关重新保存简历），保留已有的解析草稿。 */
    public void save(String filename, String content) {
        save(filename, content, draftJson().orElse(null));
    }

    public Optional<Profile> load() {
        List<Profile> rows = jdbc.query(
                "SELECT filename, content, updated_at FROM resume_profile WHERE id = 1",
                (rs, rowNum) -> new Profile(
                        rs.getString("filename"),
                        rs.getString("content"),
                        rs.getString("updated_at")
                ));
        return rows.stream().findFirst().filter(profile -> profile.content() != null && !profile.content().isBlank());
    }

    public Optional<Meta> meta() {
        List<Meta> rows = jdbc.query(
                "SELECT filename, LENGTH(content) AS chars, updated_at FROM resume_profile WHERE id = 1",
                (rs, rowNum) -> new Meta(
                        rs.getString("filename"),
                        rs.getInt("chars"),
                        rs.getString("updated_at")
                ));
        return rows.stream().findFirst();
    }

    /** 最近一次解析草稿（`{"draft":…,"meta":…}`），旧数据可能为空。 */
    public Optional<String> draftJson() {
        // 在 SQL 里过滤掉 NULL：Stream.findFirst() 遇到 null 元素会抛 NPE
        List<String> rows = jdbc.query(
                "SELECT draft_json FROM resume_profile WHERE id = 1 AND draft_json IS NOT NULL AND TRIM(draft_json) <> ''",
                (rs, rowNum) -> rs.getString("draft_json"));
        return rows.stream().findFirst();
    }

    public boolean hasProfile() {
        return meta().map(meta -> meta.chars() > 0).orElse(false);
    }

    public void clear() {
        jdbc.update("DELETE FROM resume_profile WHERE id = 1");
    }

    public record Profile(String filename, String content, String updatedAt) {}

    public record Meta(String filename, int chars, String updatedAt) {}
}
