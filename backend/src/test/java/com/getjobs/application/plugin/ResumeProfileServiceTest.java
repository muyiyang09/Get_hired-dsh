package com.getjobs.application.plugin;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.sql.Connection;
import java.sql.DriverManager;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 简历持久化：导入后保存纯文本 + 解析草稿，页面重开时才能恢复。
 */
class ResumeProfileServiceTest {

    private ResumeProfileService service(Connection connection) {
        JdbcTemplate jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
        return new ResumeProfileService(jdbc);
    }

    @Test
    void savesTextAndDraftForRestore() throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            ResumeProfileService service = service(connection);
            service.initTable();

            service.save("杨家乐-简历.pdf", "简历正文", "{\"draft\":{\"introduce\":\"你好\"},\"meta\":{\"format\":\"pdf\"}}");

            assertTrue(service.hasProfile());
            assertEquals("杨家乐-简历.pdf", service.meta().orElseThrow().filename());
            assertEquals("简历正文", service.load().orElseThrow().content());
            assertTrue(service.draftJson().orElseThrow().contains("\"introduce\":\"你好\""));

            // 自动生成开关只更新纯文本时，不能把页面要恢复的解析草稿弄丢
            service.save("新简历.docx", "新的正文");
            assertEquals("新简历.docx", service.meta().orElseThrow().filename());
            assertEquals("新的正文", service.load().orElseThrow().content());
            assertTrue(service.draftJson().isPresent());

            service.clear();
            assertFalse(service.hasProfile());
            assertTrue(service.draftJson().isEmpty());
        }
    }

    @Test
    void migratesLegacyTableWithoutDraftColumn() throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            // 模拟旧版本数据库：没有 draft_json 列
            connection.createStatement().execute("""
                    CREATE TABLE resume_profile (
                      id INTEGER PRIMARY KEY CHECK (id = 1),
                      filename TEXT,
                      content TEXT NOT NULL,
                      updated_at TEXT
                    )
                    """);
            connection.createStatement().execute(
                    "INSERT INTO resume_profile (id, filename, content, updated_at) VALUES (1, '旧简历.pdf', '旧正文', '2026-01-01 00:00')");

            ResumeProfileService service = service(connection);
            service.initTable();

            assertEquals("旧正文", service.load().orElseThrow().content());
            assertTrue(service.draftJson().isEmpty());

            service.save("旧简历.pdf", "旧正文", "{\"draft\":{}}");
            assertTrue(service.draftJson().isPresent());
        }
    }
}
