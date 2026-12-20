// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.cobol4j;

import jp.osscons.opensourcecobol.libcobj.call.CobolRunnable;
import jp.osscons.opensourcecobol.libcobj.data.CobolDataStorage;

/**
 * {@code CALL 'CBLTDLI'} of a program compiled with opensource COBOL 4J, on OliviaDB. The 4J run time
 * looks a called program up as a Java class of that name in the packages named by {@code
 * COB_PACKAGE_PATH}; with {@code COB_PACKAGE_PATH=com.oliviadb.cobol4j} it finds this class, so the
 * compiled program needs no change. The program's PCBs are those of {@link DliSession}.
 */
@SuppressWarnings("checkstyle:TypeName")
public final class CBLTDLI implements CobolRunnable {
    @Override
    public int run(CobolDataStorage... storages) {
        return DliSession.current().call(storages);
    }

    @Override
    public void cancel() {
        // Nothing to release: the session belongs to the run.
    }

    @Override
    public boolean isActive() {
        return false;
    }
}
