package io.railguard.experiments;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import io.railguard.core.status.StatusApiClient;
import io.railguard.core.status.StatusCheckGate;
import io.railguard.experiments.sim.CoreSimRouter;
import io.railguard.sim.world.RouterActions;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/**
 * CLAUDE.md rule 4: every status check goes through {@link StatusCheckGate}. Only the gate calls a
 * {@link StatusApiClient}, and in the simulator only the client adapter ({@link CoreSimRouter}) calls
 * {@link RouterActions#statusCheck}.
 */
class StatusApiAccessTest {

    static final ArchRule ONLY_THE_GATE_CALLS_THE_STATUS_API = noClasses()
            .that().doNotHaveFullyQualifiedName(StatusCheckGate.class.getName())
            .should().callMethod(StatusApiClient.class, "check", long.class, boolean.class)
            .because("every status check goes through StatusCheckGate (rule 4)");

    static final ArchRule ONLY_THE_ADAPTER_CALLS_THE_SIMULATED_STATUS_API = noClasses()
            .that().doNotHaveFullyQualifiedName(CoreSimRouter.class.getName())
            .should().callMethod(RouterActions.class, "statusCheck", long.class, boolean.class)
            .because("in the simulator, the gate's client adapter is the only way to the status API (rule 4)");

    static JavaClasses production() {
        return new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("io.railguard");
    }

    @Test
    void onlyTheGateReachesTheStatusApi() {
        JavaClasses classes = production();
        ONLY_THE_GATE_CALLS_THE_STATUS_API.check(classes);
        ONLY_THE_ADAPTER_CALLS_THE_SIMULATED_STATUS_API.check(classes);
    }

    @Test
    void rulesRejectABypass() {
        JavaClasses classes = new ClassFileImporter().importClasses(CallsClientDirectly.class, CallsWorldDirectly.class);

        assertThatThrownBy(() -> ONLY_THE_GATE_CALLS_THE_STATUS_API.check(classes))
                .isInstanceOf(AssertionError.class).hasMessageContaining("CallsClientDirectly");
        assertThatThrownBy(() -> ONLY_THE_ADAPTER_CALLS_THE_SIMULATED_STATUS_API.check(classes))
                .isInstanceOf(AssertionError.class).hasMessageContaining("CallsWorldDirectly");
    }

    // Deliberate violations. Test sources only.

    static final class CallsClientDirectly {
        void poll(StatusApiClient client) {
            client.check(1, false);
        }
    }

    static final class CallsWorldDirectly implements Consumer<RouterActions> {
        @Override
        public void accept(RouterActions actions) {
            actions.statusCheck(1, false);
        }
    }
}
