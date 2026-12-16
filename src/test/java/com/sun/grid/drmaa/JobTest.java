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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.ggf.drmaa.ExitTimeoutException;
import org.ggf.drmaa.HoldInconsistentStateException;
import org.ggf.drmaa.InvalidJobException;
import org.ggf.drmaa.JobInfo;
import org.ggf.drmaa.JobTemplate;
import org.ggf.drmaa.ReleaseInconsistentStateException;
import org.ggf.drmaa.ResumeInconsistentStateException;
import org.ggf.drmaa.Session;
import org.ggf.drmaa.SuspendInconsistentStateException;
import org.junit.jupiter.api.Test;

class JobTest extends SessionTestBase {

    @Test
    void runJobAndWaitForNormalExit() throws Exception {
        startSession();
        String jobId = submit(null);
        assertEquals(Session.RUNNING, session.getJobProgramStatus(jobId));

        JobInfo info = session.wait(jobId, Session.TIMEOUT_WAIT_FOREVER);
        assertNotNull(info);
        assertEquals(jobId, info.getJobId());
        assertTrue(info.hasExited());
        assertFalse(info.hasSignaled());
        assertFalse(info.hasCoreDump());
        assertFalse(info.wasAborted());
        assertEquals(0, info.getExitStatus());
        assertThrows(IllegalStateException.class, () -> info.getTerminatingSignal());

        Map usage = info.getResourceUsage();
        assertNotNull(usage);
        assertEquals(3, usage.size());
        assertEquals("1024", usage.get("mem"));
        assertEquals("00:00:01", usage.get("cpu"));

        assertThrows(InvalidJobException.class,
                () -> session.getJobProgramStatus(jobId));
        assertThrows(InvalidJobException.class,
                () -> session.wait(jobId, Session.TIMEOUT_WAIT_FOREVER));
    }

    @Test
    void waitReportsNonZeroExitStatus() throws Exception {
        startSession();
        String jobId = submit("--stub-exit=7");
        JobInfo info = session.wait(jobId, Session.TIMEOUT_WAIT_FOREVER);
        assertTrue(info.hasExited());
        assertFalse(info.hasSignaled());
        assertFalse(info.wasAborted());
        assertEquals(7, info.getExitStatus());
    }

    @Test
    void waitReportsSignalAndCoreDump() throws Exception {
        startSession();
        String jobId = submit("--stub-signal=TERM --stub-core");
        JobInfo info = session.wait(jobId, Session.TIMEOUT_WAIT_FOREVER);
        assertFalse(info.hasExited());
        assertTrue(info.hasSignaled());
        assertTrue(info.hasCoreDump());
        assertFalse(info.wasAborted());
        assertEquals("TERM", info.getTerminatingSignal());
        assertThrows(IllegalStateException.class, () -> info.getExitStatus());
    }

    @Test
    void waitReportsAbortedJob() throws Exception {
        startSession();
        String jobId = submit("--stub-abort");
        JobInfo info = session.wait(jobId, Session.TIMEOUT_WAIT_FOREVER);
        assertTrue(info.wasAborted());
        assertFalse(info.hasExited());
        assertFalse(info.hasSignaled());
        assertThrows(IllegalStateException.class, () -> info.getExitStatus());
        assertThrows(IllegalStateException.class, () -> info.getTerminatingSignal());
    }

    @Test
    void waitHandlesNoRusageResponse() throws Exception {
        startSession();
        String jobId = submit("--stub-no-rusage --stub-exit=3");
        JobInfo info = session.wait(jobId, Session.TIMEOUT_WAIT_FOREVER);
        assertNotNull(info);
        assertEquals(jobId, info.getJobId());
        assertTrue(info.hasExited());
        assertEquals(3, info.getExitStatus());
        assertNull(info.getResourceUsage());
    }

    @Test
    void waitTimeOutOnPendingJob() throws Exception {
        startSession();
        String jobId = submit("--stub-pending");
        assertThrows(ExitTimeoutException.class,
                () -> session.wait(jobId, Session.TIMEOUT_NO_WAIT));
        assertEquals(Session.QUEUED_ACTIVE, session.getJobProgramStatus(jobId));

        JobInfo info = session.wait(jobId, 30L);
        assertTrue(info.hasExited());
        assertEquals(0, info.getExitStatus());
    }

