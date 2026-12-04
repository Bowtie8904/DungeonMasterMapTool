package dmmt;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideOutsideOfPackages;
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

    /** The packages below the features: data, settings, lighting, rendering and the shared JavaFX building blocks. */
    private static final String[] CORE = {"dmmt.model..", "dmmt.log..", "dmmt.fx..", "dmmt.handout..",
            "dmmt.service..", "dmmt.lighting..", "dmmt.render.."};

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
        noClasses().that().resideOutsideOfPackages("dmmt", "dmmt.ui..")
                .should().dependOnClassesThat().resideInAPackage("dmmt.ui..")
                .as("only dmmt.ui and the application classes in dmmt depend on dmmt.ui")
                .check(classes);
    }

    @Test
    void modelDependsOnNothingAboveIt() {
        dependsOnlyOn("dmmt.model..");
    }

    @Test
    void handoutDataDependsOnlyOnTheLog() {
        dependsOnlyOn("dmmt.handout..", "dmmt.log..");
    }

    @Test
    void fxBuildingBlocksDependOnlyOnTheModel() {
        dependsOnlyOn("dmmt.fx..", "dmmt.model..", "dmmt.log..");
    }

    @Test
    void localApiDependsOnlyOnTheFxBuildingBlocks() {
        dependsOnlyOn("dmmt.api..", "dmmt.fx..", "dmmt.model..", "dmmt.log..");
    }

    @Test
    void onlyTheUiAndTheApplicationUseOnlinePlayAndDmLink() {
        noClasses().that().resideInAnyPackage(CORE).or().resideInAPackage("dmmt.audio..")
                .should().dependOnClassesThat().resideInAnyPackage("dmmt.online..", "dmmt.remote..")
                .as("the core packages and dmmt.audio depend on neither dmmt.online nor dmmt.remote")
                .check(classes);
    }

    @Test
    void onlinePlayDoesNotDependOnDmLink() {
        noClasses().that().resideInAPackage("dmmt.online..")
                .should().dependOnClassesThat().resideInAPackage("dmmt.remote..")
                .as("dmmt.online does not depend on dmmt.remote")
                .check(classes);
    }

    @Test
    void theCoreDoesNotDependOnAudio() {
        noClasses().that().resideInAnyPackage(CORE)
                .should().dependOnClassesThat().resideInAPackage("dmmt.audio..")
                .as("the core packages do not depend on dmmt.audio")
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

    /** No class in {@code pkg} depends on an application package other than its own and {@code allowed}. */
    private static void dependsOnlyOn(String pkg, String... allowed) {
        String[] own = new String[allowed.length + 1];
        own[0] = pkg;
        System.arraycopy(allowed, 0, own, 1, allowed.length);
        noClasses().that().resideInAPackage(pkg)
                .should().dependOnClassesThat(resideInAPackage("dmmt..").and(resideOutsideOfPackages(own)))
                .as(pkg.replace("..", "") + " depends on no application package"
                        + (allowed.length == 0 ? "" : " but " + String.join(", ", allowed).replace("..", "")))
                .check(classes);
    }

    private static void freeze(ArchRule rule) {
        FreezingArchRule.freeze(rule).check(classes);
    }
}
