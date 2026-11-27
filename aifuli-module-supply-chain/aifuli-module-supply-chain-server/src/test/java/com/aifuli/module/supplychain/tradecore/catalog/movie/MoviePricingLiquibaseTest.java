package com.aifuli.module.supplychain.tradecore.catalog.movie;

import com.aifuli.framework.mybatis.core.mapper.BaseMapperX;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.MoviePricingExpressionRuleDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.MoviePricingRuleDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.MoviePricingTemplateDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.MoviePricingTemplateVersionDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.MovieProjectPricingDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.dataobject.MovieProjectPricingVersionDO;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.MoviePricingExpressionRuleMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.MoviePricingRuleMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.MoviePricingTemplateMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.MoviePricingTemplateVersionMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.MovieProjectPricingMapper;
import com.aifuli.module.supplychain.tradecore.catalog.dal.mysql.MovieProjectPricingVersionMapper;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.DeleteProvider;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.InsertProvider;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.SelectProvider;
import org.apache.ibatis.annotations.Update;
import org.apache.ibatis.annotations.UpdateProvider;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.annotation.Annotation;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 电影定价五表 DDL、DO 注释一致性与 Mapper 规范纯单测。
 * 设计见 docs/superpowers/specs/2026-11-17-movie-optional-pricing-qlexpress-design.md#2-持久化数据模型073-movie-pricing-templatesql。
 */
class MoviePricingLiquibaseTest {

