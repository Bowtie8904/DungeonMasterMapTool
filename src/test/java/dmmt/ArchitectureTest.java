package dmmt;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideOutsideOfPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.library.freeze.FreezingArchRule;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Package dependency rules (docs/REFACTOR_PLAN.md, "Target architecture").
 *
 * <p>Rules wrapped in {@link FreezingArchRule} accept the violations recorded in
 * {@code src/test/resources/archunit_store} and fail only on new ones. When a refactoring removes a
 * violation, ArchUnit drops it from the store; commit the updated store with the change.
 */
class ArchitectureTest {

    private static JavaClasses classes;

    @BeforeAll
    static void importClasses() {
        classes = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("dmmt");
    }

    @Test
    void topLevelPackagesHaveNoNewCycles() {
        freeze(slices().matching("dmmt.(*)..").should().beFreeOfCycles()
                .as("top-level packages under dmmt are free of cycles"));
    }

    @Test
    void onlyTheApplicationDependsOnTheUi() {
        freeze(noClasses().that().resideOutsideOfPackages("dmmt", "dmmt.ui..")
                .should().dependOnClassesThat().resideInAPackage("dmmt.ui..")
                .as("only dmmt.ui and the application class depend on dmmt.ui"));
    }

    @Test
    void modelDependsOnNothingAboveIt() {
        noClasses().that().resideInAPackage("dmmt.model..")
                .should().dependOnClassesThat(resideInAPackage("dmmt..").and(resideOutsideOfPackage("dmmt.model..")))
                .as("dmmt.model depends on no other application package")
                .check(classes);
    }

    @Test
    void onlineDoesNotDependOnTheUi() {
        noClasses().that().resideInAPackage("dmmt.online..")
                .should().dependOnClassesThat().resideInAPackage("dmmt.ui..")
                .as("dmmt.online does not depend on dmmt.ui")
                .check(classes);
    }

    @Test
    void logIsALeaf() {
        noClasses().that().resideInAPackage("dmmt.log..")
                .should().dependOnClassesThat().resideOutsideOfPackages("dmmt.log..", "java..")
                .as("dmmt.log depends only on the JDK")
                .check(classes);
    }

    @Test
    void onlineSubpackagesHaveNoCycles() {
        slices().matching("dmmt.online.(*)..").should().beFreeOfCycles()
                .as("the packages under dmmt.online are free of cycles")
                .check(classes);
    }

    @Test
    void automationHostAndTextsDoNotDependOnTheOnlineServer() {
        noClasses().that().resideInAnyPackage("dmmt.online.automation..", "dmmt.online.text..")
                .should().dependOnClassesThat().resideInAPackage("dmmt.online")
                .as("dmmt.online.automation and dmmt.online.text do not depend on the classes of dmmt.online itself")
                .check(classes);
    }

    @Test
    void coreLayersDoNotUseJavaFx() {
        noClasses().that().resideInAnyPackage("dmmt.model..", "dmmt.service..", "dmmt.lighting..", "dmmt.log..",
                        "dmmt.online.automation..", "dmmt.online.text..")
                .should().dependOnClassesThat().resideInAPackage("javafx..")
                .as("model, service, lighting, log, the automation host and the text catalog do not use JavaFX")
                .check(classes);
    }

    private static void freeze(ArchRule rule) {
        FreezingArchRule.freeze(rule).check(classes);
    }
}
