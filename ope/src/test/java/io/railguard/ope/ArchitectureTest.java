package io.railguard.ope;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import io.railguard.sim.archfixture.FakeSimType;
import jakarta.archfixture.FakeJakartaType;
import java.io.File;
import java.net.URI;
import java.nio.file.Path;
import java.sql.Connection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.archfixture.FakeSpringType;

/**
 * ope estimates policy value from logs alone (DESIGN §9): it must not depend on Spring, the
 * simulator (whose ground truth it may never see) or any I/O.
 */
class ArchitectureTest {

    static final String[] FORBIDDEN_PACKAGES = {
        // frameworks
        "org.springframework..",
        "jakarta..",
        "javax.sql..",
        // Railguard modules that sit above ope
        "io.railguard.sim..",
        "io.railguard.service..",
        "io.railguard.experiments..",
        // I/O
        "java.io..",
        "java.nio.file..",
        "java.nio.channels..",
        "java.net..",
        "java.sql..",
    };

    static final ArchRule OPE_IS_PURE = noClasses()
            .that().resideInAPackage("io.railguard.ope..")
            .should().dependOnClassesThat().resideInAnyPackage(FORBIDDEN_PACKAGES)
            .because("ope sees only logs and runs unchanged offline and in the live service");

    @Test
    void productionClassesHaveNoForbiddenDependencies() {
        JavaClasses production = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_JARS)
                .importPackages("io.railguard.ope");

        // ope has no production classes until the estimators land; don't fail on an empty module.
        OPE_IS_PURE.allowEmptyShould(true).check(production);
    }

    /** Proves the rule has teeth: each fixture adds one forbidden dependency and must be rejected. */
    @ParameterizedTest(name = "{0} is rejected")
    @ValueSource(classes = {
        UsesSpring.class,
        UsesJakarta.class,
        UsesSimulator.class,
        UsesJavaIo.class,
        UsesFiles.class,
        UsesNetwork.class,
        UsesJdbc.class,
    })
    void ruleRejectsForbiddenDependency(Class<?> violator) {
        JavaClasses classes = new ClassFileImporter().importClasses(violator);

        assertThatThrownBy(() -> OPE_IS_PURE.check(classes))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(violator.getSimpleName());
    }

    // Deliberate violations, one forbidden dependency each. Test sources only.

    static final class UsesSpring {
        FakeSpringType bean() {
            return new FakeSpringType();
        }
    }

    static final class UsesJakarta {
        FakeJakartaType annotated() {
            return new FakeJakartaType();
        }
    }

    static final class UsesSimulator {
        FakeSimType groundTruth() {
            return new FakeSimType();
        }
    }

    static final class UsesJavaIo {
        File file() {
            return new File("results.csv");
        }
    }

    static final class UsesFiles {
        Path path() {
            return Path.of("results.csv");
        }
    }

    static final class UsesNetwork {
        URI endpoint() {
            return URI.create("https://psp.example/status");
        }
    }

    static final class UsesJdbc {
        boolean open(Connection connection) throws Exception {
            return !connection.isClosed();
        }
    }
}