    @Test
    void waitAnyReapsJobsOneByOne() throws Exception {
        startSession();
        String first = submit(null);
        String second = submit(null);

        Set<String> seen = new HashSet<String>();
        JobInfo info1 = session.wait(Session.JOB_IDS_SESSION_ANY,
                Session.TIMEOUT_WAIT_FOREVER);
        seen.add(info1.getJobId());
        assertTrue(info1.hasExited());
        JobInfo info2 = session.wait(Session.JOB_IDS_SESSION_ANY,
                Session.TIMEOUT_WAIT_FOREVER);
        seen.add(info2.getJobId());
        assertTrue(info2.hasExited());
        assertEquals(new HashSet<String>(Arrays.asList(first, second)), seen);

        assertThrows(InvalidJobException.class,
                () -> session.wait(Session.JOB_IDS_SESSION_ANY,
                        Session.TIMEOUT_WAIT_FOREVER));
    }

    @Test
    void unknownJobIdIsRejected() throws Exception {
        startSession();
        assertThrows(InvalidJobException.class,
                () -> session.getJobProgramStatus("no-such-job"));
        assertThrows(InvalidJobException.class,
                () -> session.wait("no-such-job", Session.TIMEOUT_NO_WAIT));
        assertThrows(InvalidJobException.class,
                () -> session.control("no-such-job", Session.HOLD));
    }

    @Test
    void runBulkJobsReturnsAllIdsAndSubmitsEachJob() throws Exception {
        startSession();
        JobTemplate jt = newCommandTemplate(null);
        List ids = session.runBulkJobs(jt, 2, 8, 3);
        assertEquals(3, ids.size());
        assertEquals(3, new HashSet(ids).size());
        for (Object value : ids) {
            String jobId = (String) value;
            assertNotNull(jobId);
            JobInfo info = session.wait(jobId, Session.TIMEOUT_WAIT_FOREVER);
            assertTrue(info.hasExited());
            assertEquals(0, info.getExitStatus());
        }

        assertThrows(IllegalArgumentException.class,
                () -> session.runBulkJobs(jt, 5, 1, 1));
        assertThrows(IllegalArgumentException.class,
                () -> session.runBulkJobs(jt, 1, 5, 0));
        assertThrows(IllegalArgumentException.class,
                () -> session.runBulkJobs(jt, 1, 5, -1));
        session.deleteJobTemplate(jt);
    }

    @Test
    void controlTransitionsAndInconsistentStateErrors() throws Exception {
        startSession();
        String jobId = submit(null);
        assertEquals(Session.RUNNING, session.getJobProgramStatus(jobId));

        assertThrows(ResumeInconsistentStateException.class,
                () -> session.control(jobId, Session.RESUME));

        session.control(jobId, Session.SUSPEND);
        assertEquals(Session.USER_SUSPENDED, session.getJobProgramStatus(jobId));
        assertThrows(SuspendInconsistentStateException.class,
                () -> session.control(jobId, Session.SUSPEND));

        session.control(jobId, Session.RESUME);
        assertEquals(Session.RUNNING, session.getJobProgramStatus(jobId));

        session.control(jobId, Session.HOLD);
        assertEquals(Session.USER_ON_HOLD, session.getJobProgramStatus(jobId));
        assertThrows(HoldInconsistentStateException.class,
                () -> session.control(jobId, Session.HOLD));

        session.control(jobId, Session.RELEASE);
        assertEquals(Session.QUEUED_ACTIVE, session.getJobProgramStatus(jobId));
        assertThrows(ReleaseInconsistentStateException.class,
                () -> session.control(jobId, Session.RELEASE));

        session.control(jobId, Session.TERMINATE);
        assertEquals(Session.FAILED, session.getJobProgramStatus(jobId));
        JobInfo info = session.wait(jobId, Session.TIMEOUT_WAIT_FOREVER);
        assertTrue(info.wasAborted());
        assertFalse(info.hasExited());
        assertFalse(info.hasSignaled());
    }

    @Test
    void jobSubmittedOnHoldStartsInSystemHold() throws Exception {
        startSession();
        JobTemplate jt = newCommandTemplate(null);
        jt.setJobSubmissionState(JobTemplate.HOLD_STATE);
        String jobId = session.runJob(jt);
        session.deleteJobTemplate(jt);

        assertEquals(Session.SYSTEM_ON_HOLD, session.getJobProgramStatus(jobId));
        session.control(jobId, Session.RELEASE);
        assertEquals(Session.QUEUED_ACTIVE, session.getJobProgramStatus(jobId));
        JobInfo info = session.wait(jobId, Session.TIMEOUT_WAIT_FOREVER);
        assertTrue(info.hasExited());
    }

