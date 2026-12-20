package com.tuna.chatbot.platform;

import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;
import org.springframework.modulith.docs.Documenter;

/** Kiểm tra ranh giới module (Spring Modulith): không phụ thuộc vòng, không dùng type nội bộ của module khác. */
class ModularityTests {

    private final ApplicationModules modules = ApplicationModules.of(PlatformApiApplication.class);

    @Test
    void verifiesModuleStructure() {
        modules.verify();
    }

    @Test
    void writesModuleDocumentation() {
        new Documenter(modules).writeModulesAsPlantUml().writeIndividualModulesAsPlantUml();
    }
}
