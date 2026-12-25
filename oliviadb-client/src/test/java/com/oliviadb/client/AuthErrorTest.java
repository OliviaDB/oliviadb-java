// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.client;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

/** A 401 is its own error (spec sdk-dsl.md 4, OliviaDB/oliviadb#262). */
class AuthErrorTest {
    @Test
    void a401IsAnAuthenticationException() throws Exception {
        var problem = new ObjectMapper().readTree("{\"type\":\"unauthenticated\",\"status\":401}");
        assertInstanceOf(OliviaDbException.AuthenticationException.class, OliviaDbException.of(401, problem));
    }
}
