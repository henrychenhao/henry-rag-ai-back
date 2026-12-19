package com.henry.rag.structured;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqlGuardTest {

    private static final Set<String> ALLOWED = Set.of("kb_data_1");

    @Test
    void acceptsSimpleSelectAndAddsLimit() {
        String sql = SqlGuard.validateAndNormalize(
                "SELECT COUNT(*) AS total FROM kb_data_1 WHERE class_name = '一（1）班'", ALLOWED);
        assertTrue(sql.endsWith("LIMIT 200"), sql);
    }

    @Test
    void acceptsFencedSqlAndKeepsLimit() {
        String raw = "```sql\nSELECT class_name, COUNT(*) AS cnt FROM kb_data_1 GROUP BY class_name LIMIT 20;\n```";
        String sql = SqlGuard.validateAndNormalize(raw, ALLOWED);
        assertEquals("SELECT class_name, COUNT(*) AS cnt FROM kb_data_1 GROUP BY class_name LIMIT 20", sql);
    }

    @Test
    void rejectsWriteStatements() {
        assertThrows(IllegalArgumentException.class,
                () -> SqlGuard.validateAndNormalize("DELETE FROM kb_data_1", ALLOWED));
        assertThrows(IllegalArgumentException.class,
                () -> SqlGuard.validateAndNormalize("UPDATE kb_data_1 SET class_name = 'x'", ALLOWED));
    }

    @Test
    void rejectsMultiStatements() {
        assertThrows(IllegalArgumentException.class,
                () -> SqlGuard.validateAndNormalize("SELECT * FROM kb_data_1; DROP TABLE kb_data_1", ALLOWED));
    }

    @Test
    void rejectsUnknownTables() {
        assertThrows(IllegalArgumentException.class,
                () -> SqlGuard.validateAndNormalize("SELECT * FROM other_table", ALLOWED));
        assertThrows(IllegalArgumentException.class,
                () -> SqlGuard.validateAndNormalize("SELECT * FROM mysql.user", ALLOWED));
        assertThrows(IllegalArgumentException.class,
                () -> SqlGuard.validateAndNormalize("SELECT * FROM kb_data_1 JOIN sqlite_master ON 1=1", ALLOWED));
    }

    @Test
    void rejectsCommentsAndDangerousFunctions() {
        assertThrows(IllegalArgumentException.class,
                () -> SqlGuard.validateAndNormalize("SELECT * FROM kb_data_1 -- comment", ALLOWED));
        assertThrows(IllegalArgumentException.class,
                () -> SqlGuard.validateAndNormalize("SELECT sleep(5) FROM kb_data_1", ALLOWED));
        assertThrows(IllegalArgumentException.class,
                () -> SqlGuard.validateAndNormalize("SELECT * FROM kb_data_1 UNION SELECT * FROM kb_data_1", ALLOWED));
    }

    @Test
    void rejectsExcessiveLimitAndAllowsChineseLiterals() {
        assertThrows(IllegalArgumentException.class,
                () -> SqlGuard.validateAndNormalize("SELECT * FROM kb_data_1 LIMIT 1000", ALLOWED));
        String sql = SqlGuard.validateAndNormalize(
                "SELECT student_name FROM kb_data_1 WHERE class_name LIKE '%一（1）班%' LIMIT 50", ALLOWED);
        assertTrue(sql.contains("一（1）班"));
    }
}
