// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.springai;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.ai.session.SessionRepository;
import org.springframework.ai.test.session.AbstractSessionRepositoryContractTests;

/**
 * Spring AI 2.1's own contract tests of {@code SessionRepository} (spring-ai-test), against a real
 * oliviadb-server named by OLIVIADB_SERVER_URL and OLIVIADB_API_KEY (OliviaDB/oliviadb#411).
 */
@EnabledIfEnvironmentVariable(named = "OLIVIADB_SERVER_URL", matches = ".+")
class OliviaDbSessionRepositoryContractTest extends AbstractSessionRepositoryContractTests {
    @Override
    protected SessionRepository createRepository() {
        return new OliviaDbSessionRepository(
                OliviaDbSpringAiTest.oliviadb(),
                List.of("spring-ai-session-test", UUID.randomUUID().toString()));
    }
}
