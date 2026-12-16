/*
 * Copyright 2026 The drmaa-slurm-java authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.sun.grid.drmaa;

import org.ggf.drmaa.DrmaaException;
import org.ggf.drmaa.JobTemplate;
import org.ggf.drmaa.Session;
import org.ggf.drmaa.SessionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

/**
 * Shared setup for tests that use the process-wide DRMAA session and the
 * in-memory stub backend.
 */
abstract class SessionTestBase {
    protected Session session;

    @BeforeEach
    void resetSession() {
        session = SessionFactory.getFactory().getSession();
        try {
            session.exit();
        } catch (DrmaaException ignored) {
            // No active session left over from another test.
        }
    }

    @AfterEach
    void closeSession() {
        try {
            session.exit();
        } catch (DrmaaException ignored) {
            // Already exited by the test.
        }
    }

    protected void startSession() throws DrmaaException {
        session.init(null);
    }

    protected JobTemplate newCommandTemplate(String nativeSpec)
            throws DrmaaException {
        JobTemplate jt = session.createJobTemplate();
        jt.setRemoteCommand("/bin/true");
        if (nativeSpec != null) {
            jt.setNativeSpecification(nativeSpec);
        }
        return jt;
    }

    protected String submit(String nativeSpec) throws DrmaaException {
        JobTemplate jt = newCommandTemplate(nativeSpec);
        try {
            return session.runJob(jt);
        } finally {
            session.deleteJobTemplate(jt);
        }
    }
}