    @Test
    void controlSessionAllAndInvalidAction() throws Exception {
        startSession();
        String job1 = submit(null);
        String job2 = submit(null);

        assertThrows(IllegalArgumentException.class,
                () -> session.control(job1, 99));

        session.control(Session.JOB_IDS_SESSION_ALL, Session.TERMINATE);
        assertEquals(Session.FAILED, session.getJobProgramStatus(job1));
        assertEquals(Session.FAILED, session.getJobProgramStatus(job2));

        JobInfo info1 = session.wait(job1, Session.TIMEOUT_WAIT_FOREVER);
        JobInfo info2 = session.wait(job2, Session.TIMEOUT_WAIT_FOREVER);
        assertTrue(info1.wasAborted());
        assertTrue(info2.wasAborted());
    }

    @Test
    void synchronizeCompletesJobsAndHonorsTimeoutAndDispose() throws Exception {
        startSession();
        String pending = submit("--stub-pending");

        assertThrows(ExitTimeoutException.class,
                () -> session.synchronize(Collections.singletonList(pending),
                        Session.TIMEOUT_NO_WAIT, false));
        assertEquals(Session.QUEUED_ACTIVE, session.getJobProgramStatus(pending));

        session.synchronize(Collections.singletonList(pending), 30L, false);
        assertEquals(Session.DONE, session.getJobProgramStatus(pending));
        JobInfo info = session.wait(pending, Session.TIMEOUT_WAIT_FOREVER);
        assertEquals(pending, info.getJobId());
        assertTrue(info.hasExited());

        String disposed = submit("--stub-pending");
        session.synchronize(Collections.singletonList(disposed), 30L, true);
        assertThrows(InvalidJobException.class,
                () -> session.getJobProgramStatus(disposed));
        assertThrows(InvalidJobException.class,
                () -> session.wait(disposed, Session.TIMEOUT_WAIT_FOREVER));
    }

    @Test
    void synchronizeSessionAllAndEmptyList() throws Exception {
        startSession();
        session.synchronize(Collections.emptyList(), Session.TIMEOUT_NO_WAIT, false);

        String job1 = submit(null);
        String job2 = submit("--stub-pending");
        assertThrows(ExitTimeoutException.class,
                () -> session.synchronize(
                        Collections.singletonList(Session.JOB_IDS_SESSION_ALL),
                        Session.TIMEOUT_NO_WAIT, false));

        session.synchronize(Collections.singletonList(Session.JOB_IDS_SESSION_ALL),
                Session.TIMEOUT_WAIT_FOREVER, true);
        assertThrows(InvalidJobException.class,
                () -> session.wait(job1, Session.TIMEOUT_WAIT_FOREVER));
        assertThrows(InvalidJobException.class,
                () -> session.wait(job2, Session.TIMEOUT_WAIT_FOREVER));
    }

    @Test
    void synchronizeRejectsUnknownJob() throws Exception {
        startSession();
        assertThrows(InvalidJobException.class,
                () -> session.synchronize(Collections.singletonList("no-such-job"),
                        Session.TIMEOUT_NO_WAIT, false));
    }

    @Test
    void sgeStyleIterationEndCodeIsAccepted() throws Exception {
        session.init("stub-sge-mode");
        JobTemplate jt = newCommandTemplate(null);
        jt.setArgs(Arrays.asList("one", "two"));
        assertEquals(Arrays.asList("one", "two"), jt.getArgs());
        assertTrue(jt.getAttributeNames().contains("drmaa_v_argv"));

        String singleJob = session.runJob(jt);
        List bulkJobs = session.runBulkJobs(jt, 1, 2, 1);
        assertEquals(2, bulkJobs.size());

        JobInfo single = session.wait(singleJob, Session.TIMEOUT_WAIT_FOREVER);
        assertTrue(single.hasExited());
        assertEquals(3, single.getResourceUsage().size());
        for (Object id : bulkJobs) {
            JobInfo info = session.wait((String) id, Session.TIMEOUT_WAIT_FOREVER);
            assertTrue(info.hasExited());
        }
        session.deleteJobTemplate(jt);
    }
}
