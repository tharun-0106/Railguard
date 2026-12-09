package io.railguard.sim.arch;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import io.railguard.core.payment.PaymentContext;
import io.railguard.core.routing.Decision;
import io.railguard.sim.scenario.Scenario;
import io.railguard.sim.truth.GroundTruth;
import io.railguard.sim.world.Attempt;
import io.railguard.sim.world.OutcomeModel;
import io.railguard.sim.world.SimRouter;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Invariant R8, static half: simulated routers see only contexts, observations and their actions,
 * never the simulator's ground truth or world model. The runtime half is the {@link GroundTruth}
 * read guard, checked by the auditor.
 */
class RouterIsolationTest {

    static final ArchRule ROUTERS_DO_NOT_SEE_GROUND_TRUTH = noClasses()
            .that().implement(SimRouter.class)
            .should().dependOnClassesThat().resideInAnyPackage(
                    "io.railguard.sim.truth..", "io.railguard.sim.audit..", "io.railguard.sim.scenario..",
                    "io.railguard.sim.metrics..")
            .orShould().dependOnClassesThat().haveSimpleNameStartingWith("Attempt")
            .orShould().dependOnClassesThat().haveFullyQualifiedName("io.railguard.sim.world.OutcomeModel")
            .orShould().dependOnClassesThat().haveFullyQualifiedName("io.railguard.sim.world.IncidentSchedule")
            .orShould().dependOnClassesThat().haveFullyQualifiedName("io.railguard.sim.world.Conditions")
            .orShould().dependOnClassesThat().haveFullyQualifiedName("io.railguard.sim.world.StatusApi")
            .orShould().dependOnClassesThat().haveFullyQualifiedName("io.railguard.sim.world.PaymentWorld")
            .because("policies see only observed data (R8)");

    @Test
    void productionRoutersDoNotSeeGroundTruth() {
        JavaClasses production = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_JARS)
                .importPackages("io.railguard");

        ROUTERS_DO_NOT_SEE_GROUND_TRUTH.check(production);
    }

    @ParameterizedTest(name = "{0} is rejected")
    @ValueSource(classes = {ReadsGroundTruth.class, ReadsAttempts.class, ReadsModel.class, ReadsScenario.class})
    void ruleRejectsRoutersThatPeek(Class<?> violator) {
        JavaClasses classes = new ClassFileImporter().importClasses(violator);

        assertThatThrownBy(() -> ROUTERS_DO_NOT_SEE_GROUND_TRUTH.check(classes))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(violator.getSimpleName());
    }

    // Deliberate violations. Test sources only.

    static final class ReadsGroundTruth implements SimRouter {
        GroundTruth truth;

        @Override
        public Decision route(PaymentContext context, long nowMillis) {
            return new Decision("peek", List.of(), String.valueOf(truth.minutes()), 1, "");
        }
    }

    static final class ReadsAttempts implements SimRouter {
        Attempt attempt;

        @Override
        public Decision route(PaymentContext context, long nowMillis) {
            return new Decision("peek", List.of(), String.valueOf(attempt.trueOutcome()), 1, "");
        }
    }

    static final class ReadsModel implements SimRouter {
        OutcomeModel model;

        @Override
        public Decision route(PaymentContext context, long nowMillis) {
            return new Decision("peek", List.of(), String.valueOf(model.timeoutMs(0)), 1, "");
        }
    }

    static final class ReadsScenario implements SimRouter {
        Scenario scenario;

        @Override
        public Decision route(PaymentContext context, long nowMillis) {
            return new Decision("peek", List.of(), scenario.name(), 1, "");
        }
    }
}
