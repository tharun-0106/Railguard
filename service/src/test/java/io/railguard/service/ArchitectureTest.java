package io.railguard.service;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import io.railguard.core.status.StatusApiClient;
import io.railguard.service.status.GateStatusClient;
import io.railguard.service.status.PspStatusClient;
import org.junit.jupiter.api.Test;

/**
 * CLAUDE.md rule 4 in the live service: every status check goes through the StatusCheckGate. Nothing in
 * the service calls a status API client but the gate's own client, and the service never touches the
 * simulator or the experiments.
 */
class ArchitectureTest {

    static final JavaClasses SERVICE = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("io.railguard.service");

    @Test
    void onlyTheGatesClientCallsAPspStatusApi() {
        noClasses().that().doNotHaveFullyQualifiedName(GateStatusClient.class.getName())
                .should().callMethod(PspStatusClient.class, "check", String.class, String.class)
                .because("status checks reach a PSP only through the StatusCheckGate's client")
                .check(SERVICE);
    }

    @Test
    void nothingInTheServiceSendsAStatusCheckBehindTheGatesBack() {
        noClasses().should().callMethod(StatusApiClient.class, "check", long.class, boolean.class)
                .orShould().callMethod(GateStatusClient.class, "check", long.class, boolean.class)
                .because("only the StatusCheckGate (router-core) may send a check")
                .check(SERVICE);
    }

    @Test
    void theServiceDoesNotDependOnTheSimulatorOrTheExperiments() {
        noClasses().should().dependOnClassesThat().resideInAnyPackage("io.railguard.sim..", "io.railguard.experiments..")
                .check(SERVICE);
    }
}