    private static final Pattern CREATE_TABLE_PATTERN = Pattern.compile(
            "CREATE TABLE\\s+([a-z0-9_]+)\\s*\\((.*?)\\)\\s*ENGINE=InnoDB",
            Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern COLUMN_COMMENT_PATTERN = Pattern.compile(
            "^\\s*([a-z0-9_]+)\\s+.*?COMMENT\\s+'([^']*)'",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern FIELD_JAVADOC_PATTERN = Pattern.compile(
            "/\\*\\*\\s*([^\\r\\n*]+?)\\s*\\*/\\s*(?:@[A-Za-z0-9_]+(?:\\([^)]*\\))?\\s*)*private\\s+[A-Za-z0-9_<>]+\\s+([a-zA-Z0-9_]+)\\s*;");

    private static Path repoRoot;
    private static Path releaseDir;
    private static String migration073Sql;
    private static String releaseChangelog;

    @BeforeAll
    static void loadFiles() throws IOException {
        repoRoot = findRepoRoot();
        releaseDir = repoRoot.resolve(
                "aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/resources/"
                        + "db/changelog/releases/1.0.0");
        migration073Sql = Files.readString(releaseDir.resolve("073-movie-pricing-template.sql"), StandardCharsets.UTF_8);
        releaseChangelog = Files.readString(releaseDir.resolve("db.changelog-1.0.0.yaml"), StandardCharsets.UTF_8);
    }

    @Test
    void changelogRegisters073WithoutLegacySplitPatch() {
        assertThat(releaseChangelog)
                .contains("id: 073-movie-pricing-template")
                .contains("path: 073-movie-pricing-template.sql")
                .doesNotContain("074-movie-pricing");
        assertThat(Files.exists(releaseDir.resolve("074-movie-pricing-v2.sql"))).isFalse();
    }

    @Test
    void migration073DefinesFiveTablesWithoutLegacyRegionRuleOrForeignKeys() {
        Map<String, Map<String, String>> tables = parseDdlColumns(migration073Sql);
        assertThat(tables.keySet()).containsExactly(
                "sc_movie_pricing_template",
                "sc_movie_pricing_template_version",
                "sc_movie_pricing_expression_rule",
                "sc_movie_project_pricing",
                "sc_movie_project_pricing_version");
        String upper = migration073Sql.toUpperCase(Locale.ROOT);
        assertThat(upper)
                .doesNotContain("SC_MOVIE_PRICING_RULE")
                .doesNotContain("PRESET_CODE")
                .doesNotContain("PRESET_VERSION")
                .doesNotContain("PARAMS_JSON")
                .doesNotContain("'PRESET'")
                .doesNotContain("FOREIGN KEY")
                .doesNotContain("REFERENCES")
                .doesNotContain("DROP TABLE")
                .doesNotContain("ALTER TABLE");
        assertThat(migration073Sql)
                .contains("UNIQUE KEY uk_sc_movie_pricing_template_code (template_code)")
                .contains("UNIQUE KEY uk_sc_movie_pricing_template_scope (scope_type, owner_id, platform_spu_id)")
                .contains("UNIQUE KEY uk_sc_movie_pricing_version_no (template_id, version_no)")
                .contains("UNIQUE KEY uk_sc_movie_expr_rule_code (template_version_id, rule_code)")
                .contains("UNIQUE KEY uk_sc_movie_expr_rule_priority (template_version_id, priority)")
                .contains("COLLATE utf8mb4_0900_as_cs")
                .contains("visual_schema_version")
                .contains("visual_config_json")
                .contains("'VISUAL'")
                .contains("'EXPRESSION'")
                .contains("JSON_TYPE(visual_config_json) = 'OBJECT'")
                .contains("CONSTRAINT ck_sc_movie_expr_rule_priority CHECK (priority >= 1)")
                .contains("CONSTRAINT ck_sc_movie_expr_rule_mode CHECK")
                .contains("UNIQUE KEY uk_sc_movie_project_pricing_listing (listing_id)")
                .contains("KEY idx_sc_movie_project_pricing_project_sku (project_id, platform_sku_id)")
                .contains("CONSTRAINT ck_sc_movie_project_pricing_version CHECK (version >= 0)")
                .contains("UNIQUE KEY uk_sc_movie_project_pricing_version_no (project_pricing_id, version_no)")
                .contains("CONSTRAINT ck_sc_movie_project_pricing_version_numbers CHECK (version_no >= 1 AND schema_version >= 1)");
    }

    @Test
    void moviePricingDataObjectsMatchDdlColumnsAnnotationsAndComments() throws IOException {
        Map<String, Map<String, String>> ddl = parseDdlColumns(migration073Sql);
        assertDoMatchesDdl(MoviePricingTemplateDO.class, "sc_movie_pricing_template", true,
                ddl.get("sc_movie_pricing_template"));
        assertDoMatchesDdl(MoviePricingTemplateVersionDO.class, "sc_movie_pricing_template_version", false,
                ddl.get("sc_movie_pricing_template_version"));
        assertDoMatchesDdl(MoviePricingExpressionRuleDO.class, "sc_movie_pricing_expression_rule", false,
                ddl.get("sc_movie_pricing_expression_rule"));
        assertDoMatchesDdl(MovieProjectPricingDO.class, "sc_movie_project_pricing", true,
                ddl.get("sc_movie_project_pricing"));
        assertDoMatchesDdl(MovieProjectPricingVersionDO.class, "sc_movie_project_pricing_version", false,
                ddl.get("sc_movie_project_pricing_version"));
    }

    @Test
    void moviePricingMappersExtendBaseMapperXWithoutAnnotationSql() {
        for (Class<?> mapperClass : List.of(
                MoviePricingTemplateMapper.class,
                MoviePricingTemplateVersionMapper.class,
                MoviePricingExpressionRuleMapper.class,
                MovieProjectPricingMapper.class,
                MovieProjectPricingVersionMapper.class)) {
            assertThat(mapperClass.isInterface()).isTrue();
            assertThat(mapperClass.getAnnotation(Mapper.class)).isNotNull();
            assertThat(BaseMapperX.class).isAssignableFrom(mapperClass);
            List<Class<? extends Annotation>> forbidden = List.of(
                    Select.class, Update.class, Insert.class, Delete.class,
                    SelectProvider.class, UpdateProvider.class, InsertProvider.class, DeleteProvider.class);
            for (Method method : mapperClass.getDeclaredMethods()) {
                for (Class<? extends Annotation> annotation : forbidden) {
                    assertThat(method.getAnnotation(annotation))
                            .as("%s#%s 不得新增注解SQL %s", mapperClass.getSimpleName(), method.getName(),
                                    annotation.getSimpleName())
                            .isNull();
                }
            }
        }
    }

    @Test
    void deprecatedLegacyRuleArtifactsAreMarkedForRemoval() {
        Deprecated doDeprecated = MoviePricingRuleDO.class.getAnnotation(Deprecated.class);
        assertThat(doDeprecated).isNotNull();
        assertThat(doDeprecated.forRemoval()).isTrue();

        Deprecated mapperDeprecated = MoviePricingRuleMapper.class.getAnnotation(Deprecated.class);
        assertThat(mapperDeprecated).isNotNull();
        assertThat(mapperDeprecated.forRemoval()).isTrue();
    }

    private static void assertDoMatchesDdl(Class<?> doClass, String expectedTableName, boolean expectVersionField,
                                           Map<String, String> ddlComments) throws IOException {
        TableName tableName = doClass.getAnnotation(TableName.class);
        assertThat(tableName).isNotNull();
        assertThat(tableName.value()).isEqualTo(expectedTableName);

        Field idField = findField(doClass, "id");
        TableId tableId = idField.getAnnotation(TableId.class);
        assertThat(tableId).isNotNull();
        assertThat(tableId.type()).isEqualTo(IdType.AUTO);

        if (expectVersionField) {
            Field versionField = findField(doClass, "version");
            assertThat(versionField.getAnnotation(Version.class)).isNotNull();
        } else {
            for (Field field : doClass.getDeclaredFields()) {
                assertThat(field.getAnnotation(Version.class)).isNull();
            }
        }

        List<String> actualColumns = new ArrayList<>();
        for (Field field : doClass.getDeclaredFields()) {
            actualColumns.add(toSnakeCase(field.getName()));
        }
        assertThat(actualColumns).containsExactlyElementsOf(ddlComments.keySet());

        Path doPath = repoRoot.resolve("aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/java/"
                + doClass.getName().replace('.', '/') + ".java");
        String source = Files.readString(doPath, StandardCharsets.UTF_8);
        Map<String, String> fieldJavadocs = parseFieldJavadocs(source);
        assertThat(fieldJavadocs.keySet()).containsExactlyElementsOf(ddlComments.keySet());
        for (Map.Entry<String, String> entry : ddlComments.entrySet()) {
            assertThat(fieldJavadocs.get(entry.getKey()))
                    .as("%s.%s Javadoc 必须与 DDL COMMENT 一致", doClass.getSimpleName(), entry.getKey())
                    .isEqualTo(entry.getValue());
        }
    }

    private static Field findField(Class<?> type, String name) {
        try {
            return type.getDeclaredField(name);
        } catch (NoSuchFieldException ex) {
            throw new AssertionError("Missing field " + type.getSimpleName() + "." + name, ex);
        }
    }

    private static Map<String, Map<String, String>> parseDdlColumns(String sql) {
        Map<String, Map<String, String>> tables = new LinkedHashMap<>();
        Matcher tableMatcher = CREATE_TABLE_PATTERN.matcher(sql);
        while (tableMatcher.find()) {
            String tableName = tableMatcher.group(1);
            String body = tableMatcher.group(2);
            Map<String, String> columns = new LinkedHashMap<>();
            for (String line : body.split("\\R")) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("PRIMARY KEY")
                        || trimmed.startsWith("UNIQUE KEY") || trimmed.startsWith("KEY ")
                        || trimmed.startsWith("CONSTRAINT ")
                        || trimmed.toUpperCase(Locale.ROOT).contains("GENERATED ALWAYS AS")) {
                    continue;
                }
                Matcher colMatcher = COLUMN_COMMENT_PATTERN.matcher(trimmed);
                if (colMatcher.find()) {
                    columns.put(colMatcher.group(1), colMatcher.group(2));
                }
            }
            tables.put(tableName, columns);
        }
        return tables;
    }

    private static Map<String, String> parseFieldJavadocs(String source) {
        int classStart = source.indexOf("public class ");
        String classBody = classStart >= 0 ? source.substring(classStart) : source;
        Map<String, String> docs = new LinkedHashMap<>();
        Matcher matcher = FIELD_JAVADOC_PATTERN.matcher(classBody);
        while (matcher.find()) {
            String comment = matcher.group(1).replaceAll("\\s+", " ").trim();
            String column = toSnakeCase(matcher.group(2));
            docs.put(column, comment);
        }
        return docs;
    }

    private static String toSnakeCase(String camelCase) {
        return camelCase.replaceAll("([a-z0-9])([A-Z])", "$1_$2").toLowerCase(Locale.ROOT);
    }

    private static Path findRepoRoot() {
        Path current = Paths.get("").toAbsolutePath();
        while (current != null) {
            Path candidate = current.resolve(
                    "aifuli-module-supply-chain/aifuli-module-supply-chain-server/src/main/resources/"
                            + "db/changelog/releases/1.0.0/073-movie-pricing-template.sql");
            if (Files.exists(candidate)) {
                return current;
            }
            current = current.getParent();
        }
        throw new IllegalStateException("Repo root not found");
    }
}
