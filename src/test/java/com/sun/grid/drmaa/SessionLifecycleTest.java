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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.ggf.drmaa.AlreadyActiveSessionException;
import org.ggf.drmaa.DrmaaException;
import org.ggf.drmaa.InvalidContactStringException;
import org.ggf.drmaa.InvalidJobTemplateException;
import org.ggf.drmaa.JobTemplate;
import org.ggf.drmaa.NoActiveSessionException;
import org.ggf.drmaa.Session;
import org.ggf.drmaa.SessionFactory;
import org.ggf.drmaa.Version;
import org.junit.jupiter.api.Test;

class SessionLifecycleTest extends SessionTestBase {

    @Test
    void factoryIsDiscoveredAndReturnsSingletonSession() {
        SessionFactory factory = SessionFactory.getFactory();
        assertSame(factory, SessionFactory.getFactory());
        assertTrue(factory instanceof SessionFactoryImpl);
        Session first = factory.getSession();
        Session second = factory.getSession();
        assertSame(first, second);
        assertTrue(first instanceof SessionImpl);
    }

    @Test
    void infoQueriesWorkBeforeInit() {
        assertEquals("", session.getContact());
        assertEquals("STUB SLURM 0.0", session.getDrmSystem());
        assertEquals("DRMAA for Slurm (stub) 1.0", session.getDrmaaImplementation());
        assertEquals(new Version(1, 0), session.getVersion());
    }

    @Test
    void initAndExitLifecycle() throws DrmaaException {
        session.init(null);
        String contact = session.getContact();
        assertTrue(contact.startsWith("session=stub-"), "contact was " + contact);
        assertEquals("STUB SLURM 0.0", session.getDrmSystem());

        assertThrows(AlreadyActiveSessionException.class, () -> session.init(null));

        session.exit();
        assertEquals("", session.getContact());
        assertThrows(NoActiveSessionException.class, () -> session.exit());

        // A new session can be started after exit.
        session.init("stub-contact");
        assertTrue(session.getContact().startsWith("session=stub-"));
        session.exit();
    }

    @Test
    void invalidContactStringIsMapped() {
        assertThrows(InvalidContactStringException.class,
                () -> session.init("stub-invalid-contact"));
        // Failed init must not leave a session active.
        assertThrows(NoActiveSessionException.class, () -> session.exit());
    }

    @Test
    void operationsBeforeInitThrowNoActiveSession() {
        assertThrows(NoActiveSessionException.class, () -> session.createJobTemplate());
        assertThrows(NoActiveSessionException.class,
                () -> session.getJobProgramStatus("stub-1"));
        assertThrows(NoActiveSessionException.class, () -> session.exit());
    }

    @Test
    void initRestoresUsabilityAfterExit() throws DrmaaException {
        session.init(null);
        JobTemplate jt = newCommandTemplate(null);
        String jobId = session.runJob(jt);
        session.deleteJobTemplate(jt);
        session.exit();
        assertNotNull(jobId);

        session.init(null);
        JobTemplate jt2 = newCommandTemplate(null);
        String jobId2 = session.runJob(jt2);
        session.deleteJobTemplate(jt2);
        assertTrue(session.wait(jobId2, Session.TIMEOUT_WAIT_FOREVER).hasExited());
        session.exit();
    }

    @Test
    void exitDeletesOutstandingTemplates() throws DrmaaException {
        session.init(null);
        JobTemplate jt = newCommandTemplate(null);
        session.exit();

        session.init(null);
        assertThrows(InvalidJobTemplateException.class, () -> jt.getRemoteCommand());
        assertThrows(InvalidJobTemplateException.class, () -> session.deleteJobTemplate(jt));
    }
}
