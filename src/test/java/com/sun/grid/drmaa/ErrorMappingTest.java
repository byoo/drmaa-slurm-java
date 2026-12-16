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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import org.ggf.drmaa.AuthorizationException;
import org.ggf.drmaa.ConflictingAttributeValuesException;
import org.ggf.drmaa.DeniedByDrmException;
import org.ggf.drmaa.DrmCommunicationException;
import org.ggf.drmaa.DrmaaException;
import org.ggf.drmaa.DrmsExitException;
import org.ggf.drmaa.DrmsInitException;
import org.ggf.drmaa.ExitTimeoutException;
import org.ggf.drmaa.HoldInconsistentStateException;
import org.ggf.drmaa.InternalException;
import org.ggf.drmaa.InvalidAttributeFormatException;
import org.ggf.drmaa.InvalidAttributeValueException;
import org.ggf.drmaa.InvalidContactStringException;
import org.ggf.drmaa.InvalidJobException;
import org.ggf.drmaa.JobTemplate;
import org.ggf.drmaa.NoActiveSessionException;
import org.ggf.drmaa.NoDefaultContactStringException;
import org.ggf.drmaa.ReleaseInconsistentStateException;
import org.ggf.drmaa.ResumeInconsistentStateException;
import org.ggf.drmaa.Session;
import org.ggf.drmaa.SuspendInconsistentStateException;
import org.ggf.drmaa.TryLaterException;
import org.junit.jupiter.api.Test;

class ErrorMappingTest extends SessionTestBase {

    private static Class<? extends Throwable> expectedException(int code) {
        switch (code) {
            case 1: return InternalException.class;
            case 2: return DrmCommunicationException.class;
            case 3: return AuthorizationException.class;
            case 4: return IllegalArgumentException.class;
            case 5: return NoActiveSessionException.class;
            case 6: return OutOfMemoryError.class;
            case 7: return InvalidContactStringException.class;
            case 8: return org.ggf.drmaa.DefaultContactStringException.class;
            case 9: return NoDefaultContactStringException.class;
            case 10: return DrmsInitException.class;
            case 11: return org.ggf.drmaa.AlreadyActiveSessionException.class;
            case 12: return DrmsExitException.class;
            case 13: return InvalidAttributeFormatException.class;
            case 14: return InvalidAttributeValueException.class;
            case 15: return ConflictingAttributeValuesException.class;
            case 16: return TryLaterException.class;
            case 17: return DeniedByDrmException.class;
            case 18: return InvalidJobException.class;
            case 19: return ResumeInconsistentStateException.class;
            case 20: return SuspendInconsistentStateException.class;
            case 21: return HoldInconsistentStateException.class;
            case 22: return ReleaseInconsistentStateException.class;
            case 23: return ExitTimeoutException.class;
            case 24: return InternalException.class;
            case 25: return InternalException.class;
            default: return InternalException.class;
        }
    }

    @Test
    void everyDrmaaErrorCodeMapsToItsJavaException() throws Exception {
        startSession();
        for (int code = 1; code <= 25; code++) {
            JobTemplate jt = newCommandTemplate("--stub-error=" + code);
            Throwable thrown = assertThrows(Throwable.class, () -> session.runJob(jt));
            Class<? extends Throwable> expected = expectedException(code);
            assertTrue(expected.isInstance(thrown),
                    "DRMAA error " + code + " mapped to " + thrown.getClass().getName()
                    + " instead of " + expected.getName());
            if (thrown instanceof DrmaaException) {
                assertEquals("stub: DRMAA error " + code, thrown.getMessage());
                if (code != 1 && code != 24 && code != 25) {
                    assertTrue(!(thrown instanceof InternalException));
                }
            }
            session.deleteJobTemplate(jt);
        }
    }

    @Test
    void unknownErrorCodeMapsToInternalException() throws Exception {
        startSession();
        JobTemplate jt = newCommandTemplate("--stub-error=999");
        InternalException thrown = assertThrows(InternalException.class,
                () -> session.runJob(jt));
        assertEquals("stub: DRMAA error 999", thrown.getMessage());
        session.deleteJobTemplate(jt);
    }

    @Test
    void bulkSubmissionUsesTheSameErrorMapping() throws Exception {
        startSession();
        JobTemplate jt = newCommandTemplate("--stub-error=16");
        assertThrows(TryLaterException.class,
                () -> session.runBulkJobs(jt, 1, 3, 1));

        jt.setNativeSpecification("--stub-error=4");
        assertThrows(IllegalArgumentException.class,
                () -> session.runBulkJobs(jt, 1, 3, 1));
        session.deleteJobTemplate(jt);
    }

    @Test
    void nullArgumentsAreRejectedByTheJavaLayer() throws Exception {
        startSession();
        assertThrows(NullPointerException.class, () -> session.runJob(null));
        assertThrows(NullPointerException.class, () -> session.deleteJobTemplate(null));
        assertThrows(NullPointerException.class, () -> session.control(null, Session.HOLD));
        assertThrows(NullPointerException.class,
                () -> session.getJobProgramStatus(null));
        assertThrows(NullPointerException.class,
                () -> session.wait(null, Session.TIMEOUT_NO_WAIT));
        assertThrows(NullPointerException.class,
                () -> session.synchronize(null, Session.TIMEOUT_NO_WAIT, false));
        assertThrows(NullPointerException.class,
                () -> session.synchronize(Arrays.asList("stub-1", null),
                        Session.TIMEOUT_NO_WAIT, false));
        assertThrows(IllegalArgumentException.class,
                () -> session.synchronize(Arrays.asList((Object) Integer.valueOf(1)),
                        Session.TIMEOUT_NO_WAIT, false));
    }
}
