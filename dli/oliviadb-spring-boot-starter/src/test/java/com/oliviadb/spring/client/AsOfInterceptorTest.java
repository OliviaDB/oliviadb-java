// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;

/** {@code @AsOf} binds the version for the call; a negative one is refused (OliviaDB/oliviadb#135). */
class AsOfInterceptorTest {
    public static class Reader {
        public Long at(@AsOf Long version) {
            return AsOfInterceptor.version();
        }
    }

    private static Reader proxy() {
        ProxyFactory f = new ProxyFactory(new Reader());
        f.setProxyTargetClass(true);
        f.addAdvisor(AsOfInterceptor.advisor());
        return (Reader) f.getProxy();
    }

    @Test
    void theVersionIsBoundForTheCallAndNullReadsCurrent() {
        assertEquals(7L, proxy().at(7L));
        assertEquals(0L, proxy().at(0L));
        assertNull(proxy().at(null));
        assertNull(AsOfInterceptor.version());
    }

    @Test
    void aNegativeVersionIsRefusedBeforeAnythingIsSent() {
        var e = assertThrows(IllegalArgumentException.class, () -> proxy().at(-1L));
        assertTrue(e.getMessage().contains("-1"), e.getMessage());
        assertNull(AsOfInterceptor.version());
    }
}
