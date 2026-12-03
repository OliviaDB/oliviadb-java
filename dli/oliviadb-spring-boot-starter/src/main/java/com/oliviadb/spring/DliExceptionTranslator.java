// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring;

import com.oliviadb.dli.DliException;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DeadlockLoserDataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.dao.UncategorizedDataAccessException;
import org.springframework.dao.support.PersistenceExceptionTranslator;

/**
 * DL/I outcomes as Spring's data access exceptions: II (segment exists) a duplicate key,
 * GE an empty result, a program ended abnormally as a deadlock victim (U0777) a deadlock
 * loser, other abends uncategorized, lock waits that ran out a lock not acquired, other
 * statuses an integrity violation of the call.
 */
public class DliExceptionTranslator implements PersistenceExceptionTranslator {
    @Override
    public DataAccessException translateExceptionIfPossible(RuntimeException ex) {
        if (!(ex instanceof DliException e)) {
            return null;
        }
        if (e instanceof DliException.DuplicateSegmentException) {
            return new DuplicateKeyException(e.getMessage(), e);
        }
        if (e instanceof DliException.SegmentNotFoundException) {
            return new EmptyResultDataAccessException(e.getMessage(), 1, e);
        }
        if (e instanceof DliException.LockWaitException) {
            return new CannotAcquireLockException(e.getMessage(), e);
        }
        if (e instanceof DliException.DliAbendException a) {
            if (a.abend().contains("0777")) {
                return new DeadlockLoserDataAccessException(e.getMessage(), e);
            }
            return new UncategorizedDataAccessException(e.getMessage(), e) {};
        }
        return new DataIntegrityViolationException(e.getMessage(), e);
    }
}
