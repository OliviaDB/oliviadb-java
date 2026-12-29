// SPDX-License-Identifier: Apache-2.0
package com.oliviadb.spring.client;

import com.oliviadb.client.OliviaDbException;
import org.springframework.dao.NonTransientDataAccessException;

/**
 * The write may or may not have been applied: the server answered 504, or the connection was lost
 * after the request was sent. It is neither a refusal nor a {@link
 * org.springframework.dao.DataAccessResourceFailureException} (a connection that was never made):
 * sending the write again can apply it twice. Read the data to find out, or use a write that is
 * safe to repeat (a conditional write, a key of your own). It is not transient, so a retry
 * interceptor does not send it again. The cause is the client's {@link
 * OliviaDbException.OutcomeUnknownException}. OliviaDB/oliviadb#249.
 */
public class OutcomeUnknownDataAccessException extends NonTransientDataAccessException {
    /** Creates an outcome-unknown exception wrapping {@code cause}. */
    public OutcomeUnknownDataAccessException(String message, OliviaDbException cause) {
        super(message, cause);
    }
}
