package dev.superengineer.platform;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * One export, upload, apply or rollback at a time (docs/box-migration.md). Each reads or replaces the whole
 * database and uses disk of its size.
 */
@Component
class BoxOperations {

    private String holder;

    /** Held until closed. Answers 409 when another operation is running. */
    synchronized Lease acquire(String what) {
        if (holder != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "another box operation is running (" + holder + "): wait until it is done");
        }
        holder = what;
        return new Lease();
    }

    synchronized String running() {
        return holder;
    }

    final class Lease implements AutoCloseable {
        private boolean open = true;

        @Override
        public void close() {
            synchronized (BoxOperations.this) {
                if (open) {
                    open = false;
                    holder = null;
                }
            }
        }
    }
}
