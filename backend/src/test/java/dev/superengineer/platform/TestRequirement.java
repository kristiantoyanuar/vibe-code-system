package dev.superengineer.platform;

import java.util.List;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

/** Publishing names a requirement, so the tests need one. It becomes FR-01 in an empty database. */
final class TestRequirement {

    private TestRequirement() {}

    static void create(ApplicationContext app) {
        if (app.getBean(JdbcTemplate.class).queryForObject("select count(*) from req_item", Integer.class) == 0) {
            app.getBean(RequirementService.class).save(new RequirementService.SaveRequest("test", List.of(
                    new RequirementService.ItemChange(null, null, "functional_requirement", "Test", "Test", null, null,
                            null, null, null)), null));
        }
    }
}
