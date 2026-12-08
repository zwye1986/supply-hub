package com.aifuli.module.supplychain.testsupport;

import liquibase.changelog.ChangeLogParameters;
import liquibase.parser.ChangeLogParserFactory;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/** 完整迁移用例共用的 Liquibase 账本断言；历史夹具仍由各用例固定版本边界。 */
public final class LiquibaseLedgerAssertions {
    private static final String MASTER = "db/changelog/db.changelog-master.yaml";

    private LiquibaseLedgerAssertions() {
    }

    /** 将每条账本记录的完整身份与主清单逐项核对，保留重复行以便断言发现。 */
    public static void assertMasterChangeSetsApplied(JdbcTemplate jdbc) throws Exception {
        try (var resources = new ClassLoaderResourceAccessor()) {
            var expected = ChangeLogParserFactory.getInstance().getParser(MASTER, resources)
                    .parse(MASTER, new ChangeLogParameters(), resources).getChangeSets().stream()
                    .map(change -> new ChangeSetIdentity(change.getFilePath(), change.getId(), change.getAuthor()))
                    .toList();
            var applied = jdbc.query("SELECT FILENAME, ID, AUTHOR FROM DATABASECHANGELOG",
                    (rs, rowNum) -> new ChangeSetIdentity(rs.getString(1), rs.getString(2), rs.getString(3)));
            assertThat(applied).as("已登记的 Liquibase 变更集")
                    .containsExactlyInAnyOrderElementsOf(expected);
        }
    }

    private record ChangeSetIdentity(String filename, String id, String author) {
    }
}
