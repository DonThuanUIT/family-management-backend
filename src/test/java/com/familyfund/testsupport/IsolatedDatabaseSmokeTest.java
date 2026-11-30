package com.familyfund.testsupport;

import org.junit.jupiter.api.Tag;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Tag("smoke")
class IsolatedDatabaseSmokeTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;

    @Test void verifiedTargetPersistsAndRollsBackSyntheticRows() {
        var target = IsolatedDatabasePolicy.target(System.getenv());
        assertEquals("fmtest", jdbc.queryForObject("select current_user", String.class));
        assertEquals(target.url().substring(target.url().lastIndexOf('/') + 1),
                jdbc.queryForObject("select current_database()", String.class));
        assertTrue(jdbc.queryForObject("show server_version", String.class).startsWith("16."));
        // Dedicated probe table exists only in this disposable run; production migrations are untouched.
        jdbc.execute("create table ci01_probe (id integer primary key, value varchar(30) not null)");
        var transaction = new TransactionTemplate(transactions);
        transaction.executeWithoutResult(status -> jdbc.update("insert into ci01_probe values (1, 'synthetic')"));
        assertEquals(1, jdbc.queryForObject("select count(*) from ci01_probe", Integer.class));
        assertThrows(IllegalStateException.class, () -> transaction.executeWithoutResult(status -> {
            jdbc.update("insert into ci01_probe values (2, 'rollback')");
            throw new IllegalStateException("Synthetic rollback");
        }));
        assertEquals(1, jdbc.queryForObject("select count(*) from ci01_probe", Integer.class));
    }
}
